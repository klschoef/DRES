package dev.dres.data.model.run

import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.run.interfaces.Run
import dev.dres.data.model.run.interfaces.TaskRun
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.template.TemplateId
import dev.dres.data.model.template.task.options.DbConfiguredOption
import dev.dres.data.model.template.task.options.DbScoreOption
import dev.dres.data.model.template.task.options.DbTaskOption
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.filter.basics.AcceptAllSubmissionFilter
import dev.dres.run.filter.basics.SubmissionFilter
import dev.dres.run.filter.basics.CombiningSubmissionFilter
import dev.dres.run.score.Scoreable
import dev.dres.run.score.TeamGrouping
import dev.dres.run.score.scoreboard.MaxNormalizingScoreBoard
import dev.dres.run.score.scoreboard.Scoreboard
import dev.dres.run.score.scorer.*
import dev.dres.run.transformer.MapToSegmentTransformer
import dev.dres.run.transformer.SubmissionTaskMatchTransformer
import dev.dres.run.transformer.basics.SubmissionTransformer
import dev.dres.run.transformer.basics.CombiningSubmissionTransformer
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.*
import java.lang.IndexOutOfBoundsException
import java.util.LinkedList
import org.slf4j.LoggerFactory

/**
 * Represents a concrete, interactive and synchronous [Run] of a [DbEvaluationTemplate].
 *
 * [InteractiveSynchronousEvaluation]s can be started, ended, and they can be used to create new [TaskRun]s and access the current [TaskRun].
 *
 * @author Ralph Gasser
 * @param 2.0.0
 */
class InteractiveSynchronousEvaluation(store: TransientEntityStore, evaluation: DbEvaluation) :
    AbstractEvaluation(store, evaluation) {

    init {
        store.transactional(true) { require(this.dbEvaluation.type == DbEvaluationType.INTERACTIVE_SYNCHRONOUS) { "Incompatible competition type ${this.dbEvaluation.type}. This is a programmer's error!" } }
        require(this.template.tasks.isNotEmpty()) { "Cannot create a run from a competition that doesn't have any tasks." }
        require(this.template.teams.isNotEmpty()) { "Cannot create a run from a competition that doesn't have any teams." }
    }

    companion object {
        private val LOGGER = LoggerFactory.getLogger(InteractiveSynchronousEvaluation::class.java)
    }

    /** List of [TaskRun]s registered for this [InteractiveSynchronousEvaluation]. */
    override val taskRuns = LinkedList<ISTaskRun>()


    private val apiTaskTemplates = this.template.tasks

    /** Returns the last [TaskRun]. */
    val currentTaskRun: AbstractInteractiveTask?
        get() = this.taskRuns.lastOrNull { it.taskTemplateId == this.apiTaskTemplates[this.templateIndex].id }

    /** The index of the task template this [InteractiveSynchronousEvaluation] is pointing to. */
    var templateIndex: Int = 0
        private set

    /** List of [Scoreboard]s maintained by this [NonInteractiveEvaluation]. */
    override val scoreboards: List<Scoreboard>

    init {
        /*
         * Remove tasks that were created but never started (e.g., because the server was stopped while the task was
         * still waiting for viewers, or because starting the task failed). They never ran and would otherwise block
         * the loading of subsequent tasks and the start of new tasks.
         */
        store.transactional {
            this.dbEvaluation.tasks.asSequence().filter {
                it.started == null && (it.status == DbTaskStatus.CREATED || it.status == DbTaskStatus.PREPARING) && it.answerSets.isEmpty
            }.toList().forEach {
                LOGGER.warn("Removing task ${it.id} of evaluation ${this.id}, which was created but never started.")
                it.delete()
            }
        }

        /* Load all ongoing tasks; a task that cannot be loaded must not prevent the evaluation from loading. */
        store.transactional(true) { this.dbEvaluation.tasks.asSequence().toList() }.forEach { dbTask ->
            try {
                ISTaskRun(dbTask)
            } catch (e: Exception) {
                LOGGER.error("Could not load task ${store.transactional(true) { dbTask.id }} of evaluation ${this.id}: ${e.message}", e)
            }
        }

        /*
         * Point to the task that was started last, so that the evaluation is where it was when the server was
         * stopped (and not at its first task again).
         */
        this.taskRuns.filter { it.started != null }.maxByOrNull { it.started ?: 0L }?.let { last ->
            val index = this.apiTaskTemplates.indexOfFirst { it.id == last.taskTemplateId }
            if (index >= 0) {
                this.templateIndex = index
            }
        }

        /* Prepare the evaluation scoreboards. */
        val teams = this.template.teams.asSequence().map { it.teamId }.toList()
        this.scoreboards = this.template.taskGroups.asSequence().map { group ->
            MaxNormalizingScoreBoard(group.name, this, teams, { task -> task.taskGroup == group.name }, group.name)
        }.toList()
    }

    /**
     * Returns the [ApiTaskTemplate] this [InteractiveSynchronousEvaluation] is currently pointing to.
     *
     * Requires an active database transaction.
     *
     * @return [ApiTaskTemplate]
     */
    fun getCurrentTaskTemplate(): ApiTaskTemplate = this.apiTaskTemplates[this.templateIndex]

    /**
     * Moves this [InteractiveSynchronousEvaluation] to the given task index.
     *
     * @param index The new task index to move to.
     */
    fun goTo(index: Int) {
        if (index < 0) throw IndexOutOfBoundsException("The template index must be greater or equal to zero.")
        if (index >= this.apiTaskTemplates.size) throw IndexOutOfBoundsException("The template index cannot exceed the number of templates.")
        this.templateIndex = index
    }

    override fun toString(): String = "InteractiveSynchronousCompetition(id=$id, name=${name})"

    /**
     * Represents a concrete [Run] of a [DbTaskTemplate]. [DbTask]s always exist within a [InteractiveSynchronousEvaluation].
     * As a [InteractiveSynchronousEvaluation], [DbTask]s can be started and ended, and they can be used to register [DbSubmission]s.
     */
    inner class ISTaskRun(task: DbTask) : AbstractInteractiveTask(store, task) {

        /** The [InteractiveSynchronousEvaluation] this [DbTask] belongs to.*/
        override val evaluationRun: InteractiveSynchronousEvaluation
            get() = this@InteractiveSynchronousEvaluation

        /** The position of this [DbTask] within the [InteractiveSynchronousEvaluation]. */
        override val position: Int
            get() = this@InteractiveSynchronousEvaluation.taskRuns.indexOf(this)

        /** The [SubmissionFilter] instance used by this [ISTaskRun]. */
        override val filter: SubmissionFilter

        override val transformer: SubmissionTransformer

        /** The [CachingTaskScorer] instance used by this [ISTaskRun]. */
        override val scorer: CachingTaskScorer

        /**
         * The total duration in seconds of this task. Usually determined by the [DbTaskTemplate] but can be adjusted! NULL represents perpetual task.
         *
         * An adjusted duration is stored with the [DbTask], so that it is still known after a restart of the server.
         */
        override var duration: Long? = this.store.transactional(true) { task.duration } ?: this.template.duration
            set(value) {
                field = value
                this.store.transactional {
                    this.dbTask.duration = value
                }
            }

        /** */
        override val teams: List<TeamId> =
            this@InteractiveSynchronousEvaluation.template.teams.map { it.teamId }.toList()

        init {

            check(this@InteractiveSynchronousEvaluation.taskRuns.isEmpty() || this@InteractiveSynchronousEvaluation.taskRuns.last().hasEnded) {
                "Cannot create a new task. Another task is currently running."
            }

            /* Initialize submission filter. */
            this.filter = store.transactional {
                if (task.template.taskGroup.type.submission.isEmpty) {
                    AcceptAllSubmissionFilter
                } else {
                    CombiningSubmissionFilter(
                        task.template.taskGroup.type.submission.asSequence().map { option ->
                            val parameters =
                                /* Parameters are stored as <OPTION>.<parameter>, e.g. LIMIT_CORRECT_PER_TEAM.limit */
                                task.template.taskGroup.type.configurations.query(DbConfiguredOption::key.startsWith("${option.description}."))
                                    .asSequence().map { it.key to it.value }.toMap()
                            option.newFilter(parameters)
                        }.toList()
                    )
                }
            }

            this.transformer = store.transactional {
                val mapToSegment = task.template.taskGroup.type.options.contains(DbTaskOption.MAP_TO_SEGMENT)
                if (mapToSegment) {
                    CombiningSubmissionTransformer(
                        listOf(
                            SubmissionTaskMatchTransformer(this.taskId),
                            MapToSegmentTransformer()
                        )
                    )
                } else {
                    SubmissionTaskMatchTransformer(this.taskId)
                }
            }

            /* Initialize task scorer. */
            this.scorer = store.transactional {
                /* Creates the scorer of this task for the given Scoreable. */
                fun newScorer(scoreable: Scoreable): TaskScorer = when (val scoreOption = task.template.taskGroup.type.score) {
                    DbScoreOption.KIS -> KisTaskScorer(
                        scoreable,
                        task.template.taskGroup.type.configurations.query(DbConfiguredOption::key.startsWith("${scoreOption.description}."))
                            /* the split[1] is okay, as DOMAIN.KEY is enforced in template manager (here, DOMAIN is scoreOption.description)*/
                            .asSequence().map { it.key.substringAfter(".") to it.value }.toMap(),
                        store,
                        dev.dres.run.InteractiveRunManager.COUNTDOWN_DURATION.toLong()
                    )

                    DbScoreOption.AVS -> AvsTaskScorer(scoreable, store)
                    DbScoreOption.LEGACY_AVS -> LegacyAvsTaskScorer(scoreable, store)
                    DbScoreOption.NOOP -> NoOpTaskScorer(scoreable)
                    else -> throw IllegalStateException("The task score option $scoreOption is currently not supported.")
                }

                /*
                 * The team score: teams that belong together (same name, apart from a trailing number) are scored by
                 * the same kind of scorer as if they were a single team.
                 */
                val representatives = TeamGrouping.representatives(
                    this@InteractiveSynchronousEvaluation.template.teams.map { it.teamId to (it.name ?: "") }
                )
                val groupScorer = newScorer(GroupedTaskScorer.groupScoreable(this, representatives))
                val teamScorer = if (groupScorer is AbstractTaskScorer) {
                    GroupedTaskScorer(groupScorer, representatives, store)
                } else {
                    null
                }

                /* The scores are calculated from the submissions this task keeps in memory. */
                CachingTaskScorer(newScorer(this), teamScorer) { this.getSubmissions() }
            }

            /* Only register the task run once it has been fully initialised, so that a failure does not leave a broken run behind. */
            this@InteractiveSynchronousEvaluation.taskRuns.add(this)
        }
    }
}
