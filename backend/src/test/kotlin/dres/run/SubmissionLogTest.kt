package dres.run

import dev.dres.api.rest.types.evaluation.submission.ApiClientAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiClientAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogOutcome
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.run.audit.SubmissionLog
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tests for [SubmissionLog]: the log of all attempts to submit for the administrators.
 */
class SubmissionLogTest {

    private val t0 = 1_800_000_000_000L
    private val home = "192.0.2.10"
    private val elsewhere = "198.51.100.7"

    @BeforeEach
    fun configure() {
        SubmissionLog.reset()
        SubmissionLog.configure(null)
    }

    @AfterEach
    fun reset() {
        SubmissionLog.reset()
    }

    /** An attempt of a user of the evaluation "VBS 2027" for the task "kis-1". */
    private fun attempt(
        user: String? = "aurora1",
        time: Long = t0,
        item: String? = "video_00017",
        text: String? = null,
        address: String = home,
        taskId: String? = "task-1",
        task: String? = "kis-1",
        evaluationId: String? = "evaluation-1"
    ): SubmissionLog.Attempt {
        val attempt = SubmissionLog.Attempt(address, "vitrivr/1.0", evaluationId, time)
        attempt.evaluation = "VBS 2027"
        attempt.taskId = taskId
        attempt.task = task
        attempt.user = user
        attempt.team = user?.trimEnd { it.isDigit() }
        if (item != null || text != null) {
            attempt.answers = listOf(ApiSubmissionLogAnswer(item, null, if (item != null) 10_000L else null, if (item != null) 12_000L else null, text))
        }
        return attempt
    }

    @Test
    @DisplayName("a submission that is taken makes an entry with who, what, where from and the verdict; the latest entry comes first")
    fun accepted() {
        SubmissionLog.accepted(attempt(), "submission-1", ApiVerdictStatus.WRONG)
        SubmissionLog.accepted(attempt("borealis2", t0 + 1000, "video_00042"), "submission-2", ApiVerdictStatus.CORRECT)

        val log = SubmissionLog.log(now = t0 + 5000)
        assertEquals(2, log.total)
        assertEquals(2, log.matching)
        assertEquals(2, log.accepted)
        assertEquals(0, log.rejected)
        assertEquals(t0 + 5000, log.now)
        assertEquals(listOf("borealis2", "aurora1"), log.entries.map { it.user })

        val first = log.entries.last()
        assertEquals(1L, first.id)
        assertEquals(t0, first.timestamp)
        assertEquals(ApiSubmissionLogOutcome.ACCEPTED, first.outcome)
        assertEquals(home, first.address)
        assertEquals("evaluation-1", first.evaluationId)
        assertEquals("VBS 2027", first.evaluation)
        assertEquals("task-1", first.taskId)
        assertEquals("kis-1", first.task)
        assertEquals("aurora1", first.user)
        assertEquals("aurora", first.team)
        assertEquals(listOf(ApiSubmissionLogAnswer("video_00017", null, 10_000L, 12_000L, null)), first.answers)
        assertEquals(ApiVerdictStatus.WRONG, first.verdict)
        assertNull(first.verdictNow)
        assertNull(first.verdictChanged)
        assertNull(first.code)
        assertNull(first.reason)
        assertEquals("submission-1", first.submissionId)
        assertEquals("vitrivr/1.0", first.client)
        assertEquals(1, first.repeats)
        assertFalse(first.hidden)
        assertEquals(2L, log.entries.first().id)
        assertTrue(SubmissionLog.knows("submission-1"))
        assertFalse(SubmissionLog.knows("submission-9"))
    }

    @Test
    @DisplayName("an attempt that is rejected makes an entry with the status and the reason; the ID in the reason of a filter is left out")
    fun rejected() {
        SubmissionLog.rejected(attempt(), 412, "Submission 5e0f1c3a-9a0e-4c1b-8f55-0d6f2e1b7c11 was rejected by filter: Duplicate submission received.")
        SubmissionLog.rejected(attempt(time = t0 + 10), 400, "Submission rejected: Task run 'VBS 2027.3' is currently not running.")
        SubmissionLog.rejected(attempt(time = t0 + 20), 404, null)

        val log = SubmissionLog.log()
        assertEquals(3, log.total)
        assertEquals(0, log.accepted)
        assertEquals(3, log.rejected)
        val (unknown, notRunning, duplicate) = log.entries
        assertEquals(ApiSubmissionLogOutcome.REJECTED, duplicate.outcome)
        assertEquals(412, duplicate.code)
        assertEquals("Duplicate submission received.", duplicate.reason)
        assertNull(duplicate.verdict)
        assertNull(duplicate.submissionId)
        assertEquals("video_00017", duplicate.answers.single().item)
        assertEquals("Submission rejected: Task run 'VBS 2027.3' is currently not running.", notRunning.reason)
        assertEquals(400, notRunning.code)
        assertEquals("No reason was given.", unknown.reason)
    }

    @Test
    @DisplayName("the same attempt that is rejected again and again makes one entry that counts the attempts; anything else makes a new one")
    fun repeatedRejections() {
        val reason = "Submission rejected: Could not find ongoing task in run manager."
        for (i in 0 until 500) {
            SubmissionLog.rejected(attempt(time = t0 + i * 100L), 400, reason)
        }
        var log = SubmissionLog.log()
        assertEquals(1, log.total)
        assertEquals(500, log.rejected)
        assertEquals(500, log.entries.single().repeats)
        assertEquals(t0, log.entries.single().timestamp)
        assertEquals(t0 + 499 * 100L, log.entries.single().last)

        /* Another user, another address, another content, another reason, another task: entries of their own. */
        val later = t0 + 50_000L
        SubmissionLog.rejected(attempt("borealis2", later), 400, reason)
        SubmissionLog.rejected(attempt(time = later, address = elsewhere), 400, reason)
        SubmissionLog.rejected(attempt(time = later, item = "video_00099"), 400, reason)
        SubmissionLog.rejected(attempt(time = later), 412, "Duplicate")
        SubmissionLog.rejected(attempt(time = later, taskId = "task-2", task = "kis-2"), 400, reason)
        log = SubmissionLog.log()
        assertEquals(6, log.total)
        assertEquals(505, log.rejected)
        assertTrue(log.entries.take(5).all { it.repeats == 1 && it.last == null })

        /* A minute after the last attempt, the same attempt is a new entry; within the minute, it is counted with the one before. */
        SubmissionLog.rejected(attempt(time = t0 + 499 * 100L + SubmissionLog.COLLAPSE_MS), 400, reason)
        assertEquals(6, SubmissionLog.log().total)
        assertEquals(501, SubmissionLog.log().entries.last().repeats)
        SubmissionLog.rejected(attempt(time = t0 + 499 * 100L + 2 * SubmissionLog.COLLAPSE_MS + 1), 400, reason)
        log = SubmissionLog.log()
        assertEquals(7, log.total)
        assertEquals(1, log.entries.first().repeats)
        assertEquals(507, log.rejected)
    }

    @Test
    @DisplayName("ever different attempts that are rejected make a limited number of entries per minute and source; the further ones are counted by one entry")
    fun manyDifferentRejections() {
        val folder = Files.createTempDirectory("dres-submission-log")
        try {
            SubmissionLog.configure(folder)
            val limit = SubmissionLog.MAX_REJECTED_PER_SOURCE
            for (i in 0 until 500) {
                SubmissionLog.rejected(attempt(time = t0 + i * 10L, item = "video_$i"), 400, "Could not find media item with name 'video_$i'.")
            }
            var log = SubmissionLog.log()
            assertEquals(limit + 1, log.total)
            assertEquals(500, log.rejected)
            val further = log.entries.first()
            assertEquals(500 - limit, further.repeats)
            assertEquals("aurora1", further.user)
            assertEquals(400, further.code)
            assertTrue(further.reason!!.startsWith("More than $limit rejected attempts within a minute: this entry counts the further ones, whatever they were. The first of them: Could not find media item with name 'video_$limit'."), further.reason)
            assertTrue(further.answers.isEmpty())
            assertEquals(t0 + limit * 10L, further.timestamp)
            assertEquals(t0 + 499 * 10L, further.last)
            assertEquals((0 until limit).map { "video_$it" }.reversed(), log.entries.drop(1).map { it.answers.single().item })
            assertTrue(log.entries.drop(1).all { it.repeats == 1 })

            /* Other users are not affected, nor are the submissions of this user that are taken. */
            SubmissionLog.rejected(attempt("borealis2", t0 + 6000, "video_1"), 400, "Could not find media item with name 'video_1'.")
            SubmissionLog.accepted(attempt(time = t0 + 6000), "submission-1", ApiVerdictStatus.WRONG)
            log = SubmissionLog.log()
            assertEquals(limit + 3, log.total)
            assertEquals(listOf("aurora1", "borealis2"), log.entries.take(2).map { it.user })
            assertEquals(1, log.entries[1].repeats)

            /* An attempt that has an entry of its own is still counted there. */
            SubmissionLog.rejected(attempt(time = t0 + 7000, item = "video_3"), 400, "Could not find media item with name 'video_3'.")
            log = SubmissionLog.log()
            assertEquals(limit + 3, log.total)
            assertEquals(2, log.entries.first { it.answers.singleOrNull()?.item == "video_3" }.repeats)
            assertEquals(500 - limit, log.entries.first { it.id == further.id }.repeats)

            /* The count that was not written yet is written when the server stops. */
            SubmissionLog.close()
            SubmissionLog.configure(folder)
            log = SubmissionLog.log()
            assertEquals(limit + 3, log.total)
            assertEquals(502, log.rejected)
            assertEquals(500 - limit, log.entries.first { it.id == further.id }.repeats)

            /* A minute later, attempts make entries of their own again. */
            SubmissionLog.rejected(attempt(time = t0 + SubmissionLog.COLLAPSE_MS + 1, item = "video_new"), 400, "Could not find media item with name 'video_new'.")
            log = SubmissionLog.log()
            assertEquals(limit + 4, log.total)
            assertEquals(1, log.entries.first().repeats)
            assertEquals("video_new", log.entries.first().answers.single().item)

            /* Nobody is logged in: the limit goes by the address, whatever evaluation the requests name. */
            for (i in 0 until 300) {
                SubmissionLog.rejected(attempt(null, t0 + i, null, null, elsewhere, null, null, "made-up-$i"), 401, "Not logged in: the request states no session.")
            }
            SubmissionLog.rejected(attempt(null, t0 + 300, null, null, "203.0.113.99", null, null, "made-up"), 401, "Not logged in: the request states no session.")
            log = SubmissionLog.log()
            assertEquals(limit + 4 + limit + 1 + 1, log.total)
            assertEquals("203.0.113.99", log.entries.first().address)
            assertEquals(300 - limit, log.entries[1].repeats)
            assertEquals(elsewhere, log.entries[1].address)
            assertNull(log.entries[1].user)
        } finally {
            SubmissionLog.reset()
            deleteFolder(folder)
        }
    }

    @Test
    @DisplayName("submissions that are taken always make entries of their own, however alike they are")
    fun acceptedAreNeverCounted() {
        for (i in 0 until 5) {
            SubmissionLog.accepted(attempt(time = t0 + i), "submission-$i", ApiVerdictStatus.WRONG)
        }
        val log = SubmissionLog.log()
        assertEquals(5, log.total)
        assertEquals(5, log.accepted)
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), log.entries.map { it.id })
    }

    @Test
    @DisplayName("a verdict that changes later is noted with the entry, next to the verdict the submission had when it arrived")
    fun verdictChanges() {
        SubmissionLog.accepted(attempt(), "submission-1", ApiVerdictStatus.INDETERMINATE)
        SubmissionLog.accepted(attempt("borealis2", t0 + 10), "submission-2", ApiVerdictStatus.CORRECT)

        /* A judge decides. */
        SubmissionLog.verdict("submission-1", ApiVerdictStatus.CORRECT, t0 + 30_000)
        var entry = SubmissionLog.log().entries.last()
        assertEquals(ApiVerdictStatus.INDETERMINATE, entry.verdict)
        assertEquals(ApiVerdictStatus.CORRECT, entry.verdictNow)
        assertEquals(t0 + 30_000, entry.verdictChanged)

        /* Told once more, nothing changes. */
        SubmissionLog.verdict("submission-1", ApiVerdictStatus.CORRECT, t0 + 40_000)
        assertEquals(t0 + 30_000, SubmissionLog.log().entries.last().verdictChanged)

        /* An administrator changes it. */
        SubmissionLog.verdict("submission-1", ApiVerdictStatus.WRONG, t0 + 50_000)
        entry = SubmissionLog.log().entries.last()
        assertEquals(ApiVerdictStatus.WRONG, entry.verdictNow)
        assertEquals(t0 + 50_000, entry.verdictChanged)

        /* A verdict that is told but has not changed leaves no trace; one that changes and changes back says when. */
        SubmissionLog.verdict("submission-2", ApiVerdictStatus.CORRECT, t0 + 60_000)
        entry = SubmissionLog.log().entries.first()
        assertNull(entry.verdictNow)
        assertNull(entry.verdictChanged)
        SubmissionLog.verdict("submission-2", ApiVerdictStatus.WRONG, t0 + 61_000)
        SubmissionLog.verdict("submission-2", ApiVerdictStatus.CORRECT, t0 + 62_000)
        entry = SubmissionLog.log().entries.first()
        assertEquals(ApiVerdictStatus.CORRECT, entry.verdict)
        assertNull(entry.verdictNow)
        assertEquals(t0 + 62_000, entry.verdictChanged)

        /* A submission the log does not know. */
        SubmissionLog.verdict("submission-9", ApiVerdictStatus.CORRECT, t0 + 70_000)
        assertEquals(2, SubmissionLog.log().total)
    }

    @Test
    @DisplayName("the filter looks at names, address, result, reason and what was submitted; only rejected attempts on request; the limit counts after the filter")
    fun filter() {
        SubmissionLog.accepted(attempt("aurora1", t0, "video_00017"), "submission-1", ApiVerdictStatus.CORRECT)
        SubmissionLog.accepted(attempt("aurora2", t0 + 1, "video_00018"), "submission-2", ApiVerdictStatus.WRONG)
        SubmissionLog.accepted(attempt("borealis1", t0 + 2, null, "A red bicycle", elsewhere), "submission-3", ApiVerdictStatus.INDETERMINATE)
        SubmissionLog.rejected(attempt("borealis1", t0 + 3, "video_00017", null, elsewhere), 412, "Duplicate submission received.")
        SubmissionLog.rejected(attempt(null, t0 + 4, null, null, elsewhere, null, null), 401, "Not logged in: the request states no session.")

        fun users(filter: String?, rejectedOnly: Boolean = false) = SubmissionLog.log(filter = filter, rejectedOnly = rejectedOnly).entries.map { it.user }
        assertEquals(listOf(null, "borealis1", "borealis1", "aurora2", "aurora1"), users(null))
        assertEquals(listOf(null, "borealis1", "borealis1", "aurora2", "aurora1"), users("   "))
        assertEquals(listOf("aurora2", "aurora1"), users("AURORA"))
        assertEquals(listOf("aurora2"), users("aurora2"))
        assertEquals(listOf("borealis1", "borealis1"), users("borealis"))
        assertEquals(listOf("borealis1", "aurora1"), users("video_00017"))
        assertEquals(listOf("borealis1"), users("red bicycle"))
        assertEquals(listOf(null, "borealis1", "borealis1"), users(elsewhere))
        assertEquals(listOf("borealis1"), users("duplicate"))
        assertEquals(listOf<String?>(null), users("not logged in"))
        assertEquals(listOf<String?>(null), users("401"))
        assertEquals(listOf("aurora1"), users("correct"))
        assertEquals(listOf("borealis1"), users("indeterminate"))
        assertEquals(listOf(null, "borealis1"), users("rejected"))
        assertEquals(listOf("borealis1", "borealis1", "aurora2", "aurora1"), users("kis-1"))
        assertEquals(listOf(null, "borealis1", "borealis1", "aurora2", "aurora1"), users("vbs 2027"))
        assertEquals(listOf("borealis1"), users("submission-3"))
        assertEquals(emptyList<String?>(), users("no such thing"))

        assertEquals(listOf(null, "borealis1"), users(null, true))
        assertEquals(listOf("borealis1"), users("borealis", true))

        val limited = SubmissionLog.log(limit = 2, filter = "video")
        assertEquals(listOf("borealis1", "aurora2"), limited.entries.map { it.user })
        assertEquals(3, limited.matching)
        assertEquals(5, limited.total)
        assertTrue(SubmissionLog.log(limit = 0).entries.isEmpty())
        assertEquals(5, SubmissionLog.log(limit = 0).matching)
        assertEquals(5, SubmissionLog.log(limit = -3).matching)
        assertEquals(5, SubmissionLog.log(limit = Int.MAX_VALUE).entries.size)
    }

    @Test
    @DisplayName("for a task that hides its results, what was submitted is withheld (and not found by the filter); everything else is there")
    fun hiddenResults() {
        SubmissionLog.accepted(attempt("aurora1", t0, "video_00017"), "submission-1", ApiVerdictStatus.CORRECT)
        SubmissionLog.rejected(attempt("aurora1", t0 + 1, "video_00017"), 412, "Duplicate submission received.")
        SubmissionLog.accepted(attempt("borealis1", t0 + 2, "video_00017", taskId = "task-2", task = "kis-2"), "submission-2", ApiVerdictStatus.WRONG)
        SubmissionLog.rejected(attempt(null, t0 + 3, null, taskId = "task-1"), 401, "Not logged in: the request states no session.")

        val hidden = SubmissionLog.log(hiddenTasks = setOf("task-1"))
        val (anonymous, other, duplicate, taken) = hidden.entries
        assertTrue(taken.hidden)
        assertTrue(taken.answers.isEmpty())
        assertEquals(ApiVerdictStatus.CORRECT, taken.verdict)
        assertEquals("aurora1", taken.user)
        assertTrue(duplicate.hidden)
        assertTrue(duplicate.answers.isEmpty())
        assertEquals("Duplicate submission received.", duplicate.reason)
        assertFalse(other.hidden)
        assertEquals("video_00017", other.answers.single().item)
        /* Nothing was submitted with it, so nothing is withheld. */
        assertFalse(anonymous.hidden)

        /* Who looks for the video only finds the submission whose task shows what was submitted. */
        assertEquals(listOf("borealis1"), SubmissionLog.log(filter = "video_00017", hiddenTasks = setOf("task-1")).entries.map { it.user })
        assertEquals(1, SubmissionLog.log(filter = "video_00017", hiddenTasks = setOf("task-1")).matching)
        assertEquals(3, SubmissionLog.log(filter = "video_00017").matching)

        /* Once the task has ended, everything is there; the log itself was not changed. */
        val shown = SubmissionLog.log()
        assertTrue(shown.entries.none { it.hidden })
        assertEquals("video_00017", shown.entries.last().answers.single().item)
    }

    @Test
    @DisplayName("what is taken from a submission: the answers as the client has sent them, shortened and limited in number")
    fun submitted() {
        val long = "x".repeat(1000)
        val submission = ApiClientSubmission(
            listOf(
                ApiClientAnswerSet(answers = listOf(ApiClientAnswer(mediaItemName = "video_00017", mediaItemCollectionName = "V3C1", start = 1000, end = 2000))),
                ApiClientAnswerSet(answers = listOf(ApiClientAnswer(text = long), ApiClientAnswer(text = "line one\nline two\ttab\u0000")))
            )
        )
        val attempt = attempt(item = null)
        attempt.submitted(submission)
        assertEquals(3, attempt.answers.size)
        assertEquals(0, attempt.moreAnswers)
        assertEquals(ApiSubmissionLogAnswer("video_00017", "V3C1", 1000L, 2000L, null), attempt.answers[0])
        assertEquals(200, attempt.answers[1].text!!.length)
        assertTrue(attempt.answers[1].text!!.endsWith("\u2026"))
        assertEquals("line oneline twotab", attempt.answers[2].text)

        val many = ApiClientSubmission(listOf(ApiClientAnswerSet(answers = (1..20).map { ApiClientAnswer(text = "answer $it") })))
        attempt.submitted(many)
        assertEquals(SubmissionLog.MAX_ANSWERS, attempt.answers.size)
        assertEquals(20 - SubmissionLog.MAX_ANSWERS, attempt.moreAnswers)
        assertEquals("answer 1", attempt.answers.first().text)

        val empty = ApiClientSubmission(emptyList())
        attempt.submitted(empty)
        assertTrue(attempt.answers.isEmpty())
        assertEquals(0, attempt.moreAnswers)

        /* Names in an entry are shortened as well, and nothing in them breaks a line of the file. */
        val odd = SubmissionLog.Attempt("192.0.2.10\r\n", "client\n" + "c".repeat(500), "e".repeat(500), t0)
        odd.user = "u".repeat(500)
        SubmissionLog.rejected(odd, 400, "r".repeat(1000) + "\n")
        val entry = SubmissionLog.log().entries.single()
        assertEquals("192.0.2.10", entry.address)
        assertEquals(128, entry.user!!.length)
        assertEquals(128, entry.evaluationId!!.length)
        assertEquals(160, entry.client!!.length)
        assertEquals(300, entry.reason!!.length)
        assertFalse(entry.client!!.contains('\n'))
    }

    @Test
    @DisplayName("only so many entries are kept; the oldest go first, and what is counted goes with them")
    fun limitOfEntries() {
        SubmissionLog.rejected(attempt(time = t0 - 2), 400, "first")
        SubmissionLog.rejected(attempt(time = t0 - 1), 400, "first")
        SubmissionLog.accepted(attempt(time = t0 - 1), "submission-first", ApiVerdictStatus.CORRECT)
        for (i in 0 until SubmissionLog.MAX_KEPT - 2) {
            SubmissionLog.accepted(attempt(time = t0 + i), "submission-$i", ApiVerdictStatus.WRONG)
        }
        var log = SubmissionLog.log(limit = 1)
        assertEquals(SubmissionLog.MAX_KEPT, log.total)
        assertEquals(SubmissionLog.MAX_KEPT - 1, log.accepted)
        assertEquals(2, log.rejected)

        /* One more: the oldest entry goes, which stood for the two rejected attempts. */
        SubmissionLog.accepted(attempt(time = t0 + SubmissionLog.MAX_KEPT), "submission-last", ApiVerdictStatus.WRONG)
        log = SubmissionLog.log(limit = SubmissionLog.MAX_LIMIT)
        assertEquals(SubmissionLog.MAX_KEPT, log.total)
        assertEquals(SubmissionLog.MAX_KEPT, log.accepted)
        assertEquals(0, log.rejected)
        assertEquals(SubmissionLog.MAX_LIMIT, log.entries.size)
        assertEquals("submission-last", log.entries.first().submissionId)
        assertTrue(SubmissionLog.knows("submission-first"))

        /* The same attempt as at the beginning makes a new entry, since the one that counted is gone. With it, the oldest submission goes. */
        SubmissionLog.rejected(attempt(time = t0), 400, "first")
        log = SubmissionLog.log(limit = 1)
        assertEquals(1, log.entries.single().repeats)
        assertEquals(1, log.rejected)
        assertEquals(SubmissionLog.MAX_KEPT - 1, log.accepted)
        assertFalse(SubmissionLog.knows("submission-first"))
        assertTrue(SubmissionLog.knows("submission-0"))
        /* A verdict for a submission that is not kept anymore changes nothing. */
        SubmissionLog.verdict("submission-first", ApiVerdictStatus.WRONG)
        assertEquals(SubmissionLog.MAX_KEPT, SubmissionLog.log(limit = 1).total)
    }

    @Test
    @DisplayName("the verdict of a submission as a whole: what most of its answer sets say")
    fun overall() {
        val (c, w, u, i) = listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG, ApiVerdictStatus.UNDECIDABLE, ApiVerdictStatus.INDETERMINATE)
        assertNull(SubmissionLog.overall(emptyList()))
        assertEquals(c, SubmissionLog.overall(listOf(c)))
        assertEquals(i, SubmissionLog.overall(listOf(i)))
        assertEquals(w, SubmissionLog.overall(listOf(w, w, c)))
        assertEquals(c, SubmissionLog.overall(listOf(w, c)))
        assertEquals(w, SubmissionLog.overall(listOf(i, w)))
        assertEquals(u, SubmissionLog.overall(listOf(i, u)))
        assertEquals(i, SubmissionLog.overall(listOf(i, i, c)))
    }

    @Test
    @DisplayName("the log is written to a file and read again when the server starts, with the counts and the changed verdicts; a session is never in it")
    fun file() {
        val folder = Files.createTempDirectory("dres-submission-log")
        try {
            SubmissionLog.configure(folder)
            SubmissionLog.accepted(attempt(), "submission-1", ApiVerdictStatus.INDETERMINATE, "A remark")
            for (i in 0 until 9) {
                SubmissionLog.rejected(attempt("borealis2", t0 + 100 + i), 412, "Duplicate submission received.")
            }
            SubmissionLog.verdict("submission-1", ApiVerdictStatus.CORRECT, t0 + 5000)
            SubmissionLog.rejected(attempt(null, t0 + 6000, null, null, elsewhere, null, null), 401, "Not logged in: the request states no session.")
            val before = SubmissionLog.log(now = t0)

            SubmissionLog.flush()
            val file = folder.resolve("submissions.jsonl")
            assertTrue(Files.isRegularFile(file))
            /* The entry that counts is written when it is made and when its count has doubled: 1, 2, 4, 8. */
            assertEquals(2 + 4 + 1, Files.readAllLines(file).size)

            /* The server stops and starts. The ninth attempt was not in the file yet; it is written at the end. */
            SubmissionLog.close()
            val text = Files.readString(file)
            assertEquals(8, Files.readAllLines(file).size)
            assertFalse(text.contains("session\":"))
            assertFalse(text.contains("token", ignoreCase = true))
            assertFalse(text.contains("password", ignoreCase = true))

            SubmissionLog.configure(folder)
            val after = SubmissionLog.log(now = t0)
            assertEquals(before, after)
            assertEquals(3, after.total)
            assertEquals(1, after.accepted)
            assertEquals(10, after.rejected)
            assertEquals(9, after.entries[1].repeats)
            assertEquals(ApiVerdictStatus.CORRECT, after.entries[2].verdictNow)
            assertEquals("A remark", after.entries[2].reason)
            assertTrue(SubmissionLog.knows("submission-1"))

            /* Entries get the numbers that follow, and verdicts of submissions from before the restart are still noted. */
            SubmissionLog.accepted(attempt(time = t0 + 9000), "submission-2", ApiVerdictStatus.WRONG)
            SubmissionLog.verdict("submission-1", ApiVerdictStatus.WRONG, t0 + 9500)
            val latest = SubmissionLog.log()
            assertEquals(4L, latest.entries.first().id)
            assertEquals(ApiVerdictStatus.WRONG, latest.entries.last().verdictNow)

            /* A line that was cut off, or is no entry at all, is skipped. */
            SubmissionLog.close()
            Files.writeString(file, Files.readString(file) + "{\"id\":99,\"timestamp\":1,\"outco\nnot json at all\n\n")
            SubmissionLog.configure(folder)
            assertEquals(4, SubmissionLog.log().total)
            assertEquals(ApiVerdictStatus.WRONG, SubmissionLog.log().entries.last().verdictNow)
            assertEquals(0L, SubmissionLog.dropped)
        } finally {
            SubmissionLog.reset()
            deleteFolder(folder)
        }
    }

    @Test
    @DisplayName("a line that was cut off (the server was stopped while writing) does not take the next entry with it; an entry is found by its number")
    fun cutOffLine() {
        val folder = Files.createTempDirectory("dres-submission-log")
        try {
            SubmissionLog.configure(folder)
            SubmissionLog.accepted(attempt(), "submission-1", ApiVerdictStatus.CORRECT)
            SubmissionLog.close()
            val file = folder.resolve("submissions.jsonl")
            Files.writeString(file, Files.readString(file) + "{\"id\":2,\"timest")
            SubmissionLog.configure(folder)
            assertEquals(1, SubmissionLog.log().entries.size)
            SubmissionLog.accepted(attempt(user = "borealis2", time = t0 + 1000), "submission-2", ApiVerdictStatus.WRONG)
            SubmissionLog.close()
            SubmissionLog.configure(folder)
            val entries = SubmissionLog.log().entries
            assertEquals(listOf("borealis2", "aurora1"), entries.map { it.user })

            /* An entry by its number, as it is by now; none for a number the log does not have. */
            assertEquals(entries[0], SubmissionLog.entry(entries[0].id))
            assertEquals("submission-1", SubmissionLog.entry(entries[1].id)!!.submissionId)
            SubmissionLog.verdict("submission-1", ApiVerdictStatus.WRONG)
            assertEquals(ApiVerdictStatus.WRONG, SubmissionLog.entry(entries[1].id)!!.verdictNow)
            assertEquals(null, SubmissionLog.entry(999_999L))
            assertEquals(null, SubmissionLog.entry(-1L))
        } finally {
            SubmissionLog.configure(null)
            deleteFolder(folder)
        }
    }

    @Test
    @DisplayName("a file that has grown large is started anew; the one before it is kept and read as well")
    fun fileIsStartedAnew() {
        val folder = Files.createTempDirectory("dres-submission-log")
        try {
            SubmissionLog.configure(folder)
            /* About 400 bytes per entry: more than the file takes. */
            val text = "t".repeat(190)
            val count = (SubmissionLog.MAX_FILE_BYTES / 380L).toInt() + 3000
            for (i in 0 until count) {
                SubmissionLog.accepted(attempt(time = t0 + i, item = null, text = text), "submission-$i", ApiVerdictStatus.WRONG)
            }
            SubmissionLog.close()
            assertEquals(0L, SubmissionLog.dropped)
            val previous = folder.resolve("submissions.1.jsonl")
            val current = folder.resolve("submissions.jsonl")
            assertTrue(Files.isRegularFile(previous))
            assertTrue(Files.isRegularFile(current))
            assertTrue(Files.size(previous) > SubmissionLog.MAX_FILE_BYTES)
            assertTrue(Files.size(previous) < SubmissionLog.MAX_FILE_BYTES + 2000)
            assertTrue(Files.size(current) < SubmissionLog.MAX_FILE_BYTES)
            assertEquals(count, Files.readAllLines(previous).size + Files.readAllLines(current).size)

            /* Both files are read; the latest entries are kept. */
            SubmissionLog.configure(folder)
            val log = SubmissionLog.log(limit = 1)
            assertEquals(minOf(count, SubmissionLog.MAX_KEPT), log.total)
            assertEquals("submission-${count - 1}", log.entries.single().submissionId)
            assertEquals(count.toLong(), log.entries.single().id)
        } finally {
            SubmissionLog.reset()
            deleteFolder(folder)
        }
    }

    @Test
    @DisplayName("many submissions at the same time: every one makes its entry, with a number of its own")
    fun manyAtOnce() {
        val folder = Files.createTempDirectory("dres-submission-log")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(16)
        try {
            SubmissionLog.configure(folder)
            val threads = 16
            val each = 500
            val done = (0 until threads).map { thread ->
                pool.submit {
                    for (i in 0 until each) {
                        if (i % 5 == 4) {
                            SubmissionLog.rejected(attempt("user$thread", t0 + i, "video_$i"), 412, "Duplicate submission received.")
                        } else {
                            SubmissionLog.accepted(attempt("user$thread", t0 + i, "video_$i"), "submission-$thread-$i", ApiVerdictStatus.INDETERMINATE)
                        }
                        if (i % 7 == 0) SubmissionLog.verdict("submission-$thread-${i / 2}", ApiVerdictStatus.CORRECT)
                        if (i % 50 == 0) assertNotNull(SubmissionLog.log(limit = 100, filter = "user$thread"))
                    }
                }
            }
            done.forEach { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
            val log = SubmissionLog.log(limit = SubmissionLog.MAX_LIMIT)
            /* Every submission that was taken has its entry; of the rejected attempts of a user, twenty have, and one entry counts the others. */
            val entries = threads * each * 4 / 5 + threads * (SubmissionLog.MAX_REJECTED_PER_SOURCE + 1)
            assertEquals(entries, log.total)
            assertEquals(threads * each * 4 / 5, log.accepted)
            assertEquals(threads * each / 5, log.rejected)
            assertEquals(SubmissionLog.MAX_LIMIT, log.entries.map { it.id }.toSet().size)
            assertEquals((1L..entries).toList().takeLast(SubmissionLog.MAX_LIMIT).reversed(), log.entries.map { it.id })
            assertEquals(threads * each * 4 / 5, SubmissionLog.log(limit = 0, filter = "ACCEPTED").matching)

            SubmissionLog.close()
            assertEquals(0L, SubmissionLog.dropped)
            SubmissionLog.configure(folder)
            val read = SubmissionLog.log(limit = SubmissionLog.MAX_LIMIT)
            assertEquals(log.copy(now = 0), read.copy(now = 0))
        } finally {
            pool.shutdownNow()
            SubmissionLog.reset()
            deleteFolder(folder)
        }
    }

    private fun deleteFolder(folder: Path) {
        Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }
}
