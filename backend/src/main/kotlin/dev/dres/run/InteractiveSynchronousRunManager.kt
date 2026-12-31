package dev.dres.run

import dev.dres.mgmt.EvaluationChanges
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.run.audit.ChangeLog
import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.ViewerInfo
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.run.*
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.TaskRun
import dev.dres.data.model.submissions.*
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.task.TaskTemplateId
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.data.model.template.task.options.DbTaskOption
import dev.dres.data.model.template.task.options.Defaults.VIEWER_TIMEOUT_DEFAULT
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.RunManager.Companion.MAXIMUM_RUN_LOOP_ERROR_COUNT
import dev.dres.run.audit.AuditLogSource
import dev.dres.mgmt.admin.LoginLimit
import dev.dres.run.audit.AuditLogger
import dev.dres.run.audit.SubmissionLog
import dev.dres.run.eventstream.EventStreamProcessor
import dev.dres.run.eventstream.TaskEndEvent
import dev.dres.run.exceptions.IllegalRunStateException
import dev.dres.run.score.scoreboard.Scoreboard
import dev.dres.run.updatables.*
import dev.dres.run.validation.RepeatedItemRule
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.utilities.ReadyLatch
import jetbrains.exodus.database.*
import jetbrains.exodus.database.exceptions.DataIntegrityViolationException
import kotlinx.dnq.query.*
import kotlinx.dnq.util.findById
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.max

/**
 * An implementation of [RunManager] aimed at distributed execution having a single DRES Server instance and multiple
 * viewers connected via WebSocket. Before starting a [DbTask], all viewer instances are synchronized.
 *
 * @version 3.0.0
 * @author Ralph Gasser
 */
class InteractiveSynchronousRunManager(
    override val evaluation: InteractiveSynchronousEvaluation,
    override val store: TransientEntityStore
) : InteractiveRunManager, TransientStoreSessionListener {


    companion object {
        /** The [Logger] instance used by [InteractiveSynchronousRunManager]. */
        private val LOGGER = LoggerFactory.getLogger(InteractiveSynchronousRunManager::class.java)

        /**
         * A task that was running when the server was stopped continues after the restart of the server, if the server
         * was stopped for at most this time (in milliseconds). Otherwise, the task is ended.
         */
        private const val MAX_DOWNTIME_TO_CONTINUE_TASK = 30L * 60L * 1000L

        /** While a task is running, it is recorded this often (in milliseconds) that it is running. */
        private const val HEARTBEAT_INTERVAL = 2000L
    }

    /** Timestamp of when it was last recorded that the current task is running (see [AbstractInteractiveTask.heartbeat]). */
    private var lastHeartbeat = 0L

    /** Generates and returns [ApiRunProperties] for this [InteractiveAsynchronousRunManager]. */
    override val runProperties: ApiRunProperties
        get() = ApiRunProperties(
            this.evaluation.participantCanView,
            false,
            this.evaluation.allowRepeatedTasks,
            this.evaluation.limitSubmissionPreviews,
            this.evaluation.participantCanSeeHints,
            this.evaluation.judgementOverlap,
            this.evaluation.winnerAnimation,
            this.evaluation.loginsPerUser
        )

    /** [EvaluationId] of this [InteractiveSynchronousRunManager]. */
    override val id: EvaluationId
        get() = this.evaluation.id

    /** Name of this [InteractiveSynchronousRunManager]. */
    override val name: String
        get() = this.evaluation.name

    /** The [ApiEvaluationTemplate] executed by this [InteractiveSynchronousRunManager]. */
    override val template = this.evaluation.template

    /** The status of this [RunManager]. */
    @Volatile
    override var status: RunManagerStatus = if (this.evaluation.hasStarted) {
        RunManagerStatus.ACTIVE
    } else {
        RunManagerStatus.CREATED
    }
        private set

    /** Returns list [JudgementValidator]s associated with this [InteractiveSynchronousRunManager]. May be empty*/
    override val judgementValidators: List<JudgementValidator>
        get() = this.evaluation.taskRuns.mapNotNull { if (it.hasStarted && it.validator is JudgementValidator) it.validator else null }

    /**
     * A judge can change the verdicts for the task the evaluation is at: while it runs and after its end, until the
     * evaluation moves on to another task. The scores of earlier tasks do not change behind the back of everybody.
     */
    override val changeableJudgementValidators: List<JudgementValidator>
        get() = listOfNotNull(this.evaluation.currentTaskRun?.takeIf { it.hasStarted }?.validator as? JudgementValidator)

    /** List of [Scoreboard]s for this [InteractiveSynchronousRunManager]. */
    override val scoreboards: List<Scoreboard>
        get() = this.evaluation.scoreboards

    /** Internal data structure that tracks all [WebSocketConnection]s and their ready state. */
    private val readyLatch = ReadyLatch<ViewerInfo>()

    /** List of [Updatable] held by this [InteractiveSynchronousRunManager]. */
    private val updatables = mutableListOf<Updatable>()

    /** A lock for state changes to this [InteractiveSynchronousRunManager]. */
    private val stateLock = ReentrantReadWriteLock()

    /**
     * A lock that serialises the processing of submissions. Submission filters (e.g., limits per team) check the
     * submissions already stored; without serialisation, concurrent submissions could all pass these checks.
     *
     * It is the lock of the evaluation, which the judgement of its tasks uses as well: a verdict, with the rules
     * that follow from it, is not given while a submission is being processed, and the other way round.
     */
    private val submissionLock: Any
        get() = this.evaluation.submissionLock

    private fun checkContext(context: RunActionContext) {
        if (!context.isAdmin)
            throw IllegalAccessError("functionality of SynchronousInteractiveRunManager only available to administrators")
    }

    init {
        /* Loads optional updatable. */
        this.registerOptionalUpdatables()

        /*
         * The task that was running when the server was stopped (or crashed) continues: its duration is extended by
         * the time the server was not running. It is ended instead, if the server was stopped for too long. Any other
         * task that is still marked as running is ended.
         */
        val current = this.evaluation.currentTaskRun
        for (task in this.evaluation.taskRuns) {
            if (task.isRunning || task.status == ApiTaskStatus.RUNNING) {
                /* We exclude perpetual tasks here */
                if(task.duration != null){
                    val added = if (task === current && task.started != null) {
                        task.continueAfterRestart(MAX_DOWNTIME_TO_CONTINUE_TASK)
                    } else {
                        null
                    }
                    if (added == null) {
                        task.end()
                        LOGGER.info("Task ${task.taskId} of evaluation ${this.evaluation.id} was running when the server was stopped and has been ended.")
                    } else {
                        LOGGER.info("Task ${task.taskId} of evaluation ${this.evaluation.id} continues after the restart of the server; its duration was extended by $added s.")
                    }
                }
            }
        }

        /** Trigger score updates and re-enqueue pending submissions for judgement (if any). */
        this.evaluation.taskRuns.forEach { task ->
            task.getDbSubmissions().forEach { sub ->
                sub.answerSets.filter { v -> v.status eq DbVerdictStatus.INDETERMINATE }.asSequence().forEach {
                    task.validator.validate(it)
                }
            }
        }
    }

    override fun start(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.CREATED)
        checkContext(context)

        /* Start the run. */
        this.evaluation.start()

//        /* Enqueue WS message for sending */
//        RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.COMPETITION_START))

        /* Log and update status. */
        LOGGER.info("SynchronousRunManager ${this.id} started")
        this.status = RunManagerStatus.ACTIVE
    }

    override fun end(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.CREATED, RunManagerStatus.ACTIVE /*RunManagerStatus.TASK_ENDED*/)
        checkContext(context)

        /* End the run. */
        this.evaluation.end()

        /* Update status. */
        this.status = RunManagerStatus.TERMINATED

//        /* Enqueue WS message for sending */
//        RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.COMPETITION_END))

        LOGGER.info("SynchronousRunManager ${this.id} terminated")
    }

    /**
     * Updates the [ApiRunProperties] for the [InteractiveSynchronousEvaluation] backing this [InteractiveSynchronousRunManager].
     *
     * @param properties The set of new [ApiRunProperties]
     */
    override fun updateProperties(properties: ApiRunProperties) {
        store.transactional {
            this.evaluation.allowRepeatedTasks = properties.allowRepeatedTasks
            this.evaluation.limitSubmissionPreviews = properties.limitSubmissionPreviews
            this.evaluation.participantCanView = properties.participantCanView
            this.evaluation.participantCanSeeHints = properties.participantCanSeeHints
            properties.judgementOverlap?.let { this.evaluation.judgementOverlap = it } /* Left out: unchanged. */
            properties.winnerAnimation?.let { this.evaluation.winnerAnimation = it } /* Left out: unchanged. */
            properties.loginsPerUser?.let { this.evaluation.loginsPerUser = it } /* Left out: unchanged. */
        }
        /* With automatic rating by overlap: rate what is in the queues now; later submissions and verdicts are handled as they arrive. */
        this.judgementValidators.forEach { it.rateOverlapping() }
        /* With a limit of the logins per user: of the logins there are now, the latest of each user are kept; later logins are handled as they arrive. */
        LoginLimit.enforce(this)
    }

    /**
     * Returns the [DbTaskTemplate] this [InteractiveAsynchronousRunManager] is currently pointing to.
     *
     * Requires an active database transaction.
     *
     * @return [DbTaskTemplate]
     */
    override fun currentTaskTemplate(context: RunActionContext): ApiTaskTemplate {
        checkStatus(RunManagerStatus.CREATED, RunManagerStatus.ACTIVE)
        return this.evaluation.getCurrentTaskTemplate()
    }

    override fun previous(context: RunActionContext): Boolean = this.stateLock.write {
        checkContext(context)
        val newIndex = this.evaluation.templateIndex - 1
        return try {
            this.goTo(context, newIndex)
            true
        } catch (e: IndexOutOfBoundsException) {
            false
        }
    }

    override fun next(context: RunActionContext): Boolean = this.stateLock.write {
        checkContext(context)
        val newIndex = this.evaluation.templateIndex + 1
        return try {
            this.goTo(context, newIndex)
            true
        } catch (e: IndexOutOfBoundsException) {
            false
        }
    }

    override fun goTo(context: RunActionContext, index: Int) = this.stateLock.write {
        checkStatus(RunManagerStatus.ACTIVE)
        assureNoRunningTask()
        if (index >= 0 && index < this.template.tasks.size) {
            /* Update active task. */
            this.evaluation.goTo(index)

            /* Clear ready latch */
            this.readyLatch.clear()

            LOGGER.info("SynchronousRunManager ${this.id} set to task $index")
        } else {
            throw IndexOutOfBoundsException("Index $index is out of bounds for the number of available tasks.")
        }
    }

    override fun startTask(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.ACTIVE)
        assureNoRunningTask()
        checkContext(context)

        val currentTaskTemplate = this.currentTaskTemplate(context)
        if (!this.evaluation.allowRepeatedTasks && this.evaluation.taskRuns.any { it.template.id == currentTaskTemplate.id }) {
            throw IllegalStateException("Task '${currentTaskTemplate.name}' has already been used.")
        }

        val dbTask = this.store.transactional {

            val dbTaskTemplate = DbTaskTemplate.filter { it.id eq currentTaskTemplate.id!! }.first()

            /* create task, needs to be persisted before run can be created */
            val dbTask = DbTask.new {
                status = DbTaskStatus.CREATED
                evaluation = this@InteractiveSynchronousRunManager.evaluation.dbEvaluation
                template = dbTaskTemplate
            }

            dbTask
        }
        val dbTaskId = this.store.transactional(true) { dbTask.id }

        try {
            this.store.transactional {

                /* Create and prepare pipeline for submission. */
                val created = this.evaluation.ISTaskRun(dbTask)

                /* The submissions of the earlier tasks need not be kept in memory anymore; they are read again if somebody asks for them. */
                this.evaluation.taskRuns.forEach { if (it !== created) it.submissions.release() }

                /*
                 * Reset the ReadyLatch (before the task enters the PREPARING state): viewers load the task hint and
                 * report ready once the task has been started. Viewers that do not report back are ignored after the timeout.
                 */
                this.readyLatch.reset(VIEWER_TIMEOUT_DEFAULT)

                /* Update status. */
                this.evaluation.currentTaskRun!!.prepare()
            }
        } catch (e: Throwable) {
            /* Remove the task that could not be started; otherwise it would block this evaluation (also after a restart). */
            LOGGER.error("Could not start task with task template ${currentTaskTemplate.id} in evaluation ${this.id}: ${e.message}", e)
            this.evaluation.taskRuns.removeIf { it.taskId == dbTaskId }
            this.store.transactional {
                DbTask.filter { it.id eq dbTaskId }.firstOrNull()?.delete()
            }
            throw e
        }


        LOGGER.info("SynchronousRunManager ${this.id} started task ${this.evaluation.currentTaskRun?.taskId} with task template ${this.evaluation.getCurrentTaskTemplate().id}.")

        this.evaluation.currentTaskRun!!.taskId
    }

    override fun abortTask(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.ACTIVE)
        assertTaskPreparingOrRunning()
        checkContext(context)

        this.store.transactional {
            /* End TaskRun and persist. */
            this.currentTask(context)?.end()
        }

//        /* Enqueue WS message for sending */
//        RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.TASK_END, this.currentTask(context)?.taskId))
        LOGGER.info("SynchronousRunManager ${this.id} aborted task ${this.evaluation.currentTaskRun?.taskId} with task template ${this.evaluation.getCurrentTaskTemplate().id}.")
    }

    /** List of [DbTask] for this [InteractiveSynchronousRunManager]. */
    override fun tasks(context: RunActionContext): List<AbstractInteractiveTask> = this.evaluation.taskRuns

    /**
     * Returns the currently active [DbTask]s or null, if no such task is active.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @return [DbTask] or null
     */
    override fun currentTask(context: RunActionContext) =
        when (this.evaluation.currentTaskRun?.status) {
            ApiTaskStatus.PREPARING,
            ApiTaskStatus.RUNNING,
            ApiTaskStatus.ENDED -> this.evaluation.currentTaskRun

            else -> null
        }


    /**
     * Returns [DbTask]s for a specific task [EvaluationId]. May be empty.
     *
     * @param taskId The [EvaluationId] of the [TaskRun].
     */
    override fun taskForId(context: RunActionContext, taskId: EvaluationId) =
        this.evaluation.taskRuns.find { it.taskId == taskId }

    /**
     * List of all [DbSubmission]s for this [InteractiveAsynchronousRunManager], irrespective of the [DbTask] it belongs to.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @return List of [DbSubmission]s.
     */
    override fun allSubmissions(context: RunActionContext): List<DbSubmission> =
        this.evaluation.taskRuns.flatMap { it.getDbSubmissions() }


    /**
     * Returns the [DbSubmission]s for all currently active [DbTask]s or an empty [List], if no such task is active.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @return List of [DbSubmission]s for the currently active [DbTask]
     */
    override fun currentSubmissions(context: RunActionContext): List<DbSubmission> =
        this.currentTask(context)?.getDbSubmissions()?.toList() ?: emptyList()


    /**
     * Returns the number of [DbTask]s held by this [RunManager].
     *
     * @return The number of [DbTask]s held by this [RunManager]
     */
    override fun taskCount(context: RunActionContext): Int = this.evaluation.taskRuns.size

    /**
     * Adjusts the duration of the current [DbTask] by the specified amount. Amount can be either positive or negative.
     *
     * @param s The number of seconds to adjust the duration by.
     * @return Time remaining until the task will end in milliseconds
     *
     * @throws IllegalArgumentException If the specified correction cannot be applied.
     * @throws IllegalStateException If [RunManager] was not in wrong [RunManagerStatus].
     */
    override fun adjustDuration(context: RunActionContext, s: Int): Long = this.stateLock.write {
        checkContext(context)

        /* Obtain task and perform sanity check. */
        val task = this.currentTask(context)
            ?: throw IllegalStateException("SynchronizedRunManager is in status ${this.status} but has no active TaskRun. This is a serious error!")
        check(task.isRunning) { "Task run '${this.name}.${task.position}' is currently not running. This is a programmer's error!" }
        check(task.duration != null){"Task run '${this.name}.${task.position}' runs perpetually. This is a programmer's error!"}

        /* Adjust duration. */
        val newDuration = task.duration!! + s
        if ((newDuration * 1000L - (System.currentTimeMillis() - task.started!!)) < 0) {
            throw IllegalArgumentException("New duration $s can not be applied because too much time has already elapsed.")
        }
        task.duration = newDuration
        return (task.duration!! * 1000L - (System.currentTimeMillis() - task.started!!))
    }

    /**
     * Returns the time in milliseconds that is left until the end of the current [DbTask].
     * Only works if the [RunManager] is in right [RunManagerStatus]. If no task is running,
     * this method returns -1L. If the task is to run perpetually, NULL is returned.
     *
     * @return Time remaining until the task will end or -1, if no task is running. NULL if the task runs perpetually.
     */
    override fun timeLeft(context: RunActionContext): Long? {
        return if(this.evaluation.currentTaskRun?.duration == null){
            null
        }else{
        if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.RUNNING) {
            val currentTaskRun = this.currentTask(context)
                ?: throw IllegalStateException("SynchronizedRunManager is in status ${this.status} but has no active TaskRun. This is a serious error!")
            max(
                0L,
                currentTaskRun.duration!! * 1000L - (System.currentTimeMillis() - currentTaskRun.started!!) + InteractiveRunManager.COUNTDOWN_DURATION
            )
        } else {
            -1L
        }}
    }

    /**
     * Returns the time in milliseconds that has elapsed since the start of the current [DbTask].
     * Only works if the [RunManager] is in wrong [RunManagerStatus]. If no task is running, this method returns -1L.
     *
     * @return Time remaining until the task will end or -1, if no task is running.
     */
    override fun timeElapsed(context: RunActionContext): Long {
        return if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.RUNNING) {
            val currentTaskRun = this.currentTask(context)
                ?: throw IllegalStateException("SynchronizedRunManager is in status ${this.status} but has no active TaskRun. This is a serious error!")
            System.currentTimeMillis() - (currentTaskRun.started!! + InteractiveRunManager.COUNTDOWN_DURATION)
        } else {
            -1L
        }
    }

    /**
     * Lists  all WebsSocket session IDs for viewer instances currently registered to this [InteractiveSynchronousRunManager].
     *
     * @return Map of session ID to ready state.
     */
    override fun viewers(): HashMap<ViewerInfo, Boolean> = this.readyLatch.state()

    /**
     * Can be used to manually override the READY state of a viewer. Can be used in case a viewer hangs in the PREPARING_TASK phase.
     *
     * @param viewerId The ID of the viewer's WebSocket session.
     */
    override fun overrideReadyState(context: RunActionContext, viewerId: String): Boolean {
        checkStatus(RunManagerStatus.ACTIVE)
        assertTaskPreparingOrRunning()
        checkContext(context)

        return try {
            val viewer = this.readyLatch.state().keys.find { it.sessionToken == viewerId }
            if (viewer != null) {
                this.readyLatch.setReady(viewer)
                true
            } else {
                false
            }
        } catch (e: IllegalArgumentException) {
            false
        }
    }

//    /**
//     * Processes WebSocket [ClientMessage] received by the [RunExecutor].
//     *
//     * @param connection The [WebSocketConnection] through which the message was received.
//     * @param message The [ClientMessage] received.
//     */
//    override fun wsMessageReceived(
//        connection: WebSocketConnection,
//        message: ClientMessage
//    ): Boolean =
//        this.stateLock.read {
//            when (message.type) {
//                ClientMessageType.ACK -> {
//                    this.store.transactional(true) {
//                        if (this.evaluation.currentTask?.status == DbTaskStatus.PREPARING) {
//                            this.readyLatch.setReady(connection)
//                        }
//                    }
//                }
//                ClientMessageType.REGISTER -> this.readyLatch.register(connection)
//                ClientMessageType.UNREGISTER -> this.readyLatch.unregister(connection)
//                ClientMessageType.PING -> {
//                } //handled in [RunExecutor]
//            }
//            return true
//        }

    override fun viewerPreparing(taskTemplateId: TaskTemplateId, rac: RunActionContext, viewerInfo: ViewerInfo) {

        val currentTemplateId = this.evaluation.getCurrentTaskTemplate().id

        if (taskTemplateId == currentTemplateId) {
            this.readyLatch.register(viewerInfo)
        }

    }

    override fun viewerReady(taskTemplateId: TaskTemplateId, rac: RunActionContext, viewerInfo: ViewerInfo) {

        val currentTemplateId = this.evaluation.getCurrentTaskTemplate().id

        if (taskTemplateId == currentTemplateId) {
//            val status = this.evaluation.currentTaskRun?.status
//            if (status == ApiTaskStatus.PREPARING) {
            /* Since the viewer does send the ready message too early, we cannot care whether the task is (already) preparing or not */
                this.readyLatch.register(viewerInfo) //avoid redying previously untracked viewers
                this.readyLatch.setReady(viewerInfo)
//            }
        }

    }

    /**
     * Processes incoming [ApiSubmission]s. If a [DbTask] is running then that [ApiSubmission] will usually
     * be associated with that [DbTask].
     *
     * This method will not throw an exception and instead return false if a [ApiSubmission] was
     * ignored for whatever reason (usually a state mismatch). It is up to the caller to re-invoke
     * this method again.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @param submission [ApiSubmission] that should be registered.
     */
    override fun postSubmission(context: RunActionContext, submission: ApiClientSubmission) : ApiSubmission = synchronized(this.submissionLock) {

        /* Phase 1: Basic lookups required for validation (read-only). */
        val (task, transformedSubmission) = this.store.transactional(true) {
            val task =
                this.currentTask(context) ?: throw IllegalStateException("Could not find ongoing task in run manager.")
            check(task.isRunning) { "Task run '${this.name}.${task.position}' is currently not running." }

            /* Update submission with contextual information. */
            submission.userId = context.userId
            submission.teamId = context.teamId()
            submission.answerSets.forEach {
                it.taskId = task.taskId /* All answers are explicitly associated with the running task. */
            }

            /* Apply transformer(s) to submission. */
            val transformedSubmission = task.transformer.transform(submission)


            /* Run submission through all the filters. */
            task.filter.acceptOrThrow(transformedSubmission)
            task to transformedSubmission
        }

        /* Phase 2: Create DbSubmission, apply transformers and validate it. */
        this.store.transactional {
            /* Convert submission to database representation. */
            val db = transformedSubmission.toNewDb()

            /* Check if there are answers left after transformation */
            if (db.answerSets.isEmpty) {
                throw IllegalStateException("Submission contains no valid answer sets.")
            }

            /* Apply validators to each answer set. */
            val ignoreRepeatedItems = RepeatedItemRule.appliesTo(this.template.taskTypes.find { type -> type.name == task.template.taskType })
            db.answerSets.asSequence().forEach {
                if (ignoreRepeatedItems && RepeatedItemRule.hasCorrect(it)) {
                    /* The member already has a correct submission for this item: the answer set is neither validated nor judged. */
                    it.status = DbVerdictStatus.UNDECIDABLE
                    (task.validator as? JudgementValidator)?.ignored(it)
                } else {
                    task.validator.validate(it)
                }
            }

            db.toApi()
        }
    }

    /**
     * Processes incoming [DbSubmission]s. If a [DbTask] is running then that [DbSubmission] will usually
     * be associated with that [DbTask].
     *
     * @param context The [RunActionContext] used for the invocation.
     * @param submissionId The [EvaluationId] of the [DbSubmission] to update.
     * @return True on success, false otherwise.
     */
    override fun updateSubmission(
        context: RunActionContext,
        submissionId: SubmissionId,
        submissionStatus: ApiVerdictStatus
    ): Boolean = this.store.transactional {
            val answerSet = DbAnswerSet.filter { it.submission.submissionId eq submissionId }.singleOrNull()
                ?: throw IllegalArgumentException("Could not find submission with ID ${submissionId}.")

            /* Actual update - currently, only status update is allowed */
            val newStatus = submissionStatus.toDb()
            if (answerSet.status != newStatus) {
                answerSet.status = newStatus
                true
            } else {
                false
            }
    }



    /**
     *
     */
    override fun reScore(taskId: TaskId) {
        val task = evaluation.taskRuns.find { it.taskId == taskId }
        task?.scorer?.invalidate()
    }

    /**
     * Method that orchestrates the internal progression of the [InteractiveSynchronousEvaluation].
     *
     * Implements the main run-loop.
     */
    override fun run() {
        /* Preparation . */
        this.stateLock.read {
            this.store.transactional {
                this.updatables.sortBy { it.phase } /* Sort list of by [Phase] in ascending order. */
                AccessManager.registerRunManager(this) /* Register the run manager with the access manager. */
            }
        }

        /* With a limit of the logins per user: of the logins there are now, the latest of each user are kept; later logins are handled as they arrive. */
        LoginLimit.enforce(this)

        /** Add this InteractiveSynchronousRunManager as a listener for changes to the data store. */
        this.store.addListener(this)

        /* Initialize error counter. */
        var errorCounter = 0

        /* Start [InteractiveSynchronousRunManager]; main run-loop. */
        while (this.status != RunManagerStatus.TERMINATED) {
            try {
                /* Obtain lock on current state. */
                this.stateLock.read {
                    this.store.transactional {
                        /* 1) Invoke all relevant [Updatable]s. */
                        this.invokeUpdatables()

                        /* 2) Process internal state updates (if necessary). */
                        this.internalStateUpdate()
                    }
                }

                /* 3) Yield to other threads. */
                Thread.sleep(500)

                /* 4) Reset error counter and yield to other threads. */
                errorCounter = 0
            } catch (ie: InterruptedException) {
                LOGGER.info("Interrupted SynchronousRunManager, exiting")
                return
            } catch (e: Throwable) {
                LOGGER.error(
                    "Uncaught exception in run loop for competition run ${this.id}. Loop will continue to work but this error should be handled!",
                    e
                )
                LOGGER.error("This is the ${++errorCounter}. in a row, will terminate loop after $MAXIMUM_RUN_LOOP_ERROR_COUNT errors")

                // oh shit, something went horribly, horribly wrong
                if (errorCounter >= MAXIMUM_RUN_LOOP_ERROR_COUNT) {
                    LOGGER.error("Reached maximum consecutive error count, terminating loop")
                    break //terminate loop
                }
            }
        }

        /* Remove this InteractiveSynchronousRunManager as a listener for changes to the data store. */
        this.store.removeListener(this)

        /* Finalization. */
        this.stateLock.read {
            this.store.transactional {
                this.invokeUpdatables() /* Invoke [Updatable]s one last time. */
                AccessManager.deregisterRunManager(this) /* De-register this run manager with the access manager. */
            }
        }

        LOGGER.info("SynchronousRunManager ${this.id} reached end of run logic.")
    }

    /**
     * Invokes all [Updatable]s registered with this [InteractiveSynchronousRunManager].
     */
    private fun invokeUpdatables() {
        val runStatus = this.status
        val taskStatus = this.evaluation.currentTaskRun?.status
        this.updatables.forEach {
            if (it.shouldBeUpdated(runStatus, taskStatus)) {
                it.update(runStatus, taskStatus)
            }
        }
    }

    /**
     * This is an internal method that facilitates internal state updates to this [InteractiveSynchronousRunManager],
     * i.e., status updates that are not triggered by an outside interaction.
     */
    private fun internalStateUpdate() {
        /** Case 1: Facilitates internal transition from RunManagerStatus.PREPARING_TASK to RunManagerStatus.RUNNING_TASK. */
        if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.PREPARING && this.readyLatch.allReadyOrTimedOut()) {
            this.stateLock.write {
                this.evaluation.currentTaskRun!!.start()
                AuditLogger.taskStart(
                    this.id,
                    this.evaluation.currentTaskRun!!.taskId,
                    this.evaluation.getCurrentTaskTemplate(),
                    AuditLogSource.INTERNAL,
                    null
                )
            }

//            /* Enqueue WS message for sending */
//            RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.TASK_START, this.evaluation.currentTask?.taskId))
        }

        /** Case 2: Facilitates internal transition from RunManagerStatus.RUNNING_TASK to RunManagerStatus.TASK_ENDED due to timeout, if possible */
        if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.RUNNING && this.evaluation.currentTaskRun!!.duration != null) {
            this.stateLock.write {
                val task = this.evaluation.currentTaskRun!!
                val timeLeft = max(
                    0L,
                    task.duration!! * 1000L - (System.currentTimeMillis() - task.started!!) + InteractiveRunManager.COUNTDOWN_DURATION
                )
                if (timeLeft <= 0) {
                    task.end()
                    AuditLogger.taskEnd(this.id, this.evaluation.currentTaskRun!!.taskId, AuditLogSource.INTERNAL, null)
                    ChangeLog.evaluation(null, ApiChangeAction.STOPPED, this.id, this.name, "Task '${task.template.name}'", "ended: its time is over", fields = ChangeLog.fields {
                        all(EvaluationChanges.task(this@InteractiveSynchronousRunManager, task.template, task.duration))
                        fact("How it ended", "Its time was over (ended by the server)")
                        fact("Submissions", task.getSubmissions().size)
                    })
                    EventStreamProcessor.event(TaskEndEvent(this.id, task.taskId))

//                    /* Enqueue WS message for sending */
//                    RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.TASK_END, this.evaluation.currentTask?.taskId))
                } else {
                    /* Record regularly that the task is running, so that it can continue after a restart of the server. */
                    val now = System.currentTimeMillis()
                    if (now - this.lastHeartbeat >= HEARTBEAT_INTERVAL) {
                        this.lastHeartbeat = now
                        task.heartbeat()
                    }
                }
            }
        }
    }

    /**
     * Applies the [DbTaskOption.PROLONG_ON_SUBMISSION] and [DbSubmissionOption.LIMIT_CORRECT_PER_TEAM] options.
     */
    private fun registerOptionalUpdatables() {
        /* Determine if any task should be prolonged upon submission. */
        val prolongOnSubmit =
            this.template.taskTypes.flatMap { it.taskOptions }.contains(ApiTaskOption.PROLONG_ON_SUBMISSION)
        if (prolongOnSubmit) {
            this.updatables.add(ProlongOnSubmitUpdatable(this))
        }

        /* Determine if any task should be ended once submission threshold per team is reached. */
        val endOnSubmit = this.template.taskTypes.flatMap { it.submissionOptions }
            .contains(ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM) //FIXME should take into account all limits
        if (endOnSubmit) {
            this.updatables.add(EndOnSubmitUpdatable(this))
        }
    }

    /**
     * Checks if the [InteractiveSynchronousRunManager] is in one of the given [RunManagerStatus] and throws an exception, if not.
     *
     * @param status List of expected [RunManagerStatus].
     */
    private fun checkStatus(vararg status: RunManagerStatus) {
        if (this.status !in status) throw IllegalRunStateException(this.status)
    }

    /**
     * Internal assertion method that makes sure that a task is either preparing or running.
     *
     * @throws IllegalArgumentException If task is neither preparing nor running.
     */
    private fun assertTaskPreparingOrRunning() {
        val status = this.evaluation.currentTaskRun?.status
        if (status != ApiTaskStatus.RUNNING && status != ApiTaskStatus.PREPARING) throw IllegalStateException("Task is neither preparing nor running.")
    }

    /**
     * Internal assertion method that makes sure that no task is running.
     *
     * @throws IllegalArgumentException If task is neither preparing nor running.
     */
    private fun assureNoRunningTask() {
        /* A task that is still preparing (waiting for viewers) counts as running; switching away from it would leave it dangling. */
        if (this.evaluation.taskRuns.any { it.status == ApiTaskStatus.RUNNING || it.status == ApiTaskStatus.PREPARING }) throw IllegalStateException("Task is already running!")
    }

    /**
     * Convenience method: Tries to find a matching [TeamId] in the context of this [InteractiveSynchronousRunManager]
     * for the user associated with the current [RunActionContext].
     *
     * @return [TeamId]
     */
    private fun RunActionContext.teamId(): TeamId {
        val userId = this.userId
        return this@InteractiveSynchronousRunManager.template.teams.singleOrNull { t -> t.users.any { it.id == userId } }?.teamId
            ?: throw IllegalArgumentException("Could not find matching team for user, which is required for interaction with this run manager.")
    }

    /**
     * [TransientStoreSessionListener] implementation: Currently has no effect.
     */
    override fun afterConstraintsFail(
        session: TransientStoreSession,
        exceptions: Set<DataIntegrityViolationException>
    ) {
        /* No op. */
    }

    /**
     * [TransientStoreSessionListener] implementation: Currently has no effect.
     *
     * @param session The [TransientStoreSession] that triggered the invocation.
     * @param changedEntities The [TransientEntityChange]s for the transaction.
     */
    override fun beforeFlushBeforeConstraints(
        session: TransientStoreSession,
        changedEntities: Set<TransientEntityChange>
    ) {
        /* No op. */
    }

    /**
     * [TransientStoreSessionListener] implementation: Reacts to changes to the [DbAnswerSet] entity and invalidates [Scoreboard]s and [Scorer]s if necessary.
     *
     * @param session The [TransientStoreSession] that triggered the invocation.
     * @param changedEntities The [TransientEntityChange]s for the transaction.
     */
    override fun flushed(session: TransientStoreSession, changedEntities: Set<TransientEntityChange>) {
        if (!session.isReadonly) {
            /* The answer sets of this evaluation that have been added or changed, by task. */
            val changed = HashMap<TaskId, MutableList<String>>()
            for (c in changedEntities) {
                /*
                 * An answer set that has been removed (its evaluation was deleted) cannot be looked up anymore, and
                 * there is nothing to bring up to date for it.
                 */
                if (c.changeType == EntityChangeType.REMOVE) continue
                if (c.transientEntity.persistentEntity.type == "DbAnswerSet") {
                    val xdId = c.transientEntity.persistentEntity.id.toString()
                    val answerSet = DbAnswerSet.findById(xdId)
                    val task = answerSet.task
                    if (this.evaluation.id == task.evaluation.id) {
                        changed.getOrPut(task.id) { ArrayList() }.add(xdId)
                        /* A verdict that has changed after the submission was taken is noted in the submission log. */
                        if (c.changeType == EntityChangeType.UPDATE) SubmissionLog.changed(answerSet)
                    }
                }
            }
            for ((taskId, xdIds) in changed) {
                val t = this.taskForId(RunActionContext.INTERNAL, taskId) ?: continue
                /* First the submissions, then the scores: whoever calculates scores from now on finds the change. */
                t.answerSetsChanged(xdIds)
                t.scorer.invalidate()
            }
            if (changed.isNotEmpty()) {
                this.scoreboards.forEach { it.invalidate() }
            }
        }
    }
}
