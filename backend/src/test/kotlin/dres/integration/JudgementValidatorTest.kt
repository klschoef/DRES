package dres.integration

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import dev.dres.DRES
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.options.ApiHintOption
import dev.dres.api.rest.types.template.tasks.options.ApiScoreOption
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.tasks.options.ApiTargetOption
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.media.DbMediaType
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbAnswerType
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.team.DbTeam
import dev.dres.run.exceptions.JudgementSupersededException
import dev.dres.run.exceptions.JudgementTimeoutException
import dev.dres.run.audit.JudgementHistory
import dev.dres.run.validation.MemberLimitRule
import dev.dres.run.validation.interfaces.DirectJudgement
import dev.dres.run.validation.interfaces.JudgementOutcome
import dev.dres.run.validation.interfaces.JudgementRecord
import dev.dres.run.validation.interfaces.JudgementRecordType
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
import java.util.Collections
import java.util.UUID

/**
 * Integration tests for the [BasicJudgementValidator]: judging, revising a verdict with the same token, keeping a
 * judgement request alive and the interplay with the rules for repeated items and for the number of submissions per
 * member.
 */
class JudgementValidatorTest : AbstractDresIntegrationTest() {

    private class Fixture(
        val task: DbTask, val team: DbTeam, val user: DbUser, val video: DbMediaItem, val validator: BasicJudgementValidator, val records: MutableList<JudgementRecord>, val lock: Any,
        /** What a validator for the task is made of, for the one that is created when the server is restarted (see [restart]). */
        val template: ApiTaskTemplate? = null, val type: ApiTaskType? = null, val overlap: () -> Int = { 100 }
    )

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
        val records = Collections.synchronizedList(mutableListOf<JudgementRecord>())
        /* The lock of the evaluation: the server holds it while it processes a submission, the validator takes it for verdicts. */
        val lock = Any()
        return Fixture(task, team, user, video, BasicJudgementValidator(apiTemplate, store, type, overlapThreshold = overlap, recorder = { records.add(it) }, lock = lock), records, lock, apiTemplate, type, overlap)
    }

    /**
     * The server is restarted: the task gets a new validator, which has seen nothing of what was decided. As the
     * server does when it loads the task, the validator is told what has been decided so far, and the answer sets that
     * still wait for a verdict are handed to it again in the order of their arrival.
     *
     * @param history The history of the judgement the server finds: what was recorded so far, or nothing (null).
     * @param restore False, to leave the validator without what has been decided, as it was before it could be told.
     */
    private fun restart(f: Fixture, history: List<JudgementRecord>? = f.records.toList(), restore: Boolean = true, overlap: () -> Int = f.overlap): Fixture {
        val validator = BasicJudgementValidator(f.template!!, store, f.type!!, overlapThreshold = overlap, recorder = { f.records.add(it) }, lock = f.lock)
        if (restore) {
            store.transactional(true) { validator.restore(f.task.answerSets.asSequence(), history ?: emptyList()) }
        }
        val waiting = store.transactional(true) {
            f.task.answerSets.asSequence().filter { it.status.description == "INDETERMINATE" }.sortedBy { it.submission.timestamp }.toList()
        }
        waiting.forEach { validator.validate(it) }
        return Fixture(f.task, f.team, f.user, f.video, validator, f.records, f.lock, f.template, f.type, overlap)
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

    private fun idOf(answerSet: DbAnswerSet): String = store.transactional(true) { answerSet.id }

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

        /* 'Unclear' does not count: the member is below the limit again, and the submission that was dropped returns. */
        f.validator.judge(next.first, ApiVerdictStatus.UNDECIDABLE)
        assertEquals("UNDECIDABLE", statusOf(first))
        assertEquals("INDETERMINATE", statusOf(second))
        assertEquals(1, f.validator.pending)

        /* Back to a verdict that counts: it is accepted, the limit is reached again, and the other one is dropped again. */
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(first))
        assertEquals("UNDECIDABLE", statusOf(second))
        assertNull(f.validator.next())
        assertEquals(1, store.transactional(true) { MemberLimitRule.counted(f.task, f.team.id, f.user.id) })
    }

    /** Adds a second video to the collection of the fixture's video and returns it. */
    private fun secondVideo(f: Fixture): DbMediaItem = store.transactional {
        val item = DbMediaItem.new {
            name = "video2"
            type = DbMediaType.VIDEO
            location = "video2.mp4"
            fps = 25f
            durationMs = 60_000L
        }
        f.video.collection.items.add(item)
        item
    }

    /** Like [submit], for a segment of the given media item. */
    private fun submitFor(f: Fixture, item: DbMediaItem, start: Long, timestamp: Long): DbAnswerSet {
        val answerSet = store.transactional {
            val submission = DbSubmission.new {
                this.timestamp = timestamp
                this.team = f.team
                this.user = f.user
            }
            val answerSet = DbAnswerSet.new {
                this.submission = submission
                this.status = DbVerdictStatus.filter { it.description eq "INDETERMINATE" }.first()
                this.task = f.task
            }
            DbAnswer.new {
                this.answerSet = answerSet
                this.type = DbAnswerType.filter { it.description eq "TEMPORAL" }.first()
                this.item = item
                this.start = start
                this.end = start + 1000L
            }
            answerSet
        }
        f.validator.validate(answerSet)
        return answerSet
    }

    @Test
    fun `a corrected verdict that a rule overrules is ignored and frees the place of its submission`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER), limit = 2)
        val other = secondVideo(f)
        val x = submitFor(f, f.video, 1_000L, 1L)
        val y = submitFor(f, f.video, 5_000L, 2L)
        val z = submitFor(f, other, 1_000L, 3L)

        /* The judge presses the wrong button for the first segment; the second one of the same video is correct. */
        val first = f.validator.next()!!
        assertEquals(idOf(x), first.second.id)
        f.validator.judge(first.first, ApiVerdictStatus.WRONG, "judge")
        val second = f.validator.next()!!
        assertEquals(idOf(y), second.second.id)
        /* With it, the member has two submissions that count: the limit is reached, the third one is dropped. */
        assertEquals(JudgementOutcome(0, 1, 0), f.validator.judgeWithOutcome(second.first, ApiVerdictStatus.CORRECT, "judge"))
        assertEquals(listOf("WRONG", "CORRECT", "UNDECIDABLE"), listOf(x, y, z).map { statusOf(it) })
        assertEquals(0, f.validator.pending)

        /*
         * The judge corrects the first verdict. The member has a correct submission for the video by now, so the
         * first one is ignored instead. It does not count anymore: the member is below the limit, and the submission
         * that was dropped returns to judgement.
         */
        assertEquals(JudgementOutcome(0, 0, 1), f.validator.judgeWithOutcome(first.first, ApiVerdictStatus.CORRECT, "judge"))
        assertEquals(listOf("UNDECIDABLE", "CORRECT", "INDETERMINATE"), listOf(x, y, z).map { statusOf(it) })
        assertEquals(1, f.validator.pending)
        assertEquals(1, store.transactional(true) { MemberLimitRule.counted(f.task, f.team.id, f.user.id) })

        /* The overview and the history tell that the first submission is ignored now. */
        val shown = f.validator.overview().first { it.submission.answerSetId == idOf(x) }
        assertEquals(ApiVerdictStatus.UNDECIDABLE, shown.verdict)
        assertEquals(JudgementRecordType.IGNORED, shown.how)
        assertEquals(JudgementRecordType.IGNORED, f.records.last { idOf(x) in it.answerSets }.type)

        /*
         * It is in the hands of the rule from now on: when the other submission is not correct anymore, it is looked
         * at again and receives the verdict of its segment. That reaches the limit again.
         */
        assertEquals(JudgementOutcome(0, 1, 1), f.validator.judgeWithOutcome(second.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("CORRECT", "WRONG", "UNDECIDABLE"), listOf(x, y, z).map { statusOf(it) })
        assertEquals(0, f.validator.pending)
        assertNull(f.validator.next())
        assertEquals(2, store.transactional(true) { MemberLimitRule.counted(f.task, f.team.id, f.user.id) })
    }

    @Test
    fun `the verdict of a judge does not replace one an administrator has placed in the meantime`() {
        for (options in listOf(emptyList(), listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))) {
            val f = createFixture(taskOptions = options)
            val answerSet = submit(f, f.user, 1_000L)
            val later = submit(f, newUser("later"), 1_000L, 2L)
            val next = f.validator.next()!!

            /* While the judge looks at the segment, an administrator rates one of its submissions. */
            assertEquals(JudgementOutcome(0, 0, 0), f.validator.overrideVerdict(idOf(answerSet), ApiVerdictStatus.WRONG, null))
            assertEquals("WRONG", statusOf(answerSet))

            /* The verdict of the judge reaches the other submission of the segment, and only that one. */
            f.validator.judge(next.first, ApiVerdictStatus.CORRECT, "judge")
            assertEquals("WRONG", statusOf(answerSet))
            assertEquals("CORRECT", statusOf(later))
            assertEquals(0, f.validator.pending)
            assertNull(f.validator.next())
        }
    }

    // ---------------------------------------------------------------- verdicts and submissions take turns

    /**
     * Processes a submission the way the server does: under the lock of the evaluation, within one transaction.
     * [meanwhile] is started in another thread as soon as that transaction has begun; with the lock, it has to wait
     * until the submission is through.
     */
    private fun submitAsTheServerDoes(f: Fixture, user: DbUser, start: Long, timestamp: Long, meanwhile: () -> Unit): DbAnswerSet {
        var error: Throwable? = null
        val worker = Thread { try { meanwhile() } catch (e: Throwable) { error = e } }
        val created = synchronized(f.lock) {
            store.transactional {
                val answerSet = create(f, user, start, timestamp, 1000L)
                worker.start()
                worker.join(400)                           /* Time enough to run, if nothing held it back. */
                f.validator.validate(answerSet)
                answerSet
            }
        }
        worker.join(10_000)
        assertFalse(worker.isAlive)
        error?.let { throw AssertionError("The concurrent action has failed.", it) }
        return created
    }

    /** The verdicts of the answer sets as the history of the judgement has them in the end. */
    private fun recorded(f: Fixture): Map<String, String> {
        val verdicts = HashMap<String, String>()
        for (record in f.records.toList()) {
            val verdict = when (record.type) {
                JudgementRecordType.VERDICT, JudgementRecordType.AUTOMATIC, JudgementRecordType.REVISED -> record.verdict!!.name
                JudgementRecordType.IGNORED -> "UNDECIDABLE"
                else -> continue
            }
            record.answerSets.forEach { verdicts[it] = verdict }
        }
        return verdicts
    }

    @Test
    fun `a verdict waits for a submission of the same user that is being processed`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        submit(f, newUser("o"), 5_000L, 1)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT)   /* The verdict for the segment at 5 s is known from now on. */
        val p = submit(f, f.user, 1_000L, 2)
        val token = f.validator.next()!!.first             /* A judge is looking at the user's submission at 1 s. */

        /*
         * The user submits the segment at 5 s, which is correct right away. At the same moment, the judge rates the
         * submission at 1 s as correct. Only one of the two can be the user's correct submission for the video. If
         * the verdict went ahead while the submission is processed, neither would see the other: the submission at
         * 1 s would be stored as ignored, although the judge has rated it and the history says "correct".
         */
        val s = submitAsTheServerDoes(f, f.user, 5_000L, 3) { f.validator.judge(token, ApiVerdictStatus.CORRECT) }

        val (pId, sId) = store.transactional(true) { p.id to s.id }
        assertEquals("CORRECT", statusOf(s))
        assertEquals("UNDECIDABLE", statusOf(p))        /* Ignored when the new submission turned out to be correct; the verdict of the judge came after that. */
        assertEquals(mapOf(pId to "UNDECIDABLE", sId to "CORRECT"), recorded(f).filterKeys { it == pId || it == sId })
        assertEquals(listOf("UNDECIDABLE", "CORRECT"), f.validator.overview().filter { it.submission.answerSetId == pId || it.submission.answerSetId == sId }.map { it.verdict!!.name })
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a verdict of an administrator waits for a submission that is being processed, too`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        submit(f, newUser("o"), 5_000L, 1)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT)
        val p = submit(f, f.user, 1_000L, 2)
        val pId = store.transactional(true) { p.id }
        var result: DirectJudgement? = null
        val s = submitAsTheServerDoes(f, f.user, 5_000L, 3) { result = f.validator.judgeDirectly(listOf(pId), ApiVerdictStatus.CORRECT, null) }
        assertEquals(DirectJudgement(0, 0, emptyList(), emptyList()), result)   /* Nothing left to rate: the submission was ignored in the meantime. */
        assertEquals("CORRECT", statusOf(s))
        assertEquals("UNDECIDABLE", statusOf(p))
        assertEquals("UNDECIDABLE", recorded(f)[pId])
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `asking for the next submission waits for a submission that is being processed`() {
        val f = createFixture()
        var next: Pair<String, ApiAnswerSet>? = null
        val a = submitAsTheServerDoes(f, f.user, 1_000L, 1) { next = f.validator.next() }
        /* Without waiting, the judge would have been offered nothing (the queue was empty), or a submission that is not stored yet. */
        assertEquals(store.transactional(true) { a.id }, next?.second?.id)
    }

    // ---------------------------------------------------------------- audit log

    @Test
    fun `the audit log writes no more about a validator than before`() {
        val f = createFixture()
        submit(f, f.user, 1_000L)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT)
        assertEquals(1, f.validator.events.size)
        /* The audit log writes the validator with every judgement, the way Jackson sees it: the list of the recent verdicts must not be part of that. */
        val mapper = jacksonObjectMapper()
        val written = mapper.readTree(mapper.writeValueAsString(f.validator)).fieldNames().asSequence().toSet()
        assertEquals(setOf("taskTemplate", "id", "deferring", "priority", "pending", "open", "hasOpen"), written)
    }

    // ---------------------------------------------------------------- verdicts of an administrator

    @Test
    fun `an administrator rates submissions that wait for a verdict`() {
        val f = createFixture()
        val admin = newUser("admin")
        val (adminId, adminName) = store.transactional(true) { admin.id to admin.username }
        val a = submit(f, f.user, 1_000L, 1)
        val a2 = submit(f, newUser("o"), 1_000L, 2)     /* The same segment as a. */
        val b = submit(f, newUser("b"), 5_000L, 3)
        val c = submit(f, newUser("c"), 9_000L, 4)
        val ids = store.transactional(true) { listOf(a.id, a2.id, b.id, c.id) }
        f.records.clear()

        val result = f.validator.judgeDirectly(listOf(ids[0], ids[2], "no-such-answer-set"), ApiVerdictStatus.WRONG, adminId)
        assertEquals(2, result.decided)
        assertEquals(0, result.ignored)
        assertEquals(2, result.tokens.size)             /* One judgement per segment. */
        assertEquals("WRONG", statusOf(a))
        assertEquals("WRONG", statusOf(a2))             /* The verdict is one for the segment. */
        assertEquals("WRONG", statusOf(b))
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals(1, f.validator.pending)
        assertEquals(listOf(JudgementRecordType.VERDICT, JudgementRecordType.VERDICT), f.records.map { it.type })
        assertEquals(listOf(adminName, adminName), f.records.map { it.judge })
        assertEquals(setOf(ids[0], ids[1]), f.records[0].answerSets.toSet())
        assertEquals(listOf(adminName, adminName, adminName, null), f.validator.overview().map { it.by })
        assertEquals(adminName, f.validator.events.last().judge)
        assertEquals("WRONG", statusOf(submit(f, newUser("d"), 1_000L, 5))) /* Later submissions of the segment take the verdict over. */

        assertEquals(0, f.validator.judgeDirectly(listOf(ids[0]), ApiVerdictStatus.CORRECT, adminId).decided) /* Not waiting anymore: left alone. */
        assertEquals("WRONG", statusOf(a))
        val next = f.validator.next()!!                 /* The rest is judged as usual. */
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(c))
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a submission an administrator rates is taken from the judge who is looking at it`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L, 1)
        val b = submit(f, newUser("b"), 5_000L, 2)
        val first = f.validator.next()!!
        val second = f.validator.next()!!
        assertTrue(f.validator.keepAlive(first.first, false))
        assertFalse(f.validator.superseded(first.first))
        f.records.clear()

        assertEquals(1, f.validator.judgeDirectly(listOf(store.transactional(true) { a.id }), ApiVerdictStatus.CORRECT, null).decided)
        assertEquals("CORRECT", statusOf(a))
        assertEquals(listOf(JudgementRecordType.VERDICT), f.records.map { it.type })
        assertFalse(f.validator.keepAlive(first.first, false))
        assertFalse(f.validator.keepAlive(first.first))
        assertTrue(f.validator.superseded(first.first))
        assertThrows(JudgementSupersededException::class.java) { f.validator.judge(first.first, ApiVerdictStatus.WRONG) }
        assertEquals("CORRECT", statusOf(a))            /* The verdict of the judge comes too late. */

        assertTrue(f.validator.keepAlive(second.first, false)) /* The other judge is not affected. */
        assertFalse(f.validator.superseded(second.first))
        f.validator.judge(second.first, ApiVerdictStatus.WRONG)
        assertEquals("WRONG", statusOf(b))
        assertEquals(0, f.validator.pending)
        assertThrows(JudgementTimeoutException::class.java) { f.validator.judge("unknown-token", ApiVerdictStatus.WRONG) }
    }

    @Test
    fun `asking whether a submission is still reserved does not extend the reservation`() {
        val f = createFixture()
        submit(f, f.user, 1_000L, 1)
        val next = f.validator.next()!!
        val timeouts = BasicJudgementValidator::class.java.getDeclaredField("timeouts").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val due = { (timeouts.get(f.validator) as List<Pair<Long, String>>).single { it.second == next.first }.first }
        val before = due()
        Thread.sleep(30)
        assertTrue(f.validator.keepAlive(next.first, false))
        assertEquals(before, due())
        assertTrue(f.validator.keepAlive(next.first, true))
        assertTrue(due() > before)
    }

    @Test
    fun `a verdict of an administrator follows the rules and the overlap setting`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER), overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 1.5, 2)       /* Overlaps with a. */
        val c = submit10(f, f.user, 40.0, 3)            /* Same user and video as a. */
        val d = submit10(f, newUser("d"), 80.0, 4)
        val ids = store.transactional(true) { listOf(a.id, b.id, c.id, d.id) }
        f.records.clear()

        val result = f.validator.judgeDirectly(listOf(ids[0], ids[1], ids[2]), ApiVerdictStatus.CORRECT, null)
        assertEquals(3, result.decided)                 /* All three selected ones have left judgement... */
        assertEquals(1, result.ignored)                 /* ...c without the verdict... */
        assertEquals(1, result.tokens.size)             /* ...by one judgement: for the segment of a. */
        assertEquals("CORRECT", statusOf(a))
        assertEquals("CORRECT", statusOf(b))            /* Taken over by overlap. */
        assertEquals("UNDECIDABLE", statusOf(c))        /* Ignored: the user has a correct submission for the video. */
        assertEquals("INDETERMINATE", statusOf(d))
        assertEquals(listOf(JudgementRecordType.VERDICT, JudgementRecordType.AUTOMATIC, JudgementRecordType.IGNORED), f.records.map { it.type })
        assertEquals(1, f.validator.pending)
    }

    @Test
    fun `an administrator's verdicts are given in the order in which the submissions have arrived`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        /* Eight segments of the same video by the same user: only the first correct one counts, the others are ignored. */
        val all = (1..8).map { submit(f, f.user, 20_000L * it, it.toLong()) }
        val ids = store.transactional(true) { all.map { it.id } }
        f.validator.next()                              /* One of them is with a judge; that does not change the order. */
        val result = f.validator.judgeDirectly(ids.shuffled(), ApiVerdictStatus.CORRECT, null)
        assertEquals(8, result.decided)
        assertEquals(7, result.ignored)
        assertEquals(1, result.tokens.size)
        assertEquals(listOf("CORRECT") + List(7) { "UNDECIDABLE" }, all.map { statusOf(it) })
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `an administrator's verdicts stop at the limit of submissions per member`() {
        val f = createFixture(limit = 3)
        val other = newUser("o")
        val mine = (1..6).map { submit(f, f.user, 20_000L * it, it.toLong()) }
        val theirs = (1..2).map { submit(f, other, 20_000L * it + 5_000L, 10L + it) }
        val ids = store.transactional(true) { (mine + theirs).map { it.id } }
        val result = f.validator.judgeDirectly(ids.reversed(), ApiVerdictStatus.WRONG, null)
        assertEquals(8, result.decided)
        assertEquals(3, result.ignored)
        assertEquals(5, result.tokens.size)             /* Three for the user who has reached the limit with them, two for the other one. */
        assertEquals(List(3) { "WRONG" } + List(3) { "UNDECIDABLE" }, mine.map { statusOf(it) })
        assertEquals(listOf("WRONG", "WRONG"), theirs.map { statusOf(it) })
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a segment that has its verdict keeps it when an administrator rates what is left of it`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L)
        val next = f.validator.next()!!
        /* b is processed while the judge gives the verdict: it stays in the queue, although the verdict for its segment is known. */
        val b = submitWhile(f, newUser("b"), 1_000L, 2) { f.validator.judge(next.first, ApiVerdictStatus.CORRECT) }!!
        val c = submit(f, newUser("c"), 9_000L, 3)
        assertEquals("INDETERMINATE", statusOf(b))
        assertEquals(2, f.validator.pending)

        val result = f.validator.judgeDirectly(store.transactional(true) { listOf(b.id, c.id) }, ApiVerdictStatus.WRONG, null)
        assertEquals(1, result.decided)                 /* c; b has only been waiting for the verdict of its segment. */
        assertEquals("CORRECT", statusOf(a))
        assertEquals("CORRECT", statusOf(b))
        assertEquals("WRONG", statusOf(c))
        assertEquals(0, f.validator.pending)
        assertEquals("CORRECT", statusOf(submit(f, newUser("d"), 1_000L, 4)))
    }

    @Test
    fun `a submission that is processed while an administrator rates its segment receives the verdict afterwards`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L)
        val aId = store.transactional(true) { a.id }
        var result: DirectJudgement? = null
        val b = submitWhile(f, newUser("b"), 1_000L, 2) { result = f.validator.judgeDirectly(listOf(aId), ApiVerdictStatus.WRONG, null) }!!
        assertEquals(1, result!!.decided)
        assertEquals("WRONG", statusOf(a))
        assertEquals("INDETERMINATE", statusOf(b))     /* Not in the database yet when the verdict was given. */
        assertEquals(1, f.validator.pending)
        assertNull(f.validator.next())                 /* No judge needs to look at it. */
        assertEquals("WRONG", statusOf(b))
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `nothing happens when an administrator rates submissions that are not in judgement`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L)
        f.records.clear()
        assertEquals(DirectJudgement(0, 0, emptyList(), emptyList()), f.validator.judgeDirectly(emptyList(), ApiVerdictStatus.WRONG, null))
        assertEquals(DirectJudgement(0, 0, emptyList(), emptyList()), f.validator.judgeDirectly(listOf("unknown", ""), ApiVerdictStatus.WRONG, null))
        assertEquals("INDETERMINATE", statusOf(a))
        assertEquals(1, f.validator.pending)
        assertTrue(f.records.isEmpty())
    }

    @Test
    fun `verdicts of an administrator do not take away what the judges can still change`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L, 1)
        val others = (1..120).map { submit(f, newUser("u$it"), 10_000L * it, 10L + it) }
        val next = f.validator.next()!!
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        val result = f.validator.judgeDirectly(store.transactional(true) { others.map { it.id } }, ApiVerdictStatus.WRONG, null)
        assertEquals(120, result.decided)
        assertEquals(0, f.validator.pending)
        f.validator.judge(next.first, ApiVerdictStatus.WRONG) /* The judge goes back and changes the verdict. */
        assertEquals("WRONG", statusOf(a))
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
        /* a has its verdict; b and c are with the judge. */
        assertEquals(listOf("verdict", "judge", "judge"), f.validator.overview().map { if (it.verdict != null) "verdict" else if (it.judge != null) "judge" else "waiting" })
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

    // ---------------------------------------------------------------- what a verdict does to other submissions

    @Test
    fun `a verdict for a single submission has done nothing to others`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER), overlap = { 90 })
        submit10(f, f.user, 1.0, 1)
        submit(f, newUser("far"), 500_000L, 2)
        assertEquals(JudgementOutcome.NONE, f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, null))
        assertEquals(JudgementOutcome(0, 0), f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.WRONG, null))
    }

    @Test
    fun `a verdict tells how many other submissions of the same segment it has rated`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L, 1)
        val b = submit(f, newUser("b"), 1_000L, 2)
        val c = submit(f, newUser("c"), 1_000L, 3)
        submit(f, newUser("d"), 9_000L, 4)             /* Another segment: it waits for its own verdict. */
        val outcome = f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, null)
        assertEquals(JudgementOutcome(2, 0), outcome)
        assertEquals(listOf("CORRECT", "CORRECT", "CORRECT"), listOf(a, b, c).map { statusOf(it) })
        assertEquals(1, f.validator.pending)
    }

    @Test
    fun `a verdict tells how many submissions in the queue it has rated by overlap`() {
        val f = createFixture(overlap = { 90 })
        submit10(f, f.user, 1.0, 1)
        submit10(f, newUser("b"), 2.0, 2)              /* 90 % */
        submit10(f, newUser("c"), 2.0, 3)              /* The same segment as b. */
        submit10(f, newUser("d"), 5.0, 4)              /* 60 %: waits for a judge. */
        val outcome = f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.WRONG, null)
        assertEquals(JudgementOutcome(2, 0), outcome)
        assertEquals(1, f.validator.pending)
    }

    @Test
    fun `a verdict tells how many submissions a rule ignores because of it`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val first = submit(f, f.user, 1_000L, 1)
        val second = submit(f, f.user, 5_000L, 2)       /* The same video by the same user. */
        val third = submit(f, f.user, 9_000L, 3)
        val other = submit(f, newUser("o"), 5_000L, 4)  /* The same segment as the second one, by another user: stays. */
        val next = f.validator.next()!!

        /* A wrong submission makes the rule ignore nothing. */
        assertEquals(JudgementOutcome(0, 0), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.WRONG, null))
        /* The judge changes the verdict to correct: the user's two other submissions for the video are ignored now. */
        assertEquals(JudgementOutcome(0, 2), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.CORRECT, null))
        assertEquals(listOf("CORRECT", "UNDECIDABLE", "UNDECIDABLE", "INDETERMINATE"), listOf(first, second, third, other).map { statusOf(it) })
        /* The same verdict again changes nothing. */
        assertEquals(JudgementOutcome.NONE, f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.CORRECT, null))
    }

    @Test
    fun `a verdict tells both what it has rated and what a rule ignores, with the limit per member`() {
        val f = createFixture(limit = 1, overlap = { 90 })
        val other = newUser("o")
        submit10(f, f.user, 1.0, 1)
        submit10(f, f.user, 2.0, 2)                    /* Same member, overlaps: the limit is reached by the first one. */
        submit10(f, other, 2.0, 3)                     /* Same segment by another member: takes the verdict over. */
        submit10(f, f.user, 50.0, 4)                   /* Same member, elsewhere: ignored as well. */
        val outcome = f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.WRONG, null)
        assertEquals(JudgementOutcome(1, 2), outcome)
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a changed verdict tells how many other submissions have followed it`() {
        val f = createFixture(overlap = { 90 })
        submit10(f, f.user, 1.0, 1)
        submit10(f, newUser("b"), 1.0, 2)              /* The same segment. */
        submit10(f, newUser("c"), 2.0, 3)              /* 90 % */
        val next = f.validator.next()!!
        assertEquals(JudgementOutcome(2, 0), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.CORRECT, null))
        assertEquals(JudgementOutcome(2, 0), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.WRONG, null))
    }

    @Test
    fun `the plain verdict still works, and the outcome of a verdict is not that of the one before`() {
        val f = createFixture()
        submit(f, f.user, 1_000L, 1)
        submit(f, newUser("b"), 1_000L, 2)
        submit(f, newUser("c"), 9_000L, 3)
        assertEquals(JudgementOutcome(1, 0), f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, null))
        assertEquals(JudgementOutcome.NONE, f.validator.judgeWithOutcome(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, null))
    }

    // ---------------------------------------------------------------- a changed verdict and the rules

    @Test
    fun `when a correct verdict is changed, the submissions the rule has ignored because of it return to the queue`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val first = submit(f, f.user, 1_000L, 1)
        val second = submit(f, f.user, 5_000L, 2)
        val third = submit(f, f.user, 9_000L, 3)
        val next = f.validator.next()!!
        assertEquals(JudgementOutcome(0, 2, 0), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.CORRECT, "judge"))
        assertEquals(0, f.validator.pending)

        /* The judge finds that it was wrong after all. */
        assertEquals(JudgementOutcome(0, 0, 2), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("WRONG", "INDETERMINATE", "INDETERMINATE"), listOf(first, second, third).map { statusOf(it) })
        assertEquals(2, f.validator.pending)

        /* They are judged in the order of submission, and the rule applies again. */
        val again = f.validator.next()!!
        assertEquals(idOf(second), again.second.id)
        assertEquals(JudgementOutcome(0, 1, 0), f.validator.judgeWithOutcome(again.first, ApiVerdictStatus.CORRECT, "judge"))
        assertEquals(listOf("WRONG", "CORRECT", "UNDECIDABLE"), listOf(first, second, third).map { statusOf(it) })
        assertEquals(0, f.validator.pending)
        assertNull(f.validator.next())
    }

    @Test
    fun `submissions that were ignored on arrival because of the verdict return as well`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        submit(f, f.user, 1_000L, 1)
        val next = f.validator.next()!!
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, "judge")
        /* As the server does it for a submission that arrives when the user has a correct one for the video. */
        val late = store.transactional {
            val answerSet = create(f, f.user, 5_000L, 2, 1_000L)
            answerSet.status = DbVerdictStatus.filter { it.description eq "UNDECIDABLE" }.first()
            f.validator.ignored(answerSet)
            answerSet
        }
        assertEquals(JudgementOutcome(0, 0, 1), f.validator.judgeWithOutcome(next.first, ApiVerdictStatus.UNDECIDABLE, "judge"))
        assertEquals("INDETERMINATE", statusOf(late))
        assertEquals(idOf(late), f.validator.next()!!.second.id)
    }

    @Test
    fun `a submission that returns receives the verdict that is known for its segment`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val other = newUser("o")
        val first = submit(f, f.user, 1_000L, 1)
        val second = submit(f, f.user, 5_000L, 2)
        val third = submit(f, f.user, 9_000L, 3)
        submit(f, other, 5_000L, 4)                     /* Another user, the same segment as the second one. */
        val a = f.validator.next()!!
        f.validator.judge(a.first, ApiVerdictStatus.CORRECT, "judge")
        val b = f.validator.next()!!                    /* The segment at 5 s, now only with the submission of the other user. */
        f.validator.judge(b.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(listOf("CORRECT", "UNDECIDABLE", "UNDECIDABLE"), listOf(first, second, third).map { statusOf(it) })

        /* The first one is wrong after all: the second one is correct like the segment, so the third one stays ignored. */
        assertEquals(JudgementOutcome(0, 0, 1), f.validator.judgeWithOutcome(a.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("WRONG", "CORRECT", "UNDECIDABLE"), listOf(first, second, third).map { statusOf(it) })
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `submissions stay ignored when the user still has a correct one for the video`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val first = submit(f, f.user, 1_000L, 1)
        val a = f.validator.next()!!
        f.validator.judge(a.first, ApiVerdictStatus.WRONG, "judge")
        val second = submit(f, f.user, 5_000L, 2)
        val third = submit(f, f.user, 9_000L, 3)
        val b = f.validator.next()!!
        f.validator.judge(b.first, ApiVerdictStatus.CORRECT, "judge")    /* The second one: the third one is ignored. */
        /* The first verdict changes to correct: the rule stands against it, it is ignored itself. */
        f.validator.judge(a.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(listOf("UNDECIDABLE", "CORRECT", "UNDECIDABLE"), listOf(first, second, third).map { statusOf(it) })
        assertEquals(0, f.validator.pending)
    }

    @Test
    fun `a submission a judge has left undecided does not return`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val unclear = submit(f, f.user, 1_000L, 1)
        val a = f.validator.next()!!
        f.validator.judge(a.first, ApiVerdictStatus.UNDECIDABLE, "judge")
        val right = submit(f, f.user, 5_000L, 2)
        val ignored = submit(f, f.user, 9_000L, 3)
        val b = f.validator.next()!!
        f.validator.judge(b.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(JudgementOutcome(0, 0, 1), f.validator.judgeWithOutcome(b.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("UNDECIDABLE", "WRONG", "INDETERMINATE"), listOf(unclear, right, ignored).map { statusOf(it) })
    }

    @Test
    fun `when a verdict does not count anymore, the submissions that were dropped at the limit return`() {
        val f = createFixture(limit = 2)
        val all = (1..4).map { submit(f, f.user, it * 3_000L, it.toLong()) }
        val a = f.validator.next()!!
        f.validator.judge(a.first, ApiVerdictStatus.WRONG, "judge")
        val b = f.validator.next()!!
        assertEquals(JudgementOutcome(0, 2, 0), f.validator.judgeWithOutcome(b.first, ApiVerdictStatus.CORRECT, "judge"))
        assertEquals(listOf("WRONG", "CORRECT", "UNDECIDABLE", "UNDECIDABLE"), all.map { statusOf(it) })

        /* From correct to wrong: it still counts, the limit is still reached. */
        assertEquals(JudgementOutcome(0, 0, 0), f.validator.judgeWithOutcome(b.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("WRONG", "WRONG", "UNDECIDABLE", "UNDECIDABLE"), all.map { statusOf(it) })

        /* Unclear does not count: one place is free again, and both dropped submissions wait for a judge. */
        assertEquals(JudgementOutcome(0, 0, 2), f.validator.judgeWithOutcome(b.first, ApiVerdictStatus.UNDECIDABLE, "judge"))
        assertEquals(listOf("WRONG", "UNDECIDABLE", "INDETERMINATE", "INDETERMINATE"), all.map { statusOf(it) })
        assertEquals(2, f.validator.pending)

        /* The next verdict that counts reaches the limit again and drops the last one. */
        val c = f.validator.next()!!
        assertEquals(idOf(all[2]), c.second.id)
        assertEquals(JudgementOutcome(0, 1, 0), f.validator.judgeWithOutcome(c.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("WRONG", "UNDECIDABLE", "WRONG", "UNDECIDABLE"), all.map { statusOf(it) })
    }

    @Test
    fun `only the submissions of the users whose verdicts have changed return`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val other = newUser("o")
        submit(f, f.user, 1_000L, 1)
        val mine = submit(f, f.user, 5_000L, 2)
        submit(f, other, 20_000L, 3)
        val theirs = submit(f, other, 25_000L, 4)
        val a = f.validator.next()!!
        f.validator.judge(a.first, ApiVerdictStatus.CORRECT, "judge")
        val b = f.validator.next()!!
        f.validator.judge(b.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(listOf("UNDECIDABLE", "UNDECIDABLE"), listOf(mine, theirs).map { statusOf(it) })
        assertEquals(JudgementOutcome(0, 0, 1), f.validator.judgeWithOutcome(a.first, ApiVerdictStatus.WRONG, "judge"))
        assertEquals(listOf("INDETERMINATE", "UNDECIDABLE"), listOf(mine, theirs).map { statusOf(it) })
    }

    @Test
    fun `the history tells that a submission has returned to the queue`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        submit(f, f.user, 1_000L, 1)
        val second = submit(f, f.user, 5_000L, 2)
        val next = f.validator.next()!!
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, "judge")
        f.records.clear()
        f.validator.judge(next.first, ApiVerdictStatus.WRONG, "judge")
        assertEquals(listOf(JudgementRecordType.QUEUED, JudgementRecordType.REVISED), f.records.map { it.type })
        assertEquals(listOf(idOf(second)), f.records[0].answerSets)
        val entry = f.validator.overview().single { it.submission.answerSetId == idOf(second) }
        assertNull(entry.verdict)
    }

    // ---------------------------------------------------------------- the verdicts of a judge

    @Test
    fun `a judge has a list of their own verdicts, most recent first`() {
        val f = createFixture()
        val one = submit(f, f.user, 1_000L, 1)
        val two = submit(f, newUser("b"), 5_000L, 2)
        val three = submit(f, newUser("c"), 9_000L, 3)
        submit(f, newUser("d"), 1_000L, 4)              /* The same segment as the first one. */
        assertEquals(emptyList<Any>(), f.validator.judgedBy("anna"))
        val a = f.validator.next("anna")!!
        f.validator.judge(a.first, ApiVerdictStatus.CORRECT, "anna")
        Thread.sleep(5)
        val b = f.validator.next("bert")!!
        f.validator.judge(b.first, ApiVerdictStatus.WRONG, "bert")
        Thread.sleep(5)
        val c = f.validator.next("anna")!!
        f.validator.judge(c.first, ApiVerdictStatus.UNDECIDABLE, "anna")

        val anna = f.validator.judgedBy("anna")
        assertEquals(listOf(c.first, a.first), anna.map { it.token })
        assertEquals(listOf(idOf(three), idOf(one)), anna.map { it.answerSet.id })
        assertEquals(listOf(ApiVerdictStatus.UNDECIDABLE, ApiVerdictStatus.CORRECT), anna.map { it.verdict })
        assertEquals(listOf(ApiVerdictStatus.UNDECIDABLE, ApiVerdictStatus.CORRECT), anna.map { it.current })
        assertEquals(listOf(0, 1), anna.map { it.others })
        assertEquals(listOf(idOf(two)), f.validator.judgedBy("bert").map { it.answerSet.id })
        assertEquals(emptyList<Any>(), f.validator.judgedBy("carl"))
        assertTrue(f.validator.isJudged(a.first))
        assertFalse(f.validator.isJudged("no-such-token"))
    }

    @Test
    fun `a changed verdict moves to the top of the list of its judge, and stays theirs`() {
        val f = createFixture()
        submit(f, f.user, 1_000L, 1)
        submit(f, newUser("b"), 5_000L, 2)
        val a = f.validator.next("anna")!!
        f.validator.judge(a.first, ApiVerdictStatus.CORRECT, "anna")
        Thread.sleep(5)
        val b = f.validator.next("anna")!!
        f.validator.judge(b.first, ApiVerdictStatus.CORRECT, "anna")
        Thread.sleep(5)
        f.validator.judge(a.first, ApiVerdictStatus.WRONG, "anna")
        val list = f.validator.judgedBy("anna")
        assertEquals(listOf(a.first, b.first), list.map { it.token })
        assertEquals(listOf(ApiVerdictStatus.WRONG, ApiVerdictStatus.CORRECT), list.map { it.verdict })
    }

    @Test
    fun `the list of a judge tells when somebody else has changed the verdict since`() {
        val f = createFixture()
        val one = submit(f, f.user, 1_000L, 1)
        val a = f.validator.next("anna")!!
        f.validator.judge(a.first, ApiVerdictStatus.CORRECT, "anna")
        setStatus(one, "WRONG")                         /* An administrator overrides the verdict. */
        val entry = f.validator.judgedBy("anna").single()
        assertEquals(ApiVerdictStatus.CORRECT, entry.verdict)
        assertEquals(ApiVerdictStatus.WRONG, entry.current)
        /* The judge cannot undo that: a verdict for the token leaves the submission as it is. */
        f.validator.judge(a.first, ApiVerdictStatus.UNDECIDABLE, "anna")
        assertEquals("WRONG", statusOf(one))
    }

    @Test
    fun `a waiting submission is not in the list of the judge who looks at it`() {
        val f = createFixture()
        submit(f, f.user, 1_000L, 1)
        val a = f.validator.next("anna")!!
        assertEquals(emptyList<Any>(), f.validator.judgedBy("anna"))
        assertFalse(f.validator.isJudged(a.first))
    }

    // ---------------------------------------------------------------- queue overview and activity

    @Test
    fun `the overview shows the submissions in judgement with their judge and then with their verdict`() {
        val f = createFixture()
        val judge = newUser("judge")
        val (judgeId, judgeName) = store.transactional(true) { judge.id to judge.username }
        val other = newUser("o")
        val (userName, otherName) = store.transactional(true) { f.user.username to other.username }
        val a = submit(f, f.user, 1_000L)
        val a2 = submit(f, other, 1_000L)              /* The same segment: judged together with a. */
        val b = submit(f, other, 5_000L)
        val ids = store.transactional(true) { listOf(a.id, a2.id, b.id) }

        var overview = f.validator.overview()
        assertEquals(ids, overview.map { it.submission.answerSetId }) /* In the order of arrival. */
        assertEquals(listOf(userName, otherName, otherName), overview.map { it.submission.user })
        assertEquals("video1", overview[0].submission.item)
        assertEquals(1_000L, overview[0].submission.start)
        assertEquals(2_000L, overview[0].submission.end)
        assertTrue(overview.all { it.judge == null && it.judgeSince == null && it.verdict == null })

        val next = f.validator.next(judgeId)!!
        overview = f.validator.overview()
        assertEquals(listOf(judgeName, judgeName, null), overview.map { it.judge }) /* Both submissions of the segment are with the judge. */
        assertNotNull(overview[0].judgeSince)

        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, judgeId)
        overview = f.validator.overview()
        assertEquals(ids, overview.map { it.submission.answerSetId }) /* Still listed, with the verdict, at their place. */
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.CORRECT, null), overview.map { it.verdict })
        assertEquals(listOf(JudgementRecordType.VERDICT, JudgementRecordType.VERDICT, null), overview.map { it.how })
        assertEquals(listOf(judgeName, judgeName, null), overview.map { it.by })
        assertEquals(listOf(null, null, null), overview.map { it.judge })
        assertNotNull(overview[0].resolved)

        val c = submit(f, f.user, 1_000L)              /* The segment again: the verdict is known right away. */
        overview = f.validator.overview()
        assertEquals(4, overview.size)
        assertEquals(JudgementRecordType.AUTOMATIC, overview[3].how)
        assertEquals(ApiVerdictStatus.CORRECT, overview[3].verdict)
        assertEquals("CORRECT", statusOf(c))
    }

    @Test
    fun `everything that happens in judgement is recorded in order`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER), overlap = { 90 })
        val judge = newUser("judge")
        val (judgeId, judgeName) = store.transactional(true) { judge.id to judge.username }
        val other = newUser("o")
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, other, 1.5, 2)             /* Overlaps with a: rated automatically. */
        val c = submit10(f, f.user, 30.0, 3)           /* Same user and video as a: ignored once a is correct. */
        val ids = store.transactional(true) { listOf(a.id, b.id, c.id) }
        assertEquals(listOf(JudgementRecordType.QUEUED, JudgementRecordType.QUEUED, JudgementRecordType.QUEUED), f.records.map { it.type })
        assertEquals(ids, f.records.map { it.answerSets.single() })
        assertEquals(1_000L, f.records[0].submission!!.start)
        assertEquals("video1", f.records[0].submission!!.item)
        f.records.clear()

        val next = f.validator.next(judgeId)!!
        assertEquals(JudgementRecordType.TAKEN, f.records.single().type)
        assertEquals(judgeName, f.records.single().judge)
        assertEquals(listOf(ids[0]), f.records.single().answerSets)
        f.records.clear()

        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, judgeId)
        assertEquals(listOf(JudgementRecordType.VERDICT, JudgementRecordType.AUTOMATIC, JudgementRecordType.IGNORED), f.records.map { it.type })
        assertEquals(listOf(listOf(ids[0]), listOf(ids[1]), listOf(ids[2])), f.records.map { it.answerSets })
        assertEquals(listOf(judgeName, null, null), f.records.map { it.judge })
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.CORRECT, ApiVerdictStatus.UNDECIDABLE), f.records.map { it.verdict })
        assertEquals("UNDECIDABLE", statusOf(c))
        f.records.clear()

        /* The verdict is changed: the submission that was ignored because of it is back in the queue. */
        f.validator.judge(next.first, ApiVerdictStatus.WRONG, judgeId)
        assertEquals(listOf(JudgementRecordType.QUEUED, JudgementRecordType.REVISED), f.records.map { it.type })
        assertEquals(listOf(ids[2]), f.records[0].answerSets)
        assertEquals(setOf(ids[0], ids[1]), f.records[1].answerSets.toSet())
        assertEquals(ApiVerdictStatus.WRONG, f.records[1].verdict)
        assertEquals("INDETERMINATE", statusOf(c))
        assertTrue(f.records.zipWithNext().all { (x, y) -> x.timestamp <= y.timestamp })
    }

    @Test
    fun `a submission that a rule ignores on arrival is shown as ignored`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        /* As the server does it: within the transaction of the submission, without handing the answer set to judgement. */
        val id = store.transactional {
            val answerSet = create(f, f.user, 1_000L, 1, 1_000L)
            answerSet.status = DbVerdictStatus.filter { it.description eq "UNDECIDABLE" }.first()
            f.validator.ignored(answerSet)
            answerSet.id
        }
        assertEquals(listOf(JudgementRecordType.QUEUED, JudgementRecordType.IGNORED), f.records.map { it.type })
        assertEquals(listOf(listOf(id), listOf(id)), f.records.map { it.answerSets })
        assertEquals(ApiVerdictStatus.UNDECIDABLE, f.records[1].verdict)
        val overview = f.validator.overview()
        assertEquals(listOf(id), overview.map { it.submission.answerSetId })
        assertEquals(JudgementRecordType.IGNORED, overview[0].how)
        assertEquals(0, f.validator.pending)
        assertNull(f.validator.next())
    }

    @Test
    fun `a submission that has its verdict is not reported as removed afterwards`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val other = newUser("o")
        val a = submit(f, other, 5_000L, 1)            /* The judge is handed this one... */
        val b = submit(f, other, 9_000L, 2)
        val first = f.validator.next()!!
        val second = f.validator.next()!!
        f.validator.judge(second.first, ApiVerdictStatus.CORRECT) /* ...and it is ignored meanwhile: the user has a correct submission for the video. */
        assertEquals("CORRECT", statusOf(b))
        assertEquals("UNDECIDABLE", statusOf(a))
        f.records.clear()
        try {
            f.validator.judge(first.first, ApiVerdictStatus.WRONG)
        } catch (e: JudgementTimeoutException) {
            /* The submission may have been taken from the judge. */
        }
        assertEquals("UNDECIDABLE", statusOf(a))
        assertTrue(f.records.none { it.type == JudgementRecordType.REMOVED || it.type == JudgementRecordType.IGNORED })
        val ids = store.transactional(true) { listOf(a.id, b.id) }
        assertEquals(ids, f.validator.overview().map { it.submission.answerSetId })
        assertEquals(listOf(JudgementRecordType.IGNORED, JudgementRecordType.VERDICT), f.validator.overview().map { it.how })
    }

    @Test
    fun `a submission that has left judgement in another way is taken off the overview`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val a = submit(f, f.user, 1_000L)
        val b = submit(f, newUser("b"), 1_000L)
        val next = f.validator.next()!!
        setStatus(b, "WRONG")                          /* An administrator sets the verdict while the judge is looking at the segment. */
        f.records.clear()
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT)
        assertEquals("CORRECT", statusOf(a))
        assertEquals("WRONG", statusOf(b))
        assertEquals(listOf(JudgementRecordType.VERDICT, JudgementRecordType.REMOVED), f.records.map { it.type })
        assertEquals(listOf(store.transactional(true) { a.id }), f.validator.overview().map { it.submission.answerSetId })
    }

    @Test
    fun `the history of a task is kept in a file and can be read again`() {
        val f = createFixture()
        val evaluationId = "test-" + UUID.randomUUID()
        val taskId = UUID.randomUUID().toString()
        val judge = newUser("judge")
        val judgeId = store.transactional(true) { judge.id }
        val a = submit(f, f.user, 1_000L)
        val next = f.validator.next(judgeId)!!
        f.validator.judge(next.first, ApiVerdictStatus.WRONG, judgeId)
        f.records.forEach { JudgementHistory.record(evaluationId, taskId, "Task one", it) }

        val events = JudgementHistory.events(evaluationId, taskId)
        assertEquals(listOf("QUEUED", "TAKEN", "VERDICT"), events.map { it.type.name })
        assertEquals("Task one", events[0].task)
        assertEquals(store.transactional(true) { f.user.username }, events[0].user)
        assertEquals("video1", events[0].item)
        assertEquals(1_000L, events[0].start)
        assertEquals(ApiVerdictStatus.WRONG, events[2].verdict)
        assertEquals(listOf(store.transactional(true) { a.id }), events[2].answerSets)
        assertTrue(events.zipWithNext().all { (x, y) -> x.sequence < y.sequence })

        val tasks = JudgementHistory.tasks(evaluationId)
        assertEquals(1, tasks.size)
        assertEquals(taskId, tasks[0].taskId)
        assertEquals("Task one", tasks[0].task)
        assertEquals(3, tasks[0].events)
        assertEquals(1, tasks[0].submissions)

        /* IDs that are no names of files are not accepted, and there is nothing for unknown ones. */
        assertTrue(JudgementHistory.events("../$evaluationId", taskId).isEmpty())
        assertTrue(JudgementHistory.events(evaluationId, "../$taskId").isEmpty())
        assertTrue(JudgementHistory.tasks("no-such-evaluation").isEmpty())

        JudgementHistory.delete(evaluationId)
        assertTrue(JudgementHistory.events(evaluationId, taskId).isEmpty())
        assertTrue(JudgementHistory.tasks(evaluationId).isEmpty())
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

    /* ------------------------------------------------------------------ after a restart of the server */

    @Test
    fun `without being told, a validator knows nothing of what was decided before a restart`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L, 1)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals("CORRECT", statusOf(submit(f, newUser("b"), 1_000L, 2)))
        /* This is what used to happen: the same segment goes to a judge again. */
        val g = restart(f, restore = false)
        val c = submit(g, newUser("c"), 1_000L, 3)
        assertEquals("INDETERMINATE", statusOf(c))
        assertEquals(idOf(c), g.validator.next()!!.second.id)
        assertEquals("CORRECT", statusOf(a))
    }

    @Test
    fun `after a restart a submission of a segment that was judged receives its verdict`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L, 1)
        val b = submit(f, newUser("b"), 5_000L, 2)
        val waits = submit(f, newUser("w"), 9_000L, 3)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG, "judge")
        assertEquals(listOf("CORRECT", "WRONG", "INDETERMINATE"), listOf(a, b, waits).map { statusOf(it) })

        val g = restart(f)
        /* What waits still waits, and it is the only thing that does. */
        assertEquals(1, g.validator.pending)
        /* The same segments again, by other users: nobody is asked. */
        val c = submit(g, newUser("c"), 1_000L, 4)
        val d = submit(g, newUser("d"), 5_000L, 5)
        assertEquals(listOf("CORRECT", "WRONG"), listOf(c, d).map { statusOf(it) })
        assertEquals(1, g.validator.pending)
        /* The history says that they were rated without a judge. */
        val automatic = g.records.filter { it.type == JudgementRecordType.AUTOMATIC }.takeLast(2)
        assertEquals(listOf(listOf(idOf(c)) to ApiVerdictStatus.CORRECT, listOf(idOf(d)) to ApiVerdictStatus.WRONG), automatic.map { it.answerSets to it.verdict })
        /* A segment nobody has judged goes to a judge, after the one that has waited since before the restart. */
        val e = submit(g, newUser("e"), 13_000L, 6)
        assertEquals(idOf(waits), g.validator.next()!!.second.id)
        assertEquals(idOf(e), g.validator.next()!!.second.id)
        assertNull(g.validator.next())

        /* The same without a history of the judgement (e.g., an evaluation from before there was one). */
        val h = restart(g, history = null)
        assertEquals(listOf("CORRECT", "WRONG"), listOf(submit(h, newUser("x"), 1_000L, 7), submit(h, newUser("y"), 5_000L, 8)).map { statusOf(it) })
        assertEquals(2, h.validator.pending)
    }

    @Test
    fun `after a restart the verdict of a judge is passed on by overlap, one that was taken over is not`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)       /* 90 % with a: takes the verdict over */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(listOf("CORRECT", "CORRECT"), listOf(a, b).map { statusOf(it) })

        val g = restart(f)
        assertEquals(0, g.validator.pending)
        /* 95 % with the judged segment: rated on arrival, as before the restart. */
        assertEquals("CORRECT", statusOf(submit10(g, newUser("c"), 1.5, 3)))
        /* The segment that took the verdict over has it, too: the same segment again. */
        assertEquals("CORRECT", statusOf(submit10(g, newUser("d"), 2.0, 4)))
        /* 80 % with the judged segment, 90 % with the one that took the verdict over: a judge decides. */
        val e = submit10(g, newUser("e"), 3.0, 5)
        assertEquals("INDETERMINATE", statusOf(e))
        assertEquals(1, g.validator.pending)
        /* The judge says it is wrong; that verdict is passed on from then on. */
        g.validator.judge(g.validator.next()!!.first, ApiVerdictStatus.WRONG, "judge")
        assertEquals("WRONG", statusOf(submit10(g, newUser("f"), 3.5, 6)))       /* 95 % with e; 75 % with a */
        /* 2.5 s overlaps 95 % with e (wrong) and 85 % with a (correct): only e counts at 90 %. */
        assertEquals("WRONG", statusOf(submit10(g, newUser("h"), 2.5, 7)))

        /* Once more, with both judged segments known from the history. */
        val h = restart(g)
        assertEquals("CORRECT", statusOf(submit10(h, newUser("i"), 0.5, 8)))     /* 95 % with a */
        assertEquals("WRONG", statusOf(submit10(h, newUser("j"), 3.9, 9)))       /* 91 % with e */
        assertEquals("INDETERMINATE", statusOf(submit10(h, newUser("k"), 6.0, 10)))
    }

    @Test
    fun `after a restart the setting of the evaluation decides which segments take a verdict over`() {
        var overlap = 100
        val f = createFixture(overlap = { overlap })
        submit10(f, f.user, 1.0, 1)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        val g = restart(f)
        /* Equal segments only. */
        assertEquals("CORRECT", statusOf(submit10(g, newUser("b"), 1.0, 2)))
        val c = submit10(g, newUser("c"), 1.4, 3)       /* 96 % */
        assertEquals("INDETERMINATE", statusOf(c))
        /* 95 %: the setting can be changed after the restart as it could before, and rates what waits. */
        overlap = 95
        assertEquals(1, g.validator.rateOverlapping())
        assertEquals("CORRECT", statusOf(c))
        assertEquals("CORRECT", statusOf(submit10(g, newUser("d"), 1.5, 4)))     /* 95 % */
        val e = submit10(g, newUser("e"), 1.8, 5)       /* 92 % */
        assertEquals("INDETERMINATE", statusOf(e))
        overlap = 90
        assertEquals(1, g.validator.rateOverlapping())
        assertEquals("CORRECT", statusOf(e))
    }

    @Test
    fun `without a history every segment with a verdict passes it on after a restart`() {
        val f = createFixture(overlap = { 90 })
        submit10(f, f.user, 1.0, 1)
        submit10(f, newUser("b"), 2.0, 2)               /* 90 % with the first: takes the verdict over */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        val g = restart(f, history = null)
        /* 80 % with the judged segment, 90 % with the one that took the verdict over; which is which is not known. */
        assertEquals("CORRECT", statusOf(submit10(g, newUser("c"), 3.0, 3)))
        /* What has taken a verdict over since the restart does not pass it on: 70 % with the first, 80 % with the second. */
        assertEquals("INDETERMINATE", statusOf(submit10(g, newUser("d"), 4.0, 4)))
    }

    @Test
    fun `after a restart a submission a rule has ignored says nothing about its segment`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val first = submit(f, f.user, 1_000L, 1)
        val second = submit(f, f.user, 5_000L, 2)       /* Ignored once the first one is correct. */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(listOf("CORRECT", "UNDECIDABLE"), listOf(first, second).map { statusOf(it) })

        val g = restart(f)
        assertEquals(0, g.validator.pending)
        /* Another user submits the segment of the ignored submission: it is not undecidable, a judge decides. */
        val other = submit(g, newUser("o"), 5_000L, 3)
        assertEquals("INDETERMINATE", statusOf(other))
        assertEquals(idOf(other), g.validator.next()!!.second.id)

        /* Without a history it is not known whether a rule or a judge has left it undecided: a judge decides as well. */
        val h = restart(g, history = null)
        assertEquals(1, h.validator.pending)
        assertEquals("INDETERMINATE", statusOf(submit(h, newUser("p"), 5_000L, 4)))
    }

    @Test
    fun `after a restart a segment a judge has left undecided is undecided for later submissions`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        submit(f, f.user, 1_000L, 1)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.UNDECIDABLE, "judge")
        assertEquals("UNDECIDABLE", statusOf(submit(f, newUser("b"), 1_000L, 2)))      /* Taken over, before the restart. */
        val g = restart(f)
        assertEquals("UNDECIDABLE", statusOf(submit(g, newUser("c"), 1_000L, 3)))
        assertEquals(0, g.validator.pending)

        /* Where no rule can have ignored a submission, the history is not needed for that. */
        val plain = createFixture()
        submit(plain, plain.user, 1_000L, 1)
        plain.validator.judge(plain.validator.next()!!.first, ApiVerdictStatus.UNDECIDABLE, "judge")
        val again = restart(plain, history = null)
        assertEquals("UNDECIDABLE", statusOf(submit(again, newUser("d"), 1_000L, 2)))
    }

    @Test
    fun `after a restart a changed verdict still brings back the submissions a rule has ignored because of it`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val first = submit(f, f.user, 1_000L, 1)
        val second = submit(f, f.user, 5_000L, 2)
        val third = submit(f, f.user, 9_000L, 3)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals(listOf("CORRECT", "UNDECIDABLE", "UNDECIDABLE"), listOf(first, second, third).map { statusOf(it) })

        val g = restart(f)
        /* An administrator finds that the first one is wrong: the two that were ignored because of it return. */
        assertEquals(JudgementOutcome(0, 0, 2), g.validator.overrideVerdict(idOf(first), ApiVerdictStatus.WRONG, null))
        assertEquals(listOf("WRONG", "INDETERMINATE", "INDETERMINATE"), listOf(first, second, third).map { statusOf(it) })
        assertEquals(idOf(second), g.validator.next()!!.second.id)

        /* Without a history, the validator does not know which submissions a rule has ignored: they stay as they are. */
        val plain = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER))
        val one = submit(plain, plain.user, 1_000L, 1)
        val two = submit(plain, plain.user, 5_000L, 2)
        plain.validator.judge(plain.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        val again = restart(plain, history = null)
        assertEquals(JudgementOutcome(0, 0, 0), again.validator.overrideVerdict(idOf(one), ApiVerdictStatus.WRONG, null))
        assertEquals(listOf("WRONG", "UNDECIDABLE"), listOf(one, two).map { statusOf(it) })
    }

    @Test
    fun `after a restart a segment keeps the verdict of its judgement where an administrator has changed single submissions`() {
        val f = createFixture()
        val a = submit(f, f.user, 1_000L, 1)
        val b = submit(f, newUser("b"), 1_000L, 2)
        val c = submit(f, newUser("c"), 1_000L, 3)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG, "judge")
        /* The administrator makes one of them correct; the segment stays wrong, as a later submission shows. */
        f.validator.overrideVerdict(idOf(b), ApiVerdictStatus.CORRECT, null)
        assertEquals(listOf("WRONG", "CORRECT", "WRONG"), listOf(a, b, c).map { statusOf(it) })
        assertEquals("WRONG", statusOf(submit(f, newUser("d"), 1_000L, 4)))

        val g = restart(f)
        assertEquals("WRONG", statusOf(submit(g, newUser("e"), 1_000L, 5)))
        assertEquals(listOf("WRONG", "CORRECT", "WRONG"), listOf(a, b, c).map { statusOf(it) })

        /* Without a history, it is not known which verdict is the one of the segment: a judge decides, and only about the new submission. */
        val h = restart(g, history = null)
        val late = submit(h, newUser("x"), 1_000L, 6)
        assertEquals("INDETERMINATE", statusOf(late))
        h.validator.judge(h.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        assertEquals("CORRECT", statusOf(late))
        assertEquals(listOf("WRONG", "CORRECT", "WRONG"), listOf(a, b, c).map { statusOf(it) })
    }

    @Test
    fun `after a restart the verdict an administrator has placed for a waiting submission holds for its segment`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        f.validator.overrideVerdict(idOf(a), ApiVerdictStatus.CORRECT, null)
        assertEquals("CORRECT", statusOf(a))
        assertEquals(0, f.validator.pending)
        val g = restart(f)
        /* The same segment has that verdict; it is not a verdict of the judgement, so it is not passed on by overlap. */
        assertEquals("CORRECT", statusOf(submit10(g, newUser("b"), 1.0, 2)))
        assertEquals("INDETERMINATE", statusOf(submit10(g, newUser("c"), 1.5, 3)))
    }

    @Test
    fun `after a restart a judge who changes a verdict that was revised before the restart is turned away, and nothing is lost`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)
        val next = f.validator.next()!!
        f.validator.judge(next.first, ApiVerdictStatus.CORRECT, "judge")
        f.validator.judge(next.first, ApiVerdictStatus.WRONG, "judge")       /* Revised: both follow. */
        assertEquals(listOf("WRONG", "WRONG"), listOf(a, b).map { statusOf(it) })

        val g = restart(f)
        /* The revised verdict is the one that is known. */
        assertEquals("WRONG", statusOf(submit10(g, newUser("c"), 1.0, 3)))
        assertEquals("WRONG", statusOf(submit10(g, newUser("d"), 1.5, 4)))
        assertEquals("WRONG", statusOf(submit10(g, newUser("e"), 2.0, 5)))
        /* The token of the judgement is from before the restart. */
        assertThrows(JudgementTimeoutException::class.java) { g.validator.judge(next.first, ApiVerdictStatus.CORRECT, "judge") }
        assertEquals(listOf("WRONG", "WRONG"), listOf(a, b).map { statusOf(it) })
    }

    @Test
    fun `after a restart what waits for a verdict receives one that is known, and the rest waits in the order of arrival`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 20.0, 2)
        val c = submit10(f, newUser("c"), 40.0, 3)
        /* Two judges: one looks at a, the other one at b; c waits. */
        val first = f.validator.next("judge1")!!
        val second = f.validator.next("judge2")!!
        assertEquals(idOf(b), second.second.id)
        f.validator.judge(first.first, ApiVerdictStatus.CORRECT, "judge1")
        /* A segment that overlaps with a arrives and is rated; one that overlaps with b waits with it. */
        assertEquals("CORRECT", statusOf(submit10(f, newUser("d"), 1.5, 4)))
        val e = submit10(f, newUser("e"), 20.5, 5)

        /* The server stops while judge2 still looks at b. */
        val g = restart(f)
        assertEquals(listOf("CORRECT", "INDETERMINATE", "INDETERMINATE", "INDETERMINATE"), listOf(a, b, c, e).map { statusOf(it) })
        assertEquals(3, g.validator.pending)
        /* The verdict of judge2 comes too late for the token: it belongs to the time before the restart. */
        assertThrows(JudgementTimeoutException::class.java) { g.validator.judge(second.first, ApiVerdictStatus.WRONG, "judge2") }
        /* They are handed out again in the order of their arrival; the one that overlaps follows its judged segment. */
        val again = g.validator.next("judge2")!!
        assertEquals(idOf(b), again.second.id)
        assertEquals(JudgementOutcome(1, 0, 0), g.validator.judgeWithOutcome(again.first, ApiVerdictStatus.WRONG, "judge2"))
        assertEquals(listOf("WRONG", "INDETERMINATE", "WRONG"), listOf(b, c, e).map { statusOf(it) })
        assertEquals(idOf(c), g.validator.next("judge2")!!.second.id)
        assertNull(g.validator.next("judge1"))
    }

    @Test
    fun `after a restart a submission that waited while its verdict became known receives it when the task is loaded`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 1.5, 2)       /* 95 % with a */
        /* Two judges look at the two at the same time: the verdict for a leaves b to its judge. */
        val first = f.validator.next("judge1")!!
        f.validator.next("judge2")!!
        f.validator.judge(first.first, ApiVerdictStatus.CORRECT, "judge1")
        assertEquals(listOf("CORRECT", "INDETERMINATE"), listOf(a, b).map { statusOf(it) })

        /* The server is restarted before judge2 has decided: b is not with a judge anymore, and the verdict for a holds for it. */
        val g = restart(f)
        assertEquals("CORRECT", statusOf(b))
        assertEquals(0, g.validator.pending)
        assertNull(g.validator.next("judge2"))
    }

    @Test
    fun `a verdict that is known from the task itself is not replaced by what is stored`() {
        val f = createFixture()
        val known = store.transactional(true) { ItemRange(f.video, 1_000L, 2_000L) }
        val records = Collections.synchronizedList(mutableListOf<JudgementRecord>())
        /* As the server does it: a validator with verdicts that are known from the task is created within a transaction. */
        val validator = store.transactional(true) { BasicJudgementValidator(f.template!!, store, f.type!!, knownCorrectRanges = listOf(known), recorder = { records.add(it) }, lock = f.lock) }
        val first = Fixture(f.task, f.team, f.user, f.video, validator, records, f.lock, f.template, f.type)
        val a = submit(first, f.user, 1_000L, 1)
        assertEquals("CORRECT", statusOf(a))
        /* An administrator makes this one wrong; the segment is still known to be correct. */
        validator.overrideVerdict(idOf(a), ApiVerdictStatus.WRONG, null)
        val again = store.transactional(true) { BasicJudgementValidator(f.template!!, store, f.type!!, knownCorrectRanges = listOf(known), recorder = { records.add(it) }, lock = f.lock) }
        assertEquals(0, store.transactional(true) { again.restore(f.task.answerSets.asSequence(), records.toList()) })
        val second = Fixture(f.task, f.team, f.user, f.video, again, records, f.lock, f.template, f.type)
        assertEquals("CORRECT", statusOf(submit(second, newUser("b"), 1_000L, 2)))
    }

    @Test
    fun `telling a validator what was decided counts the segments and changes nothing that is stored`() {
        val f = createFixture(overlap = { 90 })
        val sets = listOf(submit10(f, f.user, 1.0, 1), submit10(f, newUser("b"), 2.0, 2), submit10(f, newUser("c"), 20.0, 3), submit10(f, newUser("d"), 40.0, 4))
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")     /* 1 s, and 2 s with it */
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.WRONG, "judge")       /* 20 s */
        val before = sets.map { statusOf(it) }
        assertEquals(listOf("CORRECT", "CORRECT", "WRONG", "INDETERMINATE"), before)
        val recorded = f.records.size

        val validator = BasicJudgementValidator(f.template!!, store, f.type!!, overlapThreshold = { 90 }, recorder = { f.records.add(it) }, lock = f.lock)
        /* Three segments with a verdict; the one that waits is not among them. */
        assertEquals(3, store.transactional(true) { validator.restore(f.task.answerSets.asSequence(), f.records.toList()) })
        assertEquals(before, sets.map { statusOf(it) })
        assertEquals(recorded, f.records.size)
        assertEquals(0, validator.pending)
        assertTrue(validator.overview().isEmpty())
        /* A task without submissions, or a history without them: nothing to be known. */
        val empty = createFixture()
        assertEquals(0, store.transactional(true) { empty.validator.restore(empty.task.answerSets.asSequence(), f.records.toList()) })
        assertEquals(0, store.transactional(true) { empty.validator.restore(emptySequence()) })
    }

    @Test
    fun `the history of a task can be read back as the records it was made from`() {
        val f = createFixture()
        val evaluationId = "eval-${UUID.randomUUID()}"
        val taskId = "task-${UUID.randomUUID()}"
        val a = submit(f, f.user, 1_000L, 1)
        val b = submit(f, newUser("b"), 1_000L, 2)
        f.validator.judge(f.validator.next()!!.first, ApiVerdictStatus.CORRECT, "judge")
        f.records.toList().forEach { JudgementHistory.record(evaluationId, taskId, "AVS 1", it) }
        val read = JudgementHistory.records(evaluationId, taskId)
        assertEquals(f.records.map { it.type }, read.map { it.type })
        assertEquals(f.records.map { it.answerSets }, read.map { it.answerSets })
        assertEquals(f.records.map { it.verdict }, read.map { it.verdict })
        assertEquals(f.records.map { it.timestamp }, read.map { it.timestamp })
        val verdict = read.single { it.type == JudgementRecordType.VERDICT }
        assertEquals(setOf(idOf(a), idOf(b)), verdict.answerSets.toSet())
        assertEquals(ApiVerdictStatus.CORRECT, verdict.verdict)
        /* A validator that is told what was decided from these records knows the verdict. */
        val g = restart(f, history = read)
        assertEquals("CORRECT", statusOf(submit(g, newUser("c"), 1_000L, 3)))
        assertEquals(emptyList<JudgementRecord>(), JudgementHistory.records(evaluationId, "task-${UUID.randomUUID()}"))
        JudgementHistory.delete(evaluationId)
    }

    @Test
    fun `a task with thousands of submissions is known again within a moment`() {
        val f = createFixture(taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER), overlap = { 95 })
        val users = (1..100).map { newUser("u$it") }
        val correct = store.transactional(true) { DbVerdictStatus.filter { it.description eq "CORRECT" }.first() }
        val wrong = store.transactional(true) { DbVerdictStatus.filter { it.description eq "WRONG" }.first() }
        val undecidable = store.transactional(true) { DbVerdictStatus.filter { it.description eq "UNDECIDABLE" }.first() }
        /* 6000 submissions of 1500 segments: for each segment, a judge has rated the first submission, two have taken the verdict over, one was ignored by a rule. */
        val history = ArrayList<JudgementRecord>()
        var time = 1L
        for (block in 0 until 15) {
            val created = store.transactional {
                (0 until 100).map { i ->
                    val segment = block * 100 + i
                    (0 until 4).map { k ->
                        val answerSet = create(f, users[(i + k) % users.size], segment * 20_000L, time++, 10_000L)
                        answerSet.status = when {
                            k == 3 -> undecidable
                            segment % 2 == 0 -> correct
                            else -> wrong
                        }
                        answerSet
                    }
                }
            }
            store.transactional(true) {
                for ((i, sets) in created.withIndex()) {
                    val verdict = if ((block * 100 + i) % 2 == 0) ApiVerdictStatus.CORRECT else ApiVerdictStatus.WRONG
                    sets.forEach { history.add(JudgementRecord(JudgementRecordType.QUEUED, time++, listOf(it.id))) }
                    history.add(JudgementRecord(JudgementRecordType.VERDICT, time++, listOf(sets[0].id), null, "judge", verdict))
                    history.add(JudgementRecord(JudgementRecordType.AUTOMATIC, time++, listOf(sets[1].id, sets[2].id), null, null, verdict))
                    history.add(JudgementRecord(JudgementRecordType.IGNORED, time++, listOf(sets[3].id), null, null, ApiVerdictStatus.UNDECIDABLE))
                }
            }
        }
        /* The history goes through its file, as it does when the server is started. */
        val evaluationId = "eval-${UUID.randomUUID()}"
        val taskId = "task-${UUID.randomUUID()}"
        history.forEach { JudgementHistory.record(evaluationId, taskId, "AVS 1", it) }
        var started = System.currentTimeMillis()
        val read = JudgementHistory.records(evaluationId, taskId)
        val reading = System.currentTimeMillis() - started
        assertEquals(history.size, read.size)

        val validator = BasicJudgementValidator(f.template!!, store, f.type!!, overlapThreshold = { 95 }, recorder = { f.records.add(it) }, lock = f.lock)
        started = System.currentTimeMillis()
        val known = store.transactional(true) { validator.restore(f.task.answerSets.asSequence(), read) }
        val restoring = System.currentTimeMillis() - started
        println("6000 submissions of 1500 segments: the history of ${read.size} records is read in $reading ms, the verdicts are known again in $restoring ms")
        assertEquals(1500, known)
        assertTrue(reading < 10_000 && restoring < 10_000, "reading $reading ms, restoring $restoring ms")

        /* A submission of one of them, and one that overlaps 96 %: rated on arrival; looking for a judged segment among 1500 takes no time. */
        val g = Fixture(f.task, f.team, f.user, f.video, validator, f.records, f.lock, f.template, f.type, { 95 })
        started = System.currentTimeMillis()
        assertEquals("CORRECT", statusOf(submit(g, newUser("late"), 0L, time++, 10_000L)))
        assertEquals("WRONG", statusOf(submit(g, newUser("late"), 20_400L, time++, 10_000L)))
        assertEquals("INDETERMINATE", statusOf(submit(g, newUser("late"), 45_000L, time++, 10_000L)))
        val arriving = System.currentTimeMillis() - started
        assertTrue(arriving < 5_000, "three submissions took $arriving ms")
        assertEquals(1, validator.pending)
        JudgementHistory.delete(evaluationId)
    }

    /* ------------------------------------------------------------------ an entry that comes back from a judge */

    /** The time the judges have for their verdicts is over: what they are looking at returns to the queue with the next request. */
    @Suppress("UNCHECKED_CAST")
    private fun expire(validator: BasicJudgementValidator) {
        val field = BasicJudgementValidator::class.java.getDeclaredField("timeouts").apply { isAccessible = true }
        val timeouts = field.get(validator) as MutableList<Pair<Long, String>>
        val due = timeouts.map { 0L to it.second }
        timeouts.clear()
        timeouts.addAll(due)
    }

    @Test
    fun `a segment that comes back from a judge without a verdict takes over the one that was given in the meantime`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 1.5, 2)       /* 95 % with a */
        val c = submit10(f, newUser("c"), 30.0, 3)
        val first = f.validator.next("judge1")!!
        val second = f.validator.next("judge2")!!       /* b is with judge2 when a is judged: it is left to that judge. */
        assertEquals(JudgementOutcome(0, 0, 0), f.validator.judgeWithOutcome(first.first, ApiVerdictStatus.CORRECT, "judge1"))
        assertEquals("INDETERMINATE", statusOf(b))

        /* Judge2 does not decide in time: b returns to the queue. */
        expire(f.validator)
        assertFalse(f.validator.keepAlive(second.first, false))
        assertEquals(2, f.validator.pending)
        /* The next judge who asks is not shown b again: its verdict is known from a. The judge gets c. */
        val third = f.validator.next("judge1")!!
        assertEquals(idOf(c), third.second.id)
        assertEquals("CORRECT", statusOf(b))
        assertEquals(1, f.validator.pending)
        val automatic = f.records.last { it.type == JudgementRecordType.AUTOMATIC }
        assertEquals(listOf(idOf(b)) to ApiVerdictStatus.CORRECT, automatic.answerSets to automatic.verdict)
        /* The late verdict of judge2 is turned away. */
        assertThrows(JudgementTimeoutException::class.java) { f.validator.judge(second.first, ApiVerdictStatus.WRONG, "judge2") }
        assertEquals("CORRECT", statusOf(b))
        /* A verdict that is changed afterwards reaches it like the others that took it over. */
        f.validator.judge(first.first, ApiVerdictStatus.WRONG, "judge1")
        assertEquals(listOf("WRONG", "WRONG"), listOf(a, b).map { statusOf(it) })
    }

    @Test
    fun `a segment that comes back from a judge goes to a judge again where only equal segments share a verdict`() {
        val f = createFixture()
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 1.5, 2)
        val first = f.validator.next("judge1")!!
        f.validator.next("judge2")!!
        f.validator.judge(first.first, ApiVerdictStatus.CORRECT, "judge1")
        expire(f.validator)
        assertEquals(idOf(b), f.validator.next("judge1")!!.second.id)
        assertEquals(listOf("CORRECT", "INDETERMINATE"), listOf(a, b).map { statusOf(it) })
    }

    @Test
    fun `a segment that comes back from a judge goes to a judge again where judged segments disagree about it`() {
        val f = createFixture(overlap = { 90 })
        val a = submit10(f, f.user, 1.0, 1)
        val b = submit10(f, newUser("b"), 2.0, 2)       /* 90 % with a */
        val c = submit10(f, newUser("c"), 1.5, 3)       /* 95 % with both */
        val first = f.validator.next("judge1")!!
        val second = f.validator.next("judge2")!!
        val third = f.validator.next("judge3")!!
        assertEquals(idOf(c), third.second.id)
        f.validator.judge(first.first, ApiVerdictStatus.CORRECT, "judge1")
        f.validator.judge(second.first, ApiVerdictStatus.WRONG, "judge2")
        expire(f.validator)
        /* One judged segment says correct, the other one wrong: a judge has to look at it. */
        assertEquals(idOf(c), f.validator.next("judge1")!!.second.id)
        assertEquals(listOf("CORRECT", "WRONG", "INDETERMINATE"), listOf(a, b, c).map { statusOf(it) })
    }
}
