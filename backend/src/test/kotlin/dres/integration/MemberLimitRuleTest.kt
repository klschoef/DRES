package dres.integration

import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbAnswerType
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.team.DbTeam
import dev.dres.run.validation.MemberLimitRule
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Integration tests for [MemberLimitRule] (submission option LIMIT_TOTAL_PER_MEMBER): only submissions with a verdict,
 * correct or wrong, count towards the limit of a member, and once a member reaches the limit, the submissions of that
 * member that are still waiting for a verdict are ignored.
 */
class MemberLimitRuleTest : AbstractDresIntegrationTest() {

    private class Fixture(val task: DbTask, val team: DbTeam, val user: DbUser, val video: DbMediaItem)

    /** Creates a one-task evaluation with one team, one user and a media item. */
    private fun createFixture(): Fixture {
        val suffix = UUID.randomUUID().toString()
        val col = createTestCollection()
        val template = createTemplateShell("limit-$suffix", teamCount = 1)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, col, "Limit-Task-$suffix")
        val dbEval = createEvaluation(template, "limit-eval-$suffix", "INTERACTIVE_SYNCHRONOUS")
        val tmplId = store.transactional(true) {
            dbEval.template.tasks.asSequence().first().id
        }
        val task = createPersistedTask(dbEval, tmplId)
        val team = store.transactional(true) { dbEval.template.teams.asSequence().first() }
        val user = createTestUser(suffix.take(8))
        val video = store.transactional(true) { col.items.asSequence().first { it.name == "video1" } }
        return Fixture(task, team, user, video)
    }

    /** Creates a submission of [user] for a segment of the video with the given [verdict] and [timestamp]. */
    private fun submit(f: Fixture, user: DbUser, verdict: String, timestamp: Long): DbAnswerSet {
        val s = store
        return s.transactional {
            val verdictStatus = DbVerdictStatus.filter { it.description eq verdict }.first()
            val answerType = DbAnswerType.filter { it.description eq "TEMPORAL" }.first()
            val submission = DbSubmission.new {
                this.timestamp = timestamp
                this.team = f.team
                this.user = user
            }
            val answerSet = DbAnswerSet.new {
                this.submission = submission
                this.status = verdictStatus
                this.task = f.task
            }
            DbAnswer.new {
                this.answerSet = answerSet
                this.type = answerType
                this.item = f.video
                this.start = timestamp
                this.end = timestamp + 1000L
            }
            answerSet
        }
    }

    private fun statusOf(answerSet: DbAnswerSet): String = store.transactional(true) { answerSet.status.description }

    private fun counted(f: Fixture, user: DbUser): Int = store.transactional(true) {
        MemberLimitRule.counted(f.task, f.team.id, user.id)
    }

    @Test
    fun `only correct and wrong submissions of the member count`() {
        val f = createFixture()
        val other = createTestUser("o-${UUID.randomUUID().toString().take(8)}")
        submit(f, f.user, "CORRECT", 1_000L)
        submit(f, f.user, "WRONG", 2_000L)
        submit(f, f.user, "INDETERMINATE", 3_000L)
        submit(f, f.user, "UNDECIDABLE", 4_000L)
        submit(f, other, "CORRECT", 5_000L)

        assertEquals(2, counted(f, f.user))
        assertEquals(1, counted(f, other))
    }

    @Test
    fun `nothing is dropped while the member is below the limit`() {
        val f = createFixture()
        val judged = submit(f, f.user, "CORRECT", 1_000L)
        val pending = submit(f, f.user, "INDETERMINATE", 2_000L)

        val dropped = store.transactional { MemberLimitRule.dropPendingIfReached(judged, 2) }

        assertTrue(dropped.isEmpty())
        assertEquals("INDETERMINATE", statusOf(pending))
        assertFalse(store.transactional(true) { MemberLimitRule.reached(judged, 2) })
    }

    @Test
    fun `the unjudged submissions of the member are dropped once the limit is reached`() {
        val f = createFixture()
        val other = createTestUser("o-${UUID.randomUUID().toString().take(8)}")
        val first = submit(f, f.user, "CORRECT", 1_000L)
        val pendingEarlier = submit(f, f.user, "INDETERMINATE", 2_000L)
        val second = submit(f, f.user, "WRONG", 3_000L)
        val pendingLater = submit(f, f.user, "INDETERMINATE", 4_000L)
        val pendingOfOther = submit(f, other, "INDETERMINATE", 5_000L)
        val expected = store.transactional(true) { setOf(pendingEarlier.id, pendingLater.id) }

        val dropped = store.transactional { MemberLimitRule.dropPendingIfReached(second, 2) }

        assertEquals(expected, dropped.toSet())
        assertEquals("UNDECIDABLE", statusOf(pendingEarlier))
        assertEquals("UNDECIDABLE", statusOf(pendingLater))
        assertEquals("INDETERMINATE", statusOf(pendingOfOther))
        assertEquals("CORRECT", statusOf(first))
        assertEquals("WRONG", statusOf(second))
        assertEquals(2, counted(f, f.user))
        assertTrue(store.transactional(true) { MemberLimitRule.reached(second, 2) })
    }
}
