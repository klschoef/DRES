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
import dev.dres.run.validation.RepeatedItemRule
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Integration tests for [RepeatedItemRule] (task option IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER): once a member has a
 * correct submission for a media item, further submissions of that member for the same item are ignored.
 */
class RepeatedItemRuleTest : AbstractDresIntegrationTest() {

    private class Fixture(val task: DbTask, val team: DbTeam, val user: DbUser, val video: DbMediaItem, val image: DbMediaItem)

    /** Creates a one-task evaluation with one team, one user and two media items. */
    private fun createFixture(): Fixture {
        val suffix = UUID.randomUUID().toString()
        val col = createTestCollection()
        val template = createTemplateShell("repeated-$suffix", teamCount = 1)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, col, "Repeated-Task-$suffix")
        val dbEval = createEvaluation(template, "repeated-eval-$suffix", "INTERACTIVE_SYNCHRONOUS")
        val tmplId = store.transactional(true) {
            dbEval.template.tasks.asSequence().first().id
        }
        val task = createPersistedTask(dbEval, tmplId)
        val team = store.transactional(true) { dbEval.template.teams.asSequence().first() }
        val user = createTestUser(suffix.take(8))
        val video = store.transactional(true) { col.items.asSequence().first { it.name == "video1" } }
        val image = store.transactional(true) { col.items.asSequence().first { it.name == "image1" } }
        return Fixture(task, team, user, video, image)
    }

    /** Creates a submission of [user] for a segment of [item] with the given [verdict] and [timestamp]. */
    private fun submit(f: Fixture, user: DbUser, item: DbMediaItem, verdict: String, timestamp: Long, start: Long = 0L): DbAnswerSet {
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
                this.item = item
                this.start = start
                this.end = start + 1000L
            }
            answerSet
        }
    }

    private fun statusOf(answerSet: DbAnswerSet): String = store.transactional(true) { answerSet.status.description }

    // ── hasCorrect ─────────────────────────────────────────────────────────────

    @Test
    fun `hasCorrect is false for the first submission of a member for an item`() {
        val f = createFixture()
        val first = submit(f, f.user, f.video, "INDETERMINATE", 1_000L)
        store.transactional(true) { assertFalse(RepeatedItemRule.hasCorrect(first)) }
    }

    @Test
    fun `hasCorrect is true once the member has a correct submission for the same item`() {
        val f = createFixture()
        submit(f, f.user, f.video, "CORRECT", 1_000L)
        val next = submit(f, f.user, f.video, "INDETERMINATE", 2_000L, start = 10_000L)
        store.transactional(true) { assertTrue(RepeatedItemRule.hasCorrect(next)) }
    }

    @Test
    fun `hasCorrect ignores wrong and unjudged submissions for the same item`() {
        val f = createFixture()
        submit(f, f.user, f.video, "WRONG", 1_000L)
        submit(f, f.user, f.video, "INDETERMINATE", 1_500L, start = 5_000L)
        val next = submit(f, f.user, f.video, "INDETERMINATE", 2_000L, start = 10_000L)
        store.transactional(true) { assertFalse(RepeatedItemRule.hasCorrect(next)) }
    }

    @Test
    fun `hasCorrect ignores correct submissions for another item`() {
        val f = createFixture()
        submit(f, f.user, f.image, "CORRECT", 1_000L)
        val next = submit(f, f.user, f.video, "INDETERMINATE", 2_000L)
        store.transactional(true) { assertFalse(RepeatedItemRule.hasCorrect(next)) }
    }

    @Test
    fun `hasCorrect ignores correct submissions of another member`() {
        val f = createFixture()
        val other = createTestUser("o-${UUID.randomUUID().toString().take(8)}")
        submit(f, other, f.video, "CORRECT", 1_000L)
        val next = submit(f, f.user, f.video, "INDETERMINATE", 2_000L, start = 10_000L)
        store.transactional(true) { assertFalse(RepeatedItemRule.hasCorrect(next)) }
    }

    // ── ignoreOtherPending ─────────────────────────────────────────────────────

    @Test
    fun `ignoreOtherPending marks the unjudged submissions of the member for the item as undecidable`() {
        val f = createFixture()
        val earlier = submit(f, f.user, f.video, "INDETERMINATE", 1_000L, start = 20_000L)
        val correct = submit(f, f.user, f.video, "CORRECT", 2_000L)
        val later = submit(f, f.user, f.video, "INDETERMINATE", 3_000L, start = 10_000L)
        val expected = store.transactional(true) { setOf(earlier.id, later.id) }

        val ignored = store.transactional { RepeatedItemRule.ignoreOtherPending(correct) }

        assertEquals(expected, ignored.toSet())
        assertEquals("UNDECIDABLE", statusOf(earlier))
        assertEquals("UNDECIDABLE", statusOf(later))
        assertEquals("CORRECT", statusOf(correct))
    }

    @Test
    fun `ignoreOtherPending leaves judged and unrelated submissions untouched`() {
        val f = createFixture()
        val other = createTestUser("o-${UUID.randomUUID().toString().take(8)}")
        val correct = submit(f, f.user, f.video, "CORRECT", 2_000L)
        val laterWrong = submit(f, f.user, f.video, "WRONG", 3_000L, start = 10_000L)
        val laterOtherItem = submit(f, f.user, f.image, "INDETERMINATE", 3_000L)
        val laterOtherMember = submit(f, other, f.video, "INDETERMINATE", 3_000L, start = 10_000L)

        val ignored = store.transactional { RepeatedItemRule.ignoreOtherPending(correct) }

        assertTrue(ignored.isEmpty())
        assertEquals("WRONG", statusOf(laterWrong))
        assertEquals("INDETERMINATE", statusOf(laterOtherItem))
        assertEquals("INDETERMINATE", statusOf(laterOtherMember))
    }
}
