package dev.dres.data.model.run

import dev.dres.run.audit.JudgementHistory
import dev.dres.run.validation.interfaces.JudgementRecord
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.task.options.DbConfiguredOption
import dev.dres.data.model.template.task.options.DbTargetOption
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.run.validation.*
import dev.dres.run.validation.interfaces.AnswerSetValidator
import dev.dres.run.validation.judged.BasicJudgementValidator
import dev.dres.run.validation.judged.BasicVoteValidator
import dev.dres.run.validation.judged.ItemRange
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.*
import org.slf4j.LoggerFactory

/**
 * An abstract [DbTask] implementation for interactive [DbTask], i.e. [DbTask]s that rely on human interaction, such as [DbSubmission]s
 *
 * @author Luca Rossetto & Ralph Gasser
 * @version 1.0.0
 */
abstract class AbstractInteractiveTask(store: TransientEntityStore, task: DbTask) : AbstractTask(store, task, TaskSubmissions.FULL_RELOAD_MS) {

    companion object {
        private val LOGGER = LoggerFactory.getLogger(AbstractInteractiveTask::class.java)
    }


    /** The total duration in seconds of this task. Usually determined by the [DbTaskTemplate] but can be adjusted! */
    abstract override var duration: Long?

    /** The [AnswerSetValidator] used to validate [DbSubmission]s. */
    final override val validator: AnswerSetValidator

    init {
        /*
         * An interactive evaluation tells its tasks about every answer set that is added or changed (see
         * AbstractTask.answerSetsChanged). The checks of a new submission against the earlier ones of its team can
         * therefore rely on the submissions that are kept in memory, instead of searching the database.
         */
        TaskSubmissions.register(this.submissions)
        this.validator = this.store.transactional(true) {
            val template = task.template
            /* What happens in the judgement of this task is kept, so that it can be replayed. */
            val evaluationId = task.evaluation.evaluationId
            val taskId = task.taskId
            val taskName = template.name
            val recorder: (JudgementRecord) -> Unit = { JudgementHistory.record(evaluationId, taskId, taskName, it) }
            /* Verdicts and the processing of submissions take turns (see AbstractEvaluation.submissionLock). */
            val lock = (this.evaluationRun as? AbstractEvaluation)?.submissionLock
            when (val targetOption = template.taskGroup.type.target) {
                DbTargetOption.MEDIA_ITEM -> MediaItemsAnswerSetValidator(template.targets.filter { it.item ne null }
                    .mapDistinct { it.item }.toSet())

                DbTargetOption.MEDIA_SEGMENT -> {
                    val target =
                        template.targets.filter { (it.item ne null) and (it.start ne null) and (it.end ne null) }
                            .asSequence().map { TransientMediaSegment(it.item!!, it.range!!) }.toSet()
                    TemporalContainmentAnswerSetValidator(target)
                }

                DbTargetOption.TEXT -> TextAnswerSetValidator(
                    template.targets.filter { it.text ne null }.asSequence().map { it.text!! }.toList()
                )

                DbTargetOption.JUDGEMENT -> {
                    val knownRanges =
                        template.targets.filter { (it.item ne null) and (it.start ne null) and (it.end ne null) }
                            .asSequence().map {
                                ItemRange(it.item!!, it.start!!, it.end!!) /* keyed by item ID, like ItemRange(answer) */
                            }.toSet()
                    BasicJudgementValidator(
                        template.toApi(), this.store, template.taskGroup.type.toApi(), knownCorrectRanges = knownRanges,
                        /* The setting of the evaluation for automatic rating by overlap; it can change while the task runs. */
                        overlapThreshold = { (this.evaluationRun as? AbstractEvaluation)?.judgementOverlap ?: 100 },
                        recorder = recorder,
                        lock = lock
                    ).also { this.restoreVerdicts(it, task, evaluationId, taskId) }
                }

                DbTargetOption.VOTE -> {
                    val knownRanges =
                        template.targets.filter { (it.item ne null) and (it.start ne null) and (it.end ne null) }
                            .asSequence().map {
                                ItemRange(it.item!!, it.start!!, it.end!!) /* keyed by item ID, like ItemRange(answer) */
                            }.toSet()
                    val parameters =
                        template.taskGroup.type.configurations.query(DbConfiguredOption::key.startsWith("${targetOption.description}."))
                            .asSequence().associate { it.key to it.value }
                    BasicVoteValidator(template.toApi(), this.store, template.taskGroup.type.toApi(), knownCorrectRanges = knownRanges, parameters = parameters, recorder = recorder, lock = lock)
                        .also { this.restoreVerdicts(it, task, evaluationId, taskId) }
                }

                else -> throw IllegalStateException("The provided target option ${targetOption.description} is not supported by interactive tasks.")
            }
        }
    }

    /**
     * Tells the validator of a task that has submissions already, i.e., of a task that is loaded after a restart of
     * the server, what has been decided for the task so far (see [BasicJudgementValidator.restore]): submissions that
     * arrive from now on receive the verdicts that are known for their segments, as they would have without the
     * restart. A task that is new has nothing to be known. Requires an ongoing transaction.
     *
     * Whatever goes wrong here must not keep the task from loading: the validator then starts without the verdicts,
     * and judges decide again.
     */
    private fun restoreVerdicts(validator: BasicJudgementValidator, task: DbTask, evaluationId: String, taskId: String) {
        try {
            if (task.answerSets.isEmpty) return
            validator.restore(task.answerSets.asSequence(), JudgementHistory.records(evaluationId, taskId))
        } catch (e: Exception) {
            LOGGER.warn("The verdicts of task $taskId of evaluation $evaluationId could not be restored for its judgement: ${e.message}", e)
        }
    }

    /**
     * Records that this task is running right now. Called regularly while the task is running, so that it is known
     * for how long the server was not running, if the task is continued after a restart of the server.
     */
    fun heartbeat() {
        this.store.transactional {
            this.dbTask.lastAlive = System.currentTimeMillis()
        }
    }

    /**
     * Prepares this task, which was running when the server was stopped, to continue after the restart of the server:
     * its duration is extended by the time the server was not running, so that as much time is left as there was when
     * the server stopped.
     *
     * @param maxDowntime The longest time in milliseconds the server may have been stopped for the task to continue.
     * @return The number of seconds the duration was extended by, or null, if the task should not continue because
     * the server was stopped for too long.
     */
    fun continueAfterRestart(maxDowntime: Long): Long? = this.store.transactional {
        val now = System.currentTimeMillis()
        val lastAlive = this.dbTask.lastAlive
        val duration = this.duration
        if (lastAlive == null || duration == null) {
            /* Not known when the server stopped (or no time limit): the task continues with its duration as it is. */
            this.dbTask.lastAlive = now
            0L
        } else {
            val downtime = maxOf(0L, now - lastAlive)
            if (downtime > maxDowntime) {
                null
            } else {
                val added = (downtime + 999L) / 1000L
                this.duration = duration + added
                this.dbTask.lastAlive = now
                added
            }
        }
    }
}
