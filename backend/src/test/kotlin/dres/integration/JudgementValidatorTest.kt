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
    private fun createFixture(taskOptions: List<ApiTaskOption> = emptyList(), limit: Int? = null): Fixture {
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
        return Fixture(task, team, user, video, BasicJudgementValidator(apiTemplate, store, type))
    }

    /** Creates a submission of [user] for the segment [start, start + 1 s] of the video that waits for a verdict and hands it to the validator. */
    private fun submit(f: Fixture, user: DbUser, start: Long, timestamp: Long = start): DbAnswerSet {
        val answerSet = store.transactional {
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
                this.end = start + 1000L
            }
            answerSet
        }
        f.validator.validate(answerSet)
        return answerSet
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
}
