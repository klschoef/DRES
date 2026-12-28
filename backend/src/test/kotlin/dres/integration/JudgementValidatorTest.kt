package dres.integration

import dev.dres.DRES
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.options.ApiHintOption
import dev.dres.api.rest.types.template.tasks.options.ApiScoreOption
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.tasks.options.ApiTargetOption
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbAnswerType
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.team.DbTeam
import dev.dres.run.exceptions.JudgementTimeoutException
import dev.dres.run.validation.MemberLimitRule
import dev.dres.run.validation.judged.BasicJudgementValidator
import dev.dres.run.validation.judged.ItemRange
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.UUID

/**
 * Integration tests for the [BasicJudgementValidator]: judging, revising a verdict with the same token, keeping a
 * judgement request alive and the interplay with the rules for repeated items and for the number of submissions per
 * member.
 */
class JudgementValidatorTest : AbstractDresIntegrationTest() {

    private class Fixture(val task: DbTask, val team: DbTeam, val user: DbUser, val video: DbMediaItem, val validator: BasicJudgementValidator)

    /** Handing out a judgement request is written to the audit log, which needs a folder. */
    @BeforeAll
    fun initAuditLog() {
        try {
            DRES.AUDIT_LOG_ROOT
        } catch (e: UninitializedPropertyAccessException) {
            DRES.AUDIT_LOG_ROOT = Files.createTempDirectory("dres-test-audit-")
        }
    }

    /** Creates a one-task evaluation with one team, one user, a media item and a [BasicJudgementValidator] for the task. */
    private fun createFixture(taskOptions: List<ApiTaskOption> = emptyList(), limit: Int? = null, overlap: () -> Int = { 100 }): Fixture {
        val suffix = UUID.randomUUID().toString()
        val col = createTestCollection()
        val template = createTemplateShell("judge-$suffix", teamCount = 1)
        val group = addTaskTypeAndGroup(template, "AVS", "AVS", "AVS", "JUDGEMENT")
        addTask(template, group, col, "Judge-Task-$suffix")
        val dbEval = createEvaluation(template, "judge-eval-$suffix", "INTERACTIVE_SYNCHRONOUS")
        val tmplId = store.transactional(true) { dbEval.template.tasks.asSequence().first().id }
        val task = createPersistedTask(dbEval, tmplId)
        val team = store.transactional(true) { dbEval.template.teams.asSequence().first() }
        val user = createTestUser(suffix.take(8))
        val video = store.transactional(true) { col.items.asSequence().first { it.name == "video1" } }
        val submissionOptions = mutableListOf(ApiSubmissionOption.TEMPORAL_SUBMISSION)
        val configuration = mutableMapOf<String, String>()
        if (limit != null) {
            submissionOptions.add(ApiSubmissionOption.LIMIT_TOTAL_PER_MEMBER)
            configuration[MemberLimitRule.LIMIT_KEY] = limit.toString()
        }
        val type = ApiTaskType("AVS", 300, ApiTargetOption.JUDGEMENT, listOf(ApiHintOption.TEXT), submissionOptions, taskOptions, ApiScoreOption.AVS, configuration)
        val apiTemplate = store.transactional(true) { task.template.toApi() }
        return Fixture(task, team, user, video, BasicJudgementValidator(apiTemplate, store, type, overlapThreshold = overlap))
    }

    /** Creates a submission of [user] for the segment [start, start + length] of the video that waits for a verdict. Requires a transaction. */
    private fun create(f: Fixture, user: DbUser, start: Long, timestamp: Long, length: Long): DbAnswerSet {
        val submission = DbSubmission.new {
            this.timestamp = timestamp
            this.team = f.team
            this.user = user
        }
        val answerSet = DbAnswerSet.new {
            this.submission = submission
            this.status = DbVerdictStatus.filter { it.description eq "INDETERMINATE" }.first()
            this.task = f.task
        }
        DbAnswer.new {
            this.answerSet = answerSet
            this.type = DbAnswerType.filter { it.description eq "TEMPORAL" }.first()
            this.item = f.video
            this.start = start
            this.end = start + length
        }
        return answerSet
    }

    /** Creates a submission of [user] for the segment [start, start + length] of the video that waits for a verdict and hands it to the validator. */
    private fun submit(f: Fixture, user: DbUser, start: Long, timestamp: Long = start, length: Long = 1000L): DbAnswerSet {
        val answerSet = store.transactional { create(f, user, start, timestamp, length) }
        f.validator.validate(answerSet)
        return answerSet
    }

    /**
     * Hands a submission to the validator the way the server does: within the transaction in which the submission
     * is created. While that transaction is still open, [meanwhile] runs in another thread, e.g., a judge gives a
     * verdict. If [fail] is set, the transaction of the submission then fails.
     */
    private fun submitWhile(f: Fixture, user: DbUser, start: Long, timestamp: Long, length: Long = 1000L, fail: Boolean = false, meanwhile: () -> Unit = {}): DbAnswerSet? {
        var created: DbAnswerSet? = null
        try {
            store.transactional {
                val answerSet = create(f, user, start, timestamp, length)
                f.validator.validate(answerSet)
                var error: Throwable? = null
                val worker = Thread { try { meanwhile() } catch (e: Throwable) { error = e } }
                worker.start()
                worker.join()
                error?.let { throw AssertionError("The concurrent action has failed.", it) }
                if (fail) throw IllegalStateException("The submission fails.")
                created = answerSet
            }
        } catch (e: IllegalStateException) {
            if (!fail) throw e
        }
        return created
    }

    private fun statusOf(answerSet: DbAnswerSet): String = store.transactional(true) { answerSet.status.description }

    private fun setStatus(answerSet: DbAnswerSet, status: String) = store.transactional {
        answerSet.status = DbVerdictStatus.filter { it.description eq status }.first()
    }

    @Test
    fun `a submission is handed out once and receives the verdict`() {
        val f = createFixture()
        val answerSet = submit(f, f.user, 1_000L)
        assertEquals(1, f.validator.pending)
        assertTrue(f.validator.hasOpen)

        val next = f.validator.next()
        assertNotNull(next)
        assertNull(f.validator.next())
        assertFalse(f.validator.hasOpen)
        assertEquals(1, f.validator.pending)

        f.validator.judge(next!!.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(answerSet))
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `an unknown token is refused`() {
        val f = createFixture()
        submit(f, f.user, 1_000L)
        assertThrows(JudgementTimeoutException::class.java) { f.validator.judge("no-such-token", ApiVerdictStatus.CORRECT) }
        assertFalse(f.validator.keepAlive("no-such-token"))
    }

    @Test
    fun `a request stays alive until it is judged`() {
        val f = createFixture()
        submit(f, f.user, 1_000L)
        val next = f.validator.next()!!
        assertTrue(f.validator.keepAlive(next.first))
        assertTrue(f.validator.keepAlive(next.first))
        assertFalse(f.validator.hasOpen) /* Still with the judge, not back in the queue. */

        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        assertFalse(f.validator.keepAlive(next.first))
    }

    @Test
    fun `a verdict can be revised with the same token`() {
        val f = createFixture()
        val other = createTestUser("o-${UUID.randomUUID().toString().take(8)}")
        val first = submit(f, f.user, 1_000L)
        val same = submit(f, other, 1_000L) /* Same segment by another member: judged together with the first one. */
        val next = f.validator.next()!!

        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(first))
        assertEquals("WRONG", statusOf(same))

        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(first))
        assertEquals("CORRECT", statusOf(same))

        f.validator.judge(next.first, ApiVerdictStatus.UNDECIDABLE)
        assertEquals("UNDECIDABLE", statusOf(first))
        assertEquals("UNDECIDABLE", statusOf(same))

        /* The revised verdict is also the one that later submissions of the same segment receive. */
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        val third = createTestUser("t-${UUID.randomUUID().toString().take(8)}")
        val later = submit(f, third, 1_000L)
        assertEquals("CORRECT", statusOf(later))
        assertEquals(0, f.validator.pending)

        /* ... and such a later submission follows a further revision. */
        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(first))
        assertEquals("WRONG", statusOf(same))
        assertEquals("WRONG", statusOf(later))
    }

    @Test
    fun `a revision leaves a verdict alone that an administrator has changed`() {
        val f = createFixture()
        val answerSet = submit(f, f.user, 1_000L)
        val next = f.validator.next()!!
        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        setStatus(answerSet, "CORRECT") /* Override by an administrator. */

        f.validator.judge(next.first, ApiVerdictStatus.UNDECIDABLE)
        assertEquals("CORRECT", statusOf(answerSet))
    }

    @Test
    fun `revising to correct applies the rule for repeated items`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val first = submit(f, f.user, 1_000L)
        val second = submit(f, f.user, 5_000L)
        val next = f.validator.next()!!

        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(first))
        assertEquals("INDETERMINATE", statusOf(second))
        assertTrue(f.validator.hasOpen)

        /* The judge corrects the mistake: now the member has a correct submission for the video. */
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(first))
        assertEquals("UNDECIDABLE", statusOf(second))
        assertFalse(f.validator.hasOpen)
        assertNull(f.validator.next())
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `revising a verdict respects the limit per member`() {
        val f = createFixture(limit = 1)
        val first = submit(f, f.user, 1_000L)
        val second = submit(f, f.user, 5_000L)
        val next = f.validator.next()!!

        /* The first verdict reaches the limit of the member: the second submission is no longer judged. */
        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(first))
        assertEquals("UNDECIDABLE", statusOf(second))
        assertNull(f.validator.next())

        /* 'Unclear' does not count; a submission that was withdrawn stays withdrawn. */
        f.validator.judge(next.first, ApiVerdictStatus.UNDECIDABLE)
        assertEquals("UNDECIDABLE", statusOf(first))
        assertEquals("UNDECIDABLE", statusOf(second))

        /* Back to a verdict that counts: the member is below the limit again, so it is accepted. */
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(first))
        assertEquals(1, store.transactional(true) { MemberLimitRule.counted(f.task, f.team.id, f.user.id) })
    }

    // ---------------------------------------------------------------- submissions that are processed while a verdict is given

    @Test
    fun `a submission that is processed while its segment is judged receives the verdict afterwards`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L)
        val next = f.validator.next()!!
        val b = submitWhile(f, newUser("b"), 1_000L, 2) { f.validator.judge(next.first, ApiVerdictStatus.CORRECT) }!!
        assertEquals("CORRECT", statusOf(a))
        assertEquals("INDETERMINATE", statusOf(b))     /* It was not in the database yet when the verdict was given... */
        assertEquals(1, f.validator.pending)           /* ...and has stayed in the queue because of that. */

        assertNull(f.validator.next())                 /* No judge needs to look at it: the verdict is known. */
        assertEquals("CORRECT", statusOf(b))
        assertEquals(0, f.validator.pending)

        f.validator.judge(next.first, ApiVerdictStatus.WRONG) /* A changed verdict reaches it, too. */
        assertEquals("WRONG", statusOf(a))
        assertEquals("WRONG", statusOf(b))
    }

    @Test
    fun `a submission that is processed while an overlapping segment is judged receives the verdict afterwards`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val next = f.validator.next()!!
        val b = submitWhile(f, newUser("b"), 1_500L, 2, 10_000L) { f.validator.judge(next.first, ApiVerdictStatus.WRONG) }!!
        assertEquals("WRONG", statusOf(a))
        assertEquals("INDETERMINATE", statusOf(b))
        assertEquals(1, f.validator.pending)

        assertNull(f.validator.next())
        assertEquals("WRONG", statusOf(b))
        assertEquals(0, f.validator.pending)
        assertEquals("WRONG", statusOf(submit10(f, newUser("c"), 1.5, 3))) /* The same segment again: known right away. */
    }

    @Test
    fun `a submission that fails after it has joined the queue does not block the queue`() {
        val f = createFixture()
        assertNull(submitWhile(f, f.user, 1_000L, 1, fail = true))
        val b = submit(f, newUser("b"), 1_000L)        /* The same segment: joins the entry of the failed submission. */
        val c = submit(f, newUser("c"), 5_000L)
        assertEquals(2, f.validator.pending)

        val next = f.validator.next()
        assertNotNull(next)                            /* The entry is offered with the submission that exists. */
        f.validator.judge(next!!.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(b))

        f.validator.missingTimeout = 0L                /* The failed submission is given up after a while. */
        val last = f.validator.next()
        assertNotNull(last)
        f.validator.judge(last!!.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(c))
        assertNull(f.validator.next())
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `an entry of the queue with nothing but a failed submission is skipped`() {
        val f = createFixture()
        assertNull(submitWhile(f, f.user, 1_000L, 1, fail = true))
        val b = submit(f, newUser("b"), 5_000L)
        val next = f.validator.next()
        assertNotNull(next)                            /* The second entry: the first one has nothing to show. */
        f.validator.judge(next!!.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(b))
        assertNull(f.validator.next())
        assertEquals(1, f.validator.pending)           /* Still waiting for the failed submission to turn up... */
        f.validator.missingTimeout = 0L
        assertNull(f.validator.next())
        assertEquals(0, f.validator.pending)           /* ...until it is given up. */
    }

    // ---------------------------------------------------------------- automatic rating by overlap

    private fun newUser(prefix: String): DbUser = createTestUser("$prefix-${UUID.randomUUID().toString().take(8)}")

    /** A segment of ten seconds that starts at the given second. */
    private fun submit10(f: Fixture, user: DbUser, startSeconds: Double, timestamp: Long): DbAnswerSet = submit(f, user, (startSeconds * 1000).toLong(), timestamp, 10_000L)

    @Test
    fun `the overlap of two ranges is their common part as a share of the longer one`() {
        val a = ItemRange("video", 1_000, 11_000)
        assertEquals(1.0, a.overlap(ItemRange("video", 1_000, 11_000)))
        assertEquals(0.9, a.overlap(ItemRange("video", 2_000, 12_000)), 1e-9)
        assertEquals(0.9, ItemRange("video", 2_000, 12_000).overlap(a), 1e-9)
        assertEquals(0.5, a.overlap(ItemRange("video", 3_000, 8_000)), 1e-9) /* Contained, but only half as long. */
        assertEquals(0.5, a.overlap(ItemRange("video", 1_000, 21_000)), 1e-9) /* Contains it, but twice as long. */
        assertEquals(0.0, a.overlap(ItemRange("video", 11_000, 21_000)))
        assertEquals(0.0, a.overlap(ItemRange("other", 1_000, 11_000)))
        assertEquals(0.0, ItemRange("video", 5_000, 5_000).overlap(ItemRange("video", 5_000, 5_001)))
        assertEquals(1.0, ItemRange("video", 5_000, 5_000).overlap(ItemRange("video", 5_000, 5_000)))
    }

    @Test
    fun `without the setting only equal segments share a verdict`() {
        val f = createFixture()
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(a))
        assertEquals("INDETERMINATE", statusOf(b))
        assertEquals(1, f.validator.pending)
    }

    @Test
    fun `a verdict reaches the segments in the queue that overlap enough`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)      /* 90 % with a */
        val c = submit10(f, newUser("c"), 5.0, 3)      /* 60 % with a */
        val next = f.validator.next()!!
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(a))
        assertEquals("CORRECT", statusOf(b))
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals(1, f.validator.pending)
        assertEquals(1, f.validator.events.last().automatic)

        /* A later submission that overlaps enough with the judged segment is rated right away. */
        val d = submit10(f, newUser("d"), 1.5, 4)      /* 95 % with a */
        assertEquals("CORRECT", statusOf(d))

        /* The verdict is taken from judged segments only, not passed on from one that took it over: 80 % with a, 90 % with b. */
        val e = submit10(f, newUser("e"), 3.0, 5)
        assertEquals("INDETERMINATE", statusOf(e))
        assertEquals(2, f.validator.pending)

        /* A changed verdict reaches all of them, and later submissions. */
        f.validator.judge(next.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(a))
        assertEquals("WRONG", statusOf(b))
        assertEquals("WRONG", statusOf(d))
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals("WRONG", statusOf(submit10(f, newUser("g"), 1.2, 6)))
    }

    @Test
    fun `95 percent is stricter than 90 percent`() {
        val f = createFixture(overlap = { 95 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)      /* 90 % */
        val c = submit10(f, newUser("c"), 1.5, 3)      /* 95 % */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(a))
        assertEquals("INDETERMINATE", statusOf(b))
        assertEquals("WRONG", statusOf(c))
    }

    @Test
    fun `a segment that overlaps with segments of different verdicts waits for a judge`() {
        var overlap = 100
        val f = createFixture(overlap = { overlap })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG)
        assertEquals("CORRECT", statusOf(a))
        assertEquals("WRONG", statusOf(b))

        overlap = 90
        val c = submit10(f, newUser("c"), 1.5, 3)      /* 95 % with both */
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals(1, f.validator.pending)
    }

    @Test
    fun `a verdict does not reach a segment in the queue that another judged segment contradicts`() {
        var overlap = 100
        val f = createFixture(overlap = { overlap })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)
        val c = submit10(f, newUser("c"), 1.5, 3)      /* 95 % with both */
        val d = submit10(f, newUser("d"), 2.5, 4)      /* 95 % with b, 85 % with a */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG)
        val second = f.validator.next()!!

        overlap = 90
        f.validator.judge(second.first, ApiVerdictStatus.CORRECT)
        assertEquals("WRONG", statusOf(a))
        assertEquals("CORRECT", statusOf(b))
        assertEquals("INDETERMINATE", statusOf(c))      /* a says wrong, b says correct: a judge has to decide. */
        assertEquals("CORRECT", statusOf(d))
        assertEquals(1, f.validator.pending)
        assertEquals(1, f.validator.events.last().automatic)

        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(c))
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a submission of a segment that is with a judge joins that judgement`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 5.0, 2)
        val first = f.validator.next()!!
        val second = f.validator.next()!!
        f.validator.judge(first.first, ApiVerdictStatus.CORRECT)
        val c = submit10(f, newUser("c"), 5.0, 3)      /* The same segment as b, which a judge is looking at. */
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals(1, f.validator.pending)
        assertEquals(1, f.validator.queued().size)
        f.validator.judge(second.first, ApiVerdictStatus.WRONG)
        assertEquals("CORRECT", statusOf(a))
        assertEquals("WRONG", statusOf(b))
        assertEquals("WRONG", statusOf(c))
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a segment another judge is looking at is left to that judge`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)
        val first = f.validator.next("judge-1")!!
        val second = f.validator.next("judge-2")!!
        f.validator.judge(first.first, ApiVerdictStatus.CORRECT, "judge-1")
        assertEquals("CORRECT", statusOf(a))
        assertEquals("INDETERMINATE", statusOf(b))
        f.validator.judge(second.first, ApiVerdictStatus.WRONG, "judge-2")
        assertEquals("WRONG", statusOf(b))
    }

    @Test
    fun `switching the setting on rates what is in the queue`() {
        var overlap = 100
        val f = createFixture(overlap = { overlap })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)
        val c = submit10(f, newUser("c"), 5.0, 3)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT)
        assertEquals("INDETERMINATE", statusOf(b))
        assertEquals(0, f.validator.rateOverlapping())

        overlap = 90
        assertEquals(1, f.validator.rateOverlapping())
        assertEquals("CORRECT", statusOf(a))
        assertEquals("CORRECT", statusOf(b))
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals(1, f.validator.pending)
    }

    @Test
    fun `automatic rating observes the limit per member`() {
        val f = createFixture(limit = 1, overlap = { 90 })
        val other = newUser("o")
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, f.user, 2.0, 2)            /* Same member, overlaps: the limit is reached by a. */
        val c = submit10(f, other, 2.0, 3)             /* Same segment as b by another member. */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(a))
        assertEquals("UNDECIDABLE", statusOf(b))
        assertEquals("WRONG", statusOf(c))
        assertEquals(0, f.validator.pending)
    }

    // ---------------------------------------------------------------- queue overview and activity

    @Test
    fun `the queue shows who is looking at what`() {
        val f = createFixture()
        val judge = newUser("judge")
        val judgeId = store.transactional(true) { judge.id }
        val other = newUser("o")
        val a = submit(f, f.user, 1_000L)
        submit(f, other, 1_000L)                       /* Same segment: one entry with two submissions. */
        val b = submit(f, other, 5_000L)
        val ids = store.transactional(true) { listOf(a.id, b.id) }

        var queued = f.validator.queued()
        assertEquals(2, queued.size)
        assertTrue(queued.all { it.judge == null && it.since == null })
        assertEquals(2, queued[0].answerSets.size)
        assertEquals(ids[0], queued[0].answerSets.first())

        val next = f.validator.next(judgeId)!!
        queued = f.validator.queued()
        assertEquals(2, queued.size)
        assertEquals(judgeId, queued[0].judge)         /* The entry with a judge comes first. */
        assertNotNull(queued[0].since)
        assertEquals(2, queued[0].answerSets.size)
        assertNull(queued[1].judge)
        assertEquals(listOf(ids[1]), queued[1].answerSets)

        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, judgeId)
        queued = f.validator.queued()
        assertEquals(1, queued.size)
        assertNull(queued[0].judge)
    }

    @Test
    fun `verdicts are recorded with judge and users`() {
        val f = createFixture()
        val judge = newUser("judge")
        val (judgeId, judgeName) = store.transactional(true) { judge.id to judge.username }
        val other = newUser("o")
        val names = store.transactional(true) { setOf(f.user.username, other.username) }
        submit(f, f.user, 1_000L)
        submit(f, other, 1_000L)
        assertTrue(f.validator.events.isEmpty())

        val next = f.validator.next(judgeId)!!
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, judgeId)
        var event = f.validator.events.single()
        assertEquals(judgeName, event.judge)
        assertEquals(ApiVerdictStatus.CORRECT, event.verdict)
        assertEquals(names, event.users.toSet())
        assertEquals(0, event.automatic)
        assertFalse(event.revised)

        f.validator.judge(next.first, ApiVerdictStatus.WRONG, judgeId)
        assertEquals(2, f.validator.events.size)
        event = f.validator.events.last()
        assertTrue(event.revised)
        assertEquals(ApiVerdictStatus.WRONG, event.verdict)
        assertTrue(event.id > f.validator.events.first().id)
    }
}
