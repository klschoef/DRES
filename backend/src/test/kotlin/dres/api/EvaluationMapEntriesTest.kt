package dres.api

import dev.dres.api.rest.handler.evaluation.admin.EvaluationMapHandler
import dev.dres.api.rest.types.collection.ApiMediaItem
import dev.dres.api.rest.types.collection.ApiMediaType
import dev.dres.api.rest.types.evaluation.submission.ApiAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerType
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.mgmt.map.MediaMap
import dev.dres.mgmt.map.MediaMapLayout
import dev.dres.mgmt.map.StoredMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Paths

/**
 * Tests for [EvaluationMapHandler.entries], which tells a viewer where the submitted media items are on the map.
 */
class EvaluationMapEntriesTest {

    private val map = StoredMap(version = "v1", collectionId = "col", ids = listOf("i1", "i2", "i3", "i4", "i5"), names = listOf("a", "b", "c", "d", "e")).let {
        MediaMap(it, MediaMapLayout(5), Paths.get("/nowhere"))
    }

    private fun item(id: String, name: String) = ApiMediaItem(id, name, ApiMediaType.VIDEO, "col", "$name.mp4", 60_000L, 25f)

    private fun submission(id: String, user: String, timestamp: Long, status: ApiVerdictStatus, vararg answers: ApiAnswer) = ApiSubmission(
        submissionId = id, teamId = "team-$user", memberId = "member-$user", teamName = "Team $user", memberName = user, timestamp = timestamp,
        answers = listOf(ApiAnswerSet("set-$id", status, "task", answers.toList()))
    )

    @Test
    fun `every submitted item is listed with its position, in the order of arrival`() {
        val submissions = listOf(
            submission("s2", "bob", 2000, ApiVerdictStatus.WRONG, ApiAnswer(ApiAnswerType.TEMPORAL, item("i4", "d"), null, 5000, 9000)),
            submission("s1", "amy", 1000, ApiVerdictStatus.CORRECT, ApiAnswer(ApiAnswerType.ITEM, item("i1", "a"), null)),
            submission("s3", "amy", 3000, ApiVerdictStatus.INDETERMINATE, ApiAnswer(ApiAnswerType.TEMPORAL, item("other", "z"), null, 0, 1000))
        )
        val entries = EvaluationMapHandler.entries(submissions, this.map)
        assertEquals(listOf("set-s1", "set-s2", "set-s3"), entries.map { it.id })
        assertEquals(listOf(0, 3, null), entries.map { it.index }, "An item that is not on the map has no position")
        assertEquals(listOf("a", "d", "z"), entries.map { it.itemName })
        assertEquals(listOf("amy", "bob", "amy"), entries.map { it.memberName })
        assertEquals(listOf("team-amy", "team-bob", "team-amy"), entries.map { it.teamId })
        assertEquals(listOf("Team amy", "Team bob", "Team amy"), entries.map { it.teamName })
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG, ApiVerdictStatus.INDETERMINATE), entries.map { it.status })
        assertEquals(listOf(null, 5000L, 0L), entries.map { it.start })
        assertEquals(listOf(null, 9000L, 1000L), entries.map { it.end })
        assertEquals(listOf(1000L, 2000L, 3000L), entries.map { it.timestamp })
    }

    @Test
    fun `texts are left out and several items of one answer set are told apart`() {
        val submissions = listOf(
            submission("s1", "amy", 1000, ApiVerdictStatus.CORRECT, ApiAnswer(ApiAnswerType.TEXT, null, "an answer in words")),
            submission("s2", "amy", 2000, ApiVerdictStatus.WRONG,
                ApiAnswer(ApiAnswerType.ITEM, item("i2", "b"), null), ApiAnswer(ApiAnswerType.TEXT, null, "words"), ApiAnswer(ApiAnswerType.ITEM, item("i5", "e"), null))
        )
        val entries = EvaluationMapHandler.entries(submissions, this.map)
        assertEquals(listOf("set-s2", "set-s2-1"), entries.map { it.id })
        assertEquals(listOf(1, 4), entries.map { it.index })
    }

    @Test
    fun `without a map the submissions are listed without positions`() {
        val entries = EvaluationMapHandler.entries(listOf(submission("s1", "amy", 1000, ApiVerdictStatus.CORRECT, ApiAnswer(ApiAnswerType.ITEM, item("i1", "a"), null))), null)
        assertEquals(1, entries.size)
        assertNull(entries.single().index)
        assertTrue(EvaluationMapHandler.entries(emptyList(), this.map).isEmpty())
    }
}
