package dres.integration

import dev.dres.DRES
import dev.dres.run.validation.judged.BasicJudgementValidator
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbAnswerType
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.team.DbTeam
import dev.dres.run.audit.JudgementHistory
import dev.dres.data.model.run.DbEvaluationType
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.DbTaskStatus
import dev.dres.data.model.run.InteractiveSynchronousEvaluation
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.task.options.DbScoreOption
import dev.dres.data.model.template.task.options.DbTargetOption
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import kotlinx.dnq.query.size
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.UUID

/**
 * Integration tests for SYNC (Interactive Synchronous) evaluation execution (issue #489).
 *
 * Tests the state machine of [InteractiveSynchronousEvaluation] — start, task lifecycle,
 * navigation (next / previous / goTo), and ending the evaluation.
 */
class EvaluationExecutionSyncTest : AbstractDresIntegrationTest() {

    /**
     * Creates a DbTask (committed), then creates an ISTaskRun in a separate transaction.
     * Mirrors the two-phase approach used by InteractiveSynchronousRunManager.startTask().
     */
    private fun createISTaskRun(
        eval: InteractiveSynchronousEvaluation,
        templateId: String,
        prepare: Boolean = false
    ): InteractiveSynchronousEvaluation.ISTaskRun {
        val dbTask = store.transactional {
            DbTask.new {
                status = DbTaskStatus.CREATED
                evaluation = eval.dbEvaluation
                this.template = DbTaskTemplate.filter { it.id eq templateId }.first()
            }
        }
        return store.transactional {
            eval.ISTaskRun(dbTask).also { if (prepare) it.prepare() }
        }
    }

    private fun buildSyncEvaluation(taskCount: Int = 3, teamCount: Int = 2): InteractiveSynchronousEvaluation {
        val col = createTestCollection()
        val template = createTemplateShell("sync-${UUID.randomUUID()}", teamCount = teamCount)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        repeat(taskCount) { i -> addTask(template, group, col, "Task-$i", idx = i) }
        val dbEval = createEvaluation(template, "sync-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        return store.transactional { InteractiveSynchronousEvaluation(store, dbEval) }
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    @Test
    fun `fresh evaluation has not started and has not ended`() {
        val eval = buildSyncEvaluation()
        assertFalse(eval.hasStarted)
        assertFalse(eval.hasEnded)
        assertFalse(eval.isRunning)
    }

    @Test
    fun `start sets hasStarted to true`() {
        val eval = buildSyncEvaluation()
        store.transactional { eval.start() }
        assertTrue(eval.hasStarted)
        assertTrue(eval.isRunning)
        assertFalse(eval.hasEnded)
    }

    @Test
    fun `starting an already-started evaluation throws`() {
        val eval = buildSyncEvaluation()
        store.transactional { eval.start() }
        assertThrows(IllegalStateException::class.java) {
            store.transactional { eval.start() }
        }
    }

    @Test
    fun `end after start sets hasEnded to true`() {
        val eval = buildSyncEvaluation()
        store.transactional { eval.start() }
        store.transactional { eval.end() }
        assertTrue(eval.hasEnded)
        assertFalse(eval.isRunning)
    }

    @Test
    fun `end without prior start still ends the evaluation`() {
        val eval = buildSyncEvaluation()
        store.transactional { eval.end() }
        assertTrue(eval.hasEnded)
    }

    // ── Task index navigation ──────────────────────────────────────────────────

    @Test
    fun `templateIndex starts at zero`() {
        val eval = buildSyncEvaluation(taskCount = 3)
        assertEquals(0, eval.templateIndex)
    }

    @Test
    fun `goTo moves the template index`() {
        val eval = buildSyncEvaluation(taskCount = 3)
        eval.goTo(2)
        assertEquals(2, eval.templateIndex)
    }

    @Test
    fun `goTo below zero throws IndexOutOfBoundsException`() {
        val eval = buildSyncEvaluation(taskCount = 3)
        assertThrows(IndexOutOfBoundsException::class.java) { eval.goTo(-1) }
    }

    @Test
    fun `goTo beyond task list throws IndexOutOfBoundsException`() {
        val eval = buildSyncEvaluation(taskCount = 3)
        assertThrows(IndexOutOfBoundsException::class.java) { eval.goTo(3) }
    }

    @Test
    fun `getCurrentTaskTemplate returns task at current index`() {
        val eval = buildSyncEvaluation(taskCount = 3)
        val first = store.transactional(true) { eval.getCurrentTaskTemplate() }
        eval.goTo(2)
        val third = store.transactional(true) { eval.getCurrentTaskTemplate() }
        assertNotEquals(first.id, third.id)
    }

    @Test
    fun `goTo boundary — last index is accessible`() {
        val eval = buildSyncEvaluation(taskCount = 5)
        assertDoesNotThrow { eval.goTo(4) }
        assertEquals(4, eval.templateIndex)
    }

    // ── Task run lifecycle ─────────────────────────────────────────────────────

    @Test
    fun `no task runs exist on a fresh evaluation`() {
        val eval = buildSyncEvaluation()
        assertTrue(eval.taskRuns.isEmpty())
        assertNull(eval.currentTaskRun)
    }

    @Test
    fun `creating an ISTaskRun adds it to taskRuns`() {
        val eval = buildSyncEvaluation()
        store.transactional { eval.start() }
        val tmplId = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        createISTaskRun(eval, tmplId)

        assertEquals(1, eval.taskRuns.size)
    }

    @Test
    fun `the judgement of a task works under the lock of its evaluation`() {
        val col = createTestCollection()
        val template = createTemplateShell("sync-judge-${UUID.randomUUID()}", teamCount = 2)
        val group = addTaskTypeAndGroup(template, "AVS", "AVS", "AVS", "JUDGEMENT")
        addTask(template, group, col, "Judge-Task")
        val dbEval = createEvaluation(template, "sync-judge-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        val eval = store.transactional { InteractiveSynchronousEvaluation(store, dbEval) }
        store.transactional { eval.start() }
        val tmplId = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        val task = createISTaskRun(eval, tmplId)

        /*
         * Submissions are processed under the lock of the evaluation. The validator gives its verdicts under the
         * same lock, so that a verdict and a submission never decide at the same time (see AbstractEvaluation).
         */
        val validator = task.validator as BasicJudgementValidator
        val sequence = BasicJudgementValidator::class.java.getDeclaredField("sequence").apply { isAccessible = true }.get(validator)
        assertTrue(eval.submissionLock === sequence)
    }

    @Test
    fun `ISTaskRun can be prepared and then ended`() {
        val eval = buildSyncEvaluation()
        store.transactional { eval.start() }
        val tmplId = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        val taskRun = createISTaskRun(eval, tmplId, prepare = true)

        assertEquals(ApiTaskStatus.PREPARING, taskRun.status)

        store.transactional { taskRun.start() }
        assertEquals(ApiTaskStatus.RUNNING, taskRun.status)

        store.transactional { taskRun.end() }
        assertEquals(ApiTaskStatus.ENDED, taskRun.status)
        assertTrue(taskRun.hasEnded)
    }

    @Test
    fun `creating second ISTaskRun while first is running throws`() {
        val eval = buildSyncEvaluation(taskCount = 2)
        store.transactional { eval.start() }
        val tmplId0 = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        createISTaskRun(eval, tmplId0) // first run — not ended

        eval.goTo(1)
        val tmplId1 = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        // Pre-create DbTask so the transaction in assertThrows only contains ISTaskRun creation
        val dbTask2 = store.transactional {
            DbTask.new {
                status = DbTaskStatus.CREATED
                evaluation = eval.dbEvaluation
                this.template = DbTaskTemplate.filter { it.id eq tmplId1 }.first()
            }
        }
        assertThrows(IllegalStateException::class.java) {
            store.transactional { eval.ISTaskRun(dbTask2) }
        }
    }

    @Test
    fun `task run can be repeated if previous one has ended`() {
        val eval = buildSyncEvaluation(taskCount = 1)
        store.transactional { eval.start() }
        val tmplId = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        val firstRun = createISTaskRun(eval, tmplId)
        store.transactional { firstRun.end() }
        assertTrue(firstRun.hasEnded)

        val secondRun = createISTaskRun(eval, tmplId)
        assertEquals(2, eval.taskRuns.size)
        assertFalse(secondRun.hasEnded)
    }

    @Test
    fun `reloading an evaluation removes tasks that were never started`() {
        val eval = buildSyncEvaluation(taskCount = 2)
        store.transactional { eval.start() }
        val tmplId0 = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        /* First task ran and ended; second task was left preparing (e.g., server stopped while waiting for viewers). */
        val firstRun = createISTaskRun(eval, tmplId0, prepare = true)
        store.transactional { firstRun.start() }
        store.transactional { firstRun.end() }
        eval.goTo(1)
        val tmplId1 = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }
        createISTaskRun(eval, tmplId1, prepare = true)
        assertEquals(2, store.transactional(true) { eval.dbEvaluation.tasks.size() })

        /* Simulates a restart of DRES. */
        val reloaded = store.transactional { InteractiveSynchronousEvaluation(store, eval.dbEvaluation) }

        assertEquals(1, reloaded.taskRuns.size)
        assertEquals(firstRun.taskId, reloaded.taskRuns.first().taskId)
        assertEquals(1, store.transactional(true) { reloaded.dbEvaluation.tasks.size() })

        /* A new task can be started after the restart. */
        reloaded.goTo(1)
        assertDoesNotThrow { createISTaskRun(reloaded, tmplId1, prepare = true) }
        assertEquals(2, reloaded.taskRuns.size)
    }

    /** Stores a submission of the segment [start, start + 10 s] of the video for the task; it waits for a verdict. */
    private fun storeSubmission(task: DbTask, team: DbTeam, user: DbUser, video: DbMediaItem, start: Long, timestamp: Long): DbAnswerSet = store.transactional {
        val submission = DbSubmission.new {
            this.timestamp = timestamp
            this.team = team
            this.user = user
        }
        val answerSet = DbAnswerSet.new {
            this.submission = submission
            this.status = DbVerdictStatus.filter { it.description eq "INDETERMINATE" }.first()
            this.task = task
        }
        DbAnswer.new {
            this.answerSet = answerSet
            this.type = DbAnswerType.filter { it.description eq "TEMPORAL" }.first()
            this.item = video
            this.start = start
            this.end = start + 10_000L
        }
        answerSet
    }

    @Test
    fun `reloading an evaluation brings back what the judges have decided for a task`() {
        try {
            DRES.AUDIT_LOG_ROOT
        } catch (e: UninitializedPropertyAccessException) {
            DRES.AUDIT_LOG_ROOT = Files.createTempDirectory("dres-test-audit-")
        }
        val col = createTestCollection()
        val template = createTemplateShell("sync-known-${UUID.randomUUID()}", teamCount = 2)
        val group = addTaskTypeAndGroup(template, "AVS", "AVS", "AVS", "JUDGEMENT")
        addTask(template, group, col, "Judge-Task")
        val dbEval = createEvaluation(template, "sync-known-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        val eval = store.transactional { InteractiveSynchronousEvaluation(store, dbEval) }
        store.transactional { eval.start() }
        val tmplId = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }
        val team = store.transactional(true) { dbEval.template.teams.asSequence().first() }
        val video = store.transactional(true) { col.items.asSequence().first { it.name == "video1" } }
        val users = (1..5).map { createTestUser("known-$it-${UUID.randomUUID().toString().take(6)}") }
        fun status(answerSet: DbAnswerSet) = store.transactional(true) { answerSet.status.description }

        val task = createISTaskRun(eval, tmplId, prepare = true)
        store.transactional { task.start() }
        val dbTask = store.transactional(true) { DbTask.filter { it.id eq task.taskId }.first() }
        val validator = task.validator as BasicJudgementValidator

        /* Three segments are submitted; a judge rates the first two, the third one waits (it arrived last, but is stored first among those that wait). */
        val a = storeSubmission(dbTask, team, users[0], video, 0L, 10L).also { validator.validate(it) }
        val b = storeSubmission(dbTask, team, users[1], video, 20_000L, 20L).also { validator.validate(it) }
        val late = storeSubmission(dbTask, team, users[2], video, 60_000L, 40L)
        val early = storeSubmission(dbTask, team, users[3], video, 40_000L, 30L)
        validator.validate(early)
        validator.validate(late)
        validator.judge(validator.next()!!.first, ApiVerdictStatus.CORRECT)
        validator.judge(validator.next()!!.first, ApiVerdictStatus.WRONG)
        assertEquals(listOf("CORRECT", "WRONG", "INDETERMINATE", "INDETERMINATE"), listOf(a, b, early, late).map { status(it) })
        JudgementHistory.flush()

        /* Simulates a restart of DRES: the evaluation is loaded again, and with it the task and its validator. */
        val reloaded = store.transactional { InteractiveSynchronousEvaluation(store, eval.dbEvaluation) }
        val again = reloaded.taskRuns.single()
        assertEquals(task.taskId, again.taskId)
        val restored = again.validator as BasicJudgementValidator
        assertNotSame(validator, restored)

        /* What waits for a verdict is found through the task, in the order of submission; the run manager hands it to the validator again. */
        val waiting = store.transactional(true) { again.pendingAnswerSets().map { it.id } }
        assertEquals(store.transactional(true) { listOf(early.id, late.id) }, waiting)
        store.transactional(true) { again.pendingAnswerSets() }.forEach { restored.validate(it) }
        assertEquals(2, restored.pending)

        /* A submission of a segment that was judged before the restart receives its verdict on arrival. */
        val c = storeSubmission(dbTask, team, users[4], video, 0L, 50L).also { restored.validate(it) }
        val d = storeSubmission(dbTask, team, users[4], video, 20_000L, 60L).also { restored.validate(it) }
        assertEquals(listOf("CORRECT", "WRONG"), listOf(c, d).map { status(it) })
        assertEquals(2, restored.pending)
        assertEquals(store.transactional(true) { early.id }, restored.next()!!.second.id)

        /* A task that is started again is a new run: its segments are judged anew. */
        store.transactional { again.end() }
        val repeated = createISTaskRun(reloaded, tmplId, prepare = true)
        val fresh = repeated.validator as BasicJudgementValidator
        val dbRepeated = store.transactional(true) { DbTask.filter { it.id eq repeated.taskId }.first() }
        val e = storeSubmission(dbRepeated, team, users[0], video, 0L, 70L).also { fresh.validate(it) }
        assertEquals("INDETERMINATE", status(e))
        assertEquals(1, fresh.pending)
        assertTrue(store.transactional(true) { repeated.pendingAnswerSets().map { it.id } } == store.transactional(true) { listOf(e.id) })
        JudgementHistory.delete(store.transactional(true) { dbEval.id })
    }

    // ── Scoreboard ─────────────────────────────────────────────────────────────

    @Test
    fun `scoreboards are created for each task group`() {
        val eval = buildSyncEvaluation()
        assertEquals(1, eval.scoreboards.size)
        assertEquals("KIS", eval.scoreboards.first().name)
    }

    @Test
    fun `scoreboard covers all teams`() {
        val eval = buildSyncEvaluation(teamCount = 3)
        val scoreboard = eval.scoreboards.first()
        val scores = scoreboard.scores()
        assertEquals(3, scores.size)
    }

    // ── Perpetual task in sync evaluation ─────────────────────────────────────

    @Test
    fun `sync evaluation with perpetual task has null duration on task run`() {
        val col = createTestCollection()
        val template = createTemplateShell("sync-perpetual-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "P-KIS", "P-KIS", "KIS", "MEDIA_ITEM", durationSeconds = null)
        addTask(template, group, col, "Perpetual-Task", durationSeconds = null)
        val dbEval = createEvaluation(template, "sync-perpetual-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        val eval = store.transactional { InteractiveSynchronousEvaluation(store, dbEval) }

        store.transactional { eval.start() }
        val tmplId = store.transactional(true) { eval.getCurrentTaskTemplate().id!! }

        val taskRun = createISTaskRun(eval, tmplId)

        assertNull(taskRun.duration, "Perpetual task run must have null duration")
    }
}
