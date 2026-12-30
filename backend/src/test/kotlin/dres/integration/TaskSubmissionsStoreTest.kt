package dres.integration

import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.TaskSubmissions
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbAnswerType
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.team.DbTeam
import dev.dres.run.validation.MemberLimitRule
import dev.dres.run.validation.RepeatedItemRule
import dev.dres.run.validation.TaskAnswerSets
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Integration tests for [TaskSubmissions] with a real database: what is kept in memory is what is stored, the regular
 * look at everything finds what was stored without being reported, and the checks of a submission ([TaskAnswerSets])
 * find the same answer sets with and without the submissions in memory.
 */
class TaskSubmissionsStoreTest : AbstractDresIntegrationTest() {

    private class Fixture(val task: DbTask, val taskId: String, val team: DbTeam, val teamId: String, val user: DbUser, val userId: String, val video: DbMediaItem, val image: DbMediaItem)

    private fun createFixture(): Fixture {
        val suffix = UUID.randomUUID().toString()
        val col = createTestCollection()
        val template = createTemplateShell("memory-$suffix", teamCount = 2)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, col, "Memory-Task-$suffix")
        val dbEval = createEvaluation(template, "memory-eval-$suffix", "INTERACTIVE_SYNCHRONOUS")
        val tmplId = store.transactional(true) { dbEval.template.tasks.asSequence().first().id }
        val task = createPersistedTask(dbEval, tmplId)
        val team = store.transactional(true) { dbEval.template.teams.asSequence().first() }
        val user = createTestUser(suffix.take(8))
        val video = store.transactional(true) { col.items.asSequence().first { it.name == "video1" } }
        val image = store.transactional(true) { col.items.asSequence().first { it.name == "image1" } }
        return store.transactional(true) { Fixture(task, task.id, team, team.id, user, user.id, video, image) }
    }

    /** Stores a submission; returns its answer set. */
    private fun submit(f: Fixture, user: DbUser, item: DbMediaItem, verdict: String, timestamp: Long, start: Long = 0L, team: DbTeam = f.team): DbAnswerSet = store.transactional {
        val submission = DbSubmission.new {
            this.timestamp = timestamp
            this.team = team
            this.user = user
        }
        val answerSet = DbAnswerSet.new {
            this.submission = submission
            this.status = DbVerdictStatus.filter { it.description eq verdict }.first()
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

    private fun setStatus(answerSet: DbAnswerSet, status: String) = store.transactional {
        answerSet.status = DbVerdictStatus.filter { it.description eq status }.first()
    }

    private fun xdId(answerSet: DbAnswerSet): String = store.transactional(true) { answerSet.xdId }
    private fun idOf(answerSet: DbAnswerSet): String = store.transactional(true) { answerSet.id }

    private fun statuses(submissions: TaskSubmissions) = submissions.list().map { it.answers.single().status }

    @Test
    fun `what is kept is what is stored, in the order of submission`() {
        val f = createFixture()
        val late = submit(f, f.user, f.video, "INDETERMINATE", 3_000L)
        val early = submit(f, f.user, f.image, "CORRECT", 1_000L)
        val submissions = TaskSubmissions(store, f.taskId, 60_000L)

        val list = submissions.list()
        assertEquals(listOf(1_000L, 3_000L), list.map { it.timestamp })
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.INDETERMINATE), list.map { it.answers.single().status })
        assertEquals(listOf(idOf(early), idOf(late)), list.map { it.answers.single().id })
        assertEquals(listOf("image1", "video1"), list.map { it.answers.single().answers.single().item?.name })
        assertEquals(listOf(f.teamId, f.teamId), list.map { it.teamId })
        assertEquals(listOf(xdId(early), xdId(late)), submissions.ofTeam(f.teamId).map { it.xdId })
        assertEquals(listOf(idOf(early), idOf(late)), submissions.ofMember(f.teamId, f.userId).map { it.id })

        /* A new submission and a verdict, both reported: they are read, and nothing else. */
        val third = submit(f, f.user, f.video, "INDETERMINATE", 2_000L, start = 5_000L)
        setStatus(late, "WRONG")
        submissions.changed(listOf(xdId(third), xdId(late)))
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.INDETERMINATE, ApiVerdictStatus.WRONG), statuses(submissions))
        assertEquals(1L, submissions.fullLoads)
        assertEquals(2L, submissions.partialLoads)
    }

    @Test
    fun `the regular look at everything finds what was stored without being reported`() {
        val f = createFixture()
        val first = submit(f, f.user, f.video, "INDETERMINATE", 1_000L)
        val submissions = TaskSubmissions(store, f.taskId, 150L)
        val token = submissions.changes(null, null).token
        assertEquals(listOf(ApiVerdictStatus.INDETERMINATE), statuses(submissions))

        /* Nothing has changed: the look compares and reads nothing. */
        Thread.sleep(200)
        assertEquals("[]", String(submissions.changes(token, null).json))
        assertEquals(1L, submissions.comparisons)
        assertEquals(1L, submissions.fullLoads)
        assertEquals(0L, submissions.partialLoads)

        /* A verdict and a new submission that nobody reports. */
        setStatus(first, "CORRECT")
        submit(f, f.user, f.image, "WRONG", 2_000L)
        assertEquals(listOf(ApiVerdictStatus.INDETERMINATE), statuses(submissions))
        Thread.sleep(200)
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG), statuses(submissions))
        assertEquals(2L, submissions.comparisons)
        assertEquals(1L, submissions.fullLoads)
        assertEquals(2L, submissions.partialLoads)
        val delta = submissions.changes(token, null)
        assertFalse(delta.complete)
        assertTrue(String(delta.json).contains("\"CORRECT\"") && String(delta.json).contains("\"WRONG\""))
    }

    @Test
    fun `an answer set that is removed makes everything be read again`() {
        val f = createFixture()
        submit(f, f.user, f.video, "INDETERMINATE", 1_000L)
        val second = submit(f, f.user, f.image, "INDETERMINATE", 2_000L)
        val submissions = TaskSubmissions(store, f.taskId, 150L)
        val token = submissions.changes(null, null).token
        assertEquals(2, submissions.list().size)

        store.transactional {
            f.task.answerSets.remove(second)
            second.submission.delete() /* With its answer set and answers. */
        }
        Thread.sleep(200)
        val after = submissions.changes(token, null)
        assertTrue(after.complete)
        assertNotEquals(token.substringBefore('-'), after.token.substringBefore('-'))
        assertEquals(1, submissions.list().size)
        assertEquals(2L, submissions.fullLoads)
    }

    @Test
    fun `the checks of a submission find the same answer sets with and without the submissions in memory`() {
        val f = createFixture()
        val other = createTestUser("o-${UUID.randomUUID().toString().take(8)}")
        val otherTeam = store.transactional(true) { f.task.evaluation.template.teams.asSequence().first { it.id != f.teamId } }
        val a = submit(f, f.user, f.video, "CORRECT", 1_000L)
        val b = submit(f, other, f.video, "WRONG", 2_000L)
        val c = submit(f, f.user, f.image, "INDETERMINATE", 3_000L)
        val d = submit(f, f.user, f.video, "INDETERMINATE", 4_000L, team = otherTeam)
        val next = submit(f, f.user, f.video, "INDETERMINATE", 5_000L, start = 9_000L)
        val otherTeamId = store.transactional(true) { otherTeam.id }

        fun snapshot() = store.transactional(true) {
            listOf(
                TaskAnswerSets.ofTeam(f.task, f.teamId).map { it.id }.toList(),
                TaskAnswerSets.ofMember(f.task, f.teamId, f.userId).map { it.id }.toList(),
                TaskAnswerSets.ofMember(f.task, f.teamId, other.id).map { it.id }.toList(),
                TaskAnswerSets.ofTeam(f.task, otherTeamId).map { it.id }.toList(),
                TaskAnswerSets.ofTeam(f.task, "no-such-team").map { it.id }.toList(),
                listOf(MemberLimitRule.counted(f.task, f.teamId, f.userId).toString(), RepeatedItemRule.hasCorrect(next).toString(), RepeatedItemRule.hasCorrect(d).toString())
            )
        }

        val fromDatabase = snapshot()
        assertEquals(listOf(idOf(a), idOf(b), idOf(c), idOf(next)), fromDatabase[0])
        assertEquals(listOf(idOf(a), idOf(c), idOf(next)), fromDatabase[1])
        assertEquals(listOf("1", "true", "false"), fromDatabase[5])

        val submissions = TaskSubmissions(store, f.taskId, 60_000L)
        TaskSubmissions.register(submissions)
        try {
            assertEquals(fromDatabase, snapshot())
            assertEquals(1L, submissions.fullLoads)

            /* The status of an answer set is as the transaction of the caller sees it, including what it has changed itself. */
            store.transactional {
                c.status = DbVerdictStatus.filter { it.description eq "WRONG" }.first()
                assertEquals(2, MemberLimitRule.counted(f.task, f.teamId, f.userId))
                assertEquals(listOf("CORRECT", "WRONG", "INDETERMINATE"), TaskAnswerSets.ofMember(f.task, f.teamId, f.userId).map { it.status.description }.toList())
                /* A rule changes answer sets it has found this way (they are entities of this transaction). */
                assertEquals(listOf(next.id), RepeatedItemRule.ignoreOtherPending(a))
            }
            submissions.changed(listOf(xdId(c), xdId(next)))
            assertEquals(listOf("CORRECT", "WRONG", "UNDECIDABLE"), store.transactional(true) { TaskAnswerSets.ofMember(f.task, f.teamId, f.userId).map { it.status.description }.toList() })
            assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG, ApiVerdictStatus.WRONG, ApiVerdictStatus.INDETERMINATE, ApiVerdictStatus.UNDECIDABLE), statuses(submissions))

            /* An answer set that is stored, but has not been reported yet, is not found (the server reports every one when it is committed). */
            val unreported = submit(f, f.user, f.image, "INDETERMINATE", 6_000L, start = 2_000L)
            assertEquals(3, store.transactional(true) { TaskAnswerSets.ofMember(f.task, f.teamId, f.userId).count() })
            submissions.changed(listOf(xdId(unreported)))
            assertEquals(4, store.transactional(true) { TaskAnswerSets.ofMember(f.task, f.teamId, f.userId).count() })
        } finally {
            TaskSubmissions.unregister(f.taskId)
        }
        /* Without the submissions in memory, the database is asked again. */
        assertEquals(4, store.transactional(true) { TaskAnswerSets.ofMember(f.task, f.teamId, f.userId).count() })
    }
}
