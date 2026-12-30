package dres.run

import dev.dres.api.rest.types.collection.ApiMediaItem
import dev.dres.api.rest.types.collection.ApiMediaType
import dev.dres.api.rest.types.evaluation.submission.ApiAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerType
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.data.model.run.TaskSubmissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tests for [TaskSubmissions]: the submissions of a task as they are kept in memory, brought up to date with what
 * changes in the database, and handed out to viewers (as a whole or only what has changed) and to the checks of new
 * submissions.
 */
class TaskSubmissionsTest {

    private val video = ApiMediaItem("item1", "video 1", ApiMediaType.VIDEO, "collection", "videos/1", 60_000L, 25f)

    /** What the database holds: submissions by the ID of their (single) answer set in the database. */
    private val database = LinkedHashMap<String, ApiSubmission>()

    private val fullReads = AtomicInteger()
    private val partialReads = mutableListOf<List<String>>()

    /** Runs while what has changed is being read, if set (to let something else happen at that moment). */
    @Volatile
    private var whileReading: (() -> Unit)? = null

    /** Runs while everything is being read, if set. */
    @Volatile
    private var whileReadingAll: (() -> Unit)? = null

    @Volatile
    private var failPartial = false

    @Volatile
    private var failAll = false

    private fun references(xdId: String, submission: ApiSubmission) = submission.answers.map { TaskSubmissions.Reference(it.id, xdId, submission.teamId, submission.memberId) }

    /** The number of times the status of all answer sets was read. */
    private val stateReads = AtomicInteger()

    /**
     * @param states False for [TaskSubmissions] that cannot ask for the status of the stored answer sets: their
     * regular look at everything reads everything.
     */
    private fun create(reloadMs: Long = 60_000L, states: Boolean = true) = TaskSubmissions(
        "task1", reloadMs,
        {
            if (this.failAll) throw IllegalStateException("database not available")
            this.fullReads.incrementAndGet()
            this.whileReadingAll?.invoke()
            synchronized(this.database) { this.database.map { it.value to references(it.key, it.value) } }
        },
        { xdIds ->
            if (this.failPartial) throw IllegalStateException("answer set removed")
            synchronized(this.partialReads) { this.partialReads.add(xdIds.sorted()) }
            this.whileReading?.invoke()
            synchronized(this.database) { xdIds.mapNotNull { xdId -> this.database[xdId]?.let { it to references(xdId, it) } } }
        },
        if (states) {
            {
                if (this.failAll) throw IllegalStateException("database not available")
                this.stateReads.incrementAndGet()
                this.whileReadingAll?.invoke()
                synchronized(this.database) { this.database.mapValues { it.value.answers[0].status.name } }
            }
        } else {
            null
        }
    )

    /** Stores a submission in the "database"; returns the ID of its answer set there. */
    private fun store(id: String, team: String, timestamp: Long, status: ApiVerdictStatus = ApiVerdictStatus.INDETERMINATE, user: String = "user-$team", text: String? = null): String {
        val answer = if (text != null) ApiAnswer(ApiAnswerType.TEXT, null, text) else ApiAnswer(ApiAnswerType.TEMPORAL, this.video, null, 1000, 2000)
        val submission = ApiSubmission(id, team, user, "team $team", user, timestamp, listOf(ApiAnswerSet("as-$id", status, "task1", listOf(answer))))
        synchronized(this.database) { this.database["xd-$id"] = submission }
        return "xd-$id"
    }

    private fun ids(list: List<ApiSubmission>) = list.map { it.submissionId }
    private fun parse(json: ByteArray): List<Map<String, Any?>> {
        @Suppress("UNCHECKED_CAST")
        return com.fasterxml.jackson.databind.ObjectMapper().readValue(json, List::class.java) as List<Map<String, Any?>>
    }

    @Test
    @DisplayName("everything is read once; after that, only what is reported as changed")
    fun readsOnlyWhatChanged() {
        store("s1", "a", 100); store("s2", "b", 200)
        val submissions = create()
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
        assertEquals(1, this.fullReads.get())
        assertTrue(this.partialReads.isEmpty())

        /* A new submission and a verdict for an old one. */
        submissions.changed(listOf(store("s3", "a", 300), store("s1", "a", 100, ApiVerdictStatus.CORRECT)))
        val list = submissions.list()
        assertEquals(listOf("s1", "s2", "s3"), ids(list))
        assertEquals(ApiVerdictStatus.CORRECT, list[0].answers[0].status)
        assertEquals(1, this.fullReads.get())
        assertEquals(listOf(listOf("xd-s1", "xd-s3")), this.partialReads)

        /* Nothing reported: nothing read, and the very same list is handed out. */
        assertSame(list, submissions.list())
        assertEquals(1, this.partialReads.size)
    }

    @Test
    @DisplayName("a change that nobody has reported does not show until everything is read again")
    fun unreportedChangeShowsWithTheNextFullRead() {
        store("s1", "a", 100)
        val submissions = create(reloadMs = 150L, states = false)
        assertEquals(listOf("s1"), ids(submissions.list()))
        store("s2", "a", 200)
        assertEquals(listOf("s1"), ids(submissions.list()))
        Thread.sleep(200)
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
        assertEquals(2, this.fullReads.get())
    }

    @Test
    @DisplayName("the regular look at everything compares the status of what is stored with what is kept and only reads what differs")
    fun regularLookReadsOnlyWhatDiffers() {
        store("s1", "a", 100); store("s2", "b", 200); store("s3", "c", 300)
        val submissions = create(reloadMs = 150L)
        val first = submissions.changes(null, null)
        assertEquals(listOf("s1", "s2", "s3"), ids(submissions.list()))

        /* Nothing has happened: the look at everything finds no difference and reads no submission. */
        Thread.sleep(200)
        assertEquals("[]", String(submissions.changes(first.token, null).json))
        assertEquals(1, this.fullReads.get())
        assertEquals(1, this.stateReads.get())
        assertTrue(this.partialReads.isEmpty())
        assertEquals(1L, submissions.comparisons)

        /* It is not due again right away. */
        submissions.list()
        assertEquals(1, this.stateReads.get())

        /* A new submission and a verdict that nobody has reported: the next look finds both, and only those are read. */
        store("s4", "a", 400); store("s2", "b", 200, ApiVerdictStatus.CORRECT)
        assertEquals(listOf("s1", "s2", "s3"), ids(submissions.list()))
        Thread.sleep(200)
        val list = submissions.list()
        assertEquals(listOf("s1", "s2", "s3", "s4"), ids(list))
        assertEquals(ApiVerdictStatus.CORRECT, list[1].answers[0].status)
        assertEquals(1, this.fullReads.get())
        assertEquals(listOf(listOf("xd-s2", "xd-s4")), this.partialReads)
        /* For a viewer, these are two changes like any other. */
        val delta = submissions.changes(first.token, null)
        assertFalse(delta.complete)
        assertEquals(listOf("s2", "s4"), parse(delta.json).map { it["submissionId"] })

        /* What was reported in the meantime is read along with it. */
        Thread.sleep(200)
        submissions.changed(listOf(store("s5", "b", 500)))
        store("s6", "c", 600)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5", "s6"), ids(submissions.list()))
        assertEquals(listOf("xd-s5", "xd-s6"), this.partialReads.last())
        assertEquals(1, this.fullReads.get())
    }

    @Test
    @DisplayName("if the status of what is stored cannot be read, the regular look reads everything")
    fun regularLookFallsBack() {
        store("s1", "a", 100)
        val submissions = create(reloadMs = 150L)
        submissions.list()
        store("s2", "a", 200)
        Thread.sleep(200)
        this.failAll = true
        try {
            submissions.list()
            throw AssertionError("expected the read to fail")
        } catch (e: IllegalStateException) {
            /* Neither the status nor everything can be read at the moment. */
        }
        this.failAll = false
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
    }

    @Test
    @DisplayName("while everything is read again because of its age, nobody waits: what is kept is complete")
    fun routineRereadDoesNotBlock() {
        store("s1", "a", 100)
        val submissions = create(reloadMs = 150L)
        val before = submissions.list()
        Thread.sleep(200)

        /* Somebody asks, which starts reading everything again; that takes a while. */
        val reading = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        this.whileReadingAll = { reading.countDown(); proceed.await(5, TimeUnit.SECONDS) }
        store("s2", "a", 200) /* Stored, but not reported: only the second reading finds it. */
        var fresh: List<ApiSubmission>? = null
        val first = thread { fresh = submissions.list() }
        assertTrue(reading.await(5, TimeUnit.SECONDS))

        /* Others get what is kept in the meantime, at once. */
        var meanwhile: List<ApiSubmission>? = null
        val second = thread { meanwhile = submissions.list() }
        second.join(2000)
        assertFalse(second.isAlive, "nobody has to wait for the routine reading")
        assertSame(before, meanwhile)
        assertEquals(1, submissions.ofTeam("a").size)

        /* A change that is reported in the meantime is another matter: whoever asks then waits for it. */
        submissions.changed(listOf(store("s3", "a", 300)))
        var after: List<String>? = null
        val third = thread { after = ids(submissions.list()) }
        third.join(300)
        assertTrue(third.isAlive, "a reported change is waited for")
        this.whileReadingAll = null
        proceed.countDown()
        first.join(5000); third.join(5000)
        /* The reading has found what was stored without being reported (and whatever was stored until it took place). */
        assertTrue(ids(fresh!!).containsAll(listOf("s1", "s2")))
        assertEquals(listOf("s1", "s2", "s3"), after)
    }

    @Test
    @DisplayName("the submissions are in the order of submission, whichever way they were read")
    fun orderOfSubmission() {
        store("late", "a", 300); store("early", "b", 100)
        val submissions = create()
        assertEquals(listOf("early", "late"), ids(submissions.list()))
        submissions.changed(listOf(store("middle", "c", 200), store("first", "c", 50)))
        assertEquals(listOf("first", "early", "middle", "late"), ids(submissions.list()))
        assertEquals(listOf("xd-first", "xd-middle"), submissions.ofTeam("c").map { it.xdId })
    }

    @Test
    @DisplayName("the answer sets of a team and of a member of a team")
    fun answerSetsOfTeamAndMember() {
        store("s1", "a", 100, user = "u1"); store("s2", "a", 200, user = "u2"); store("s3", "b", 300, user = "u1"); store("s4", "a", 400, user = "u1")
        val submissions = create()
        assertEquals(listOf("as-s1", "as-s2", "as-s4"), submissions.ofTeam("a").map { it.id })
        assertEquals(listOf("as-s1", "as-s4"), submissions.ofMember("a", "u1").map { it.id })
        assertEquals(listOf("as-s3"), submissions.ofMember("b", "u1").map { it.id })
        assertTrue(submissions.ofTeam("nobody").isEmpty())
        assertTrue(submissions.ofMember("a", "u3").isEmpty())
    }

    @Test
    @DisplayName("whoever asks while a change is being read waits for it (a submission that was just stored is there for the checks of the next one)")
    fun readerWaitsForAnUpdateInProgress() {
        store("s1", "a", 100)
        val submissions = create()
        assertEquals(1, submissions.ofTeam("a").size)

        /* A second submission of the team is committed and reported. A viewer asks and starts reading it ... */
        submissions.changed(listOf(store("s2", "a", 200)))
        val reading = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        this.whileReading = { reading.countDown(); proceed.await(5, TimeUnit.SECONDS) }
        val viewer = thread { submissions.list() }
        assertTrue(reading.await(5, TimeUnit.SECONDS))

        /* ... and at that moment, the next submission of the team is checked against the earlier ones. */
        var found: List<String>? = null
        val check = thread { found = submissions.ofTeam("a").map { it.id } }
        check.join(300)
        assertTrue(check.isAlive, "the check must wait for what is being read; it must not go by the outdated state")
        assertNull(found)
        proceed.countDown()
        check.join(5000); viewer.join(5000)
        assertEquals(listOf("as-s1", "as-s2"), found)
    }

    @Test
    @DisplayName("a change that is reported while another one is being read is not lost")
    fun changeDuringAnUpdate() {
        store("s1", "a", 100)
        val submissions = create()
        submissions.list()
        submissions.changed(listOf(store("s2", "a", 200)))
        var once = true
        this.whileReading = {
            if (once) {
                once = false
                submissions.changed(listOf(store("s3", "a", 300)))
            }
        }
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
        assertEquals(listOf("s1", "s2", "s3"), ids(submissions.list()))
    }

    @Test
    @DisplayName("many readers and many changes at the same time: every reader sees everything that was reported before it asked")
    fun concurrentReadersAndWriters() {
        val submissions = create()
        submissions.list()
        val reported = AtomicInteger(0)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val writer = thread {
            for (i in 1..400) {
                val xdId = store("s%04d".format(i), "team${i % 7}", 1000L + i)
                submissions.changed(listOf(xdId))
                reported.set(i)
                if (i % 20 == 0) Thread.sleep(1)
            }
        }
        val readers = (1..8).map {
            thread {
                while (writer.isAlive) {
                    val before = reported.get()
                    val size = submissions.list().size
                    if (size < before) failures.add("a reader saw $size submissions although $before had been reported")
                    val perTeam = (0..6).sumOf { t -> submissions.ofTeam("team$t").size }
                    if (perTeam < before) failures.add("the teams had $perTeam answer sets although $before had been reported")
                }
            }
        }
        writer.join(); readers.forEach { it.join() }
        assertTrue(failures.isEmpty(), failures.take(3).toString())
        assertEquals(400, submissions.list().size)
        assertEquals(1, this.fullReads.get())
    }

    @Test
    @DisplayName("if what has changed cannot be read one by one, everything is read")
    fun fallsBackToReadingEverything() {
        store("s1", "a", 100)
        val submissions = create()
        submissions.list()
        this.failPartial = true
        submissions.changed(listOf(store("s2", "a", 200)))
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
        assertEquals(2, this.fullReads.get())
    }

    @Test
    @DisplayName("a read that fails is repeated with the next request")
    fun failedReadIsRepeated() {
        store("s1", "a", 100)
        val submissions = create()
        this.failAll = true
        try {
            submissions.list()
            throw AssertionError("expected the read to fail")
        } catch (e: IllegalStateException) {
            /* expected */
        }
        this.failAll = false
        assertEquals(listOf("s1"), ids(submissions.list()))
    }

    @Test
    @DisplayName("invalidate() and release() make everything be read again")
    fun invalidateAndRelease() {
        store("s1", "a", 100)
        val submissions = create()
        submissions.list()
        store("s2", "a", 200)
        submissions.invalidate()
        assertEquals(listOf("s1", "s2"), ids(submissions.list()))
        store("s3", "a", 300)
        submissions.release()
        assertEquals(listOf("s1", "s2", "s3"), ids(submissions.list()))
        assertEquals(3, this.fullReads.get())
    }

    @Test
    @DisplayName("a viewer that states what it has only gets what was added or changed since")
    fun changesSince() {
        store("s1", "a", 100); store("s2", "b", 200)
        val submissions = create()
        val first = submissions.changes(null, null)
        assertTrue(first.complete)
        assertEquals(listOf("s1", "s2"), parse(first.json).map { it["submissionId"] })

        /* Nothing has changed. */
        val same = submissions.changes(first.token, null)
        assertFalse(same.complete)
        assertEquals("[]", String(same.json))
        assertEquals(first.token, same.token)

        /* A verdict and a new submission. */
        submissions.changed(listOf(store("s2", "b", 200, ApiVerdictStatus.WRONG), store("s3", "a", 300)))
        val delta = submissions.changes(first.token, null)
        assertFalse(delta.complete)
        assertEquals(listOf("s2", "s3"), parse(delta.json).map { it["submissionId"] })
        assertNotEquals(first.token, delta.token)
        assertEquals("[]", String(submissions.changes(delta.token, null).json))

        /* Somebody who is further behind gets everything since then; the earlier token still works. */
        submissions.changed(listOf(store("s4", "c", 400)))
        assertEquals(listOf("s2", "s3", "s4"), parse(submissions.changes(first.token, null).json).map { it["submissionId"] })
        assertEquals(listOf("s4"), parse(submissions.changes(delta.token, null).json).map { it["submissionId"] })
    }

    @Test
    @DisplayName("a token that this cannot build on is answered with everything")
    fun unknownTokenGetsEverything() {
        store("s1", "a", 100)
        val submissions = create()
        val token = submissions.changes(null, null).token
        for (bad in listOf("", "nonsense", "abc-a-0", token.substringBeforeLast('-') + "-999", token.substringBeforeLast('-') + "--1", token.substringBeforeLast('-') + "-x")) {
            val answer = submissions.changes(bad, null)
            assertTrue(answer.complete, "token '$bad'")
            assertEquals(1, parse(answer.json).size)
        }
        /* The token of another task. */
        val other = create()
        assertTrue(other.changes(token, null).complete)
    }

    @Test
    @DisplayName("reading everything again does not count as a change; a submission that is gone makes viewers start anew")
    fun fullReadAndRemoval() {
        for (states in listOf(false, true)) {
            synchronized(this.database) { this.database.clear() }
            this.fullReads.set(0)
            store("s1", "a", 100); store("s2", "b", 200)
            val submissions = create(reloadMs = 100L, states = states)
            val token = submissions.changes(null, null).token
            Thread.sleep(150)
            val again = submissions.changes(token, null)
            assertEquals(if (states) 1 else 2, this.fullReads.get())
            assertFalse(again.complete)
            assertEquals("[]", String(again.json))

            /* A submission that is gone: everything is read, and a viewer cannot build on what it has. */
            synchronized(this.database) { this.database.remove("xd-s1") }
            Thread.sleep(150)
            val after = submissions.changes(again.token, null)
            assertTrue(after.complete)
            assertEquals(listOf("s2"), parse(after.json).map { it["submissionId"] })
            assertEquals(if (states) 2 else 3, this.fullReads.get())
            assertTrue(submissions.ofTeam("a").isEmpty())
        }
    }

    @Test
    @DisplayName("somebody who must not know what others have submitted gets their own submissions as they are, all others without the answer")
    fun blinded() {
        store("s1", "a", 100, ApiVerdictStatus.CORRECT); store("s2", "b", 200, ApiVerdictStatus.WRONG); store("s3", "b", 300, text = "forty-two")
        val submissions = create()
        val list = submissions.listFor(setOf("a"))
        assertEquals(listOf("s1", "s2", "s3"), ids(list))
        assertNotNull(list[0].answers[0].answers[0].item)
        for (other in list.drop(1)) {
            val answer = other.answers[0].answers[0]
            assertNull(answer.item); assertNull(answer.text); assertNull(answer.start); assertNull(answer.end)
        }
        assertEquals(listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG, ApiVerdictStatus.INDETERMINATE), list.map { it.answers[0].status })
        assertEquals(listOf("team a", "team b", "team b"), list.map { it.teamName })

        /* The JSON says the same, and nothing of the answers of the others is in it. */
        val json = String(submissions.jsonFor(setOf("a")))
        assertEquals(1, Regex("video 1").findAll(json).count())
        assertFalse(json.contains("forty-two"))
        assertEquals(json, String(submissions.changes(null, setOf("a")).json))
        assertTrue(String(submissions.json()).contains("forty-two"))
        /* Without a team of one's own, everything is hidden. */
        assertFalse(String(submissions.jsonFor(emptySet())).contains("video 1"))
    }

    @Test
    @DisplayName("what was handed out for one user is nothing to build on for another one")
    fun tokensAreNotInterchangeable() {
        store("s1", "a", 100); store("s2", "b", 200)
        val submissions = create()
        val all = submissions.changes(null, null).token
        val forA = submissions.changes(null, setOf("a")).token
        val forB = submissions.changes(null, setOf("b")).token
        assertNotEquals(all, forA); assertNotEquals(forA, forB)
        assertFalse(submissions.changes(forA, setOf("a")).complete)
        /* The same viewer, once the task is over and everything may be seen: it gets everything. */
        assertTrue(submissions.changes(forA, null).complete)
        assertTrue(submissions.changes(forA, setOf("b")).complete)
        assertTrue(submissions.changes(all, setOf("a")).complete)
    }

    @Test
    @DisplayName("the JSON of the list is that of its elements, joined")
    fun json() {
        val empty = create()
        assertEquals("[]", String(empty.json()))
        store("s1", "a", 100); store("s2", "b", 200)
        val submissions = create()
        val parsed = parse(submissions.json())
        assertEquals(listOf("s1", "s2"), parsed.map { it["submissionId"] })
        assertEquals(100, (parsed[0]["timestamp"] as Number).toInt())
        assertEquals(String(submissions.json()), String(submissions.changes(null, null).json))
        assertEquals(com.fasterxml.jackson.module.kotlin.jacksonObjectMapper().writeValueAsString(submissions.list()), String(submissions.json()))
    }

    @Test
    @DisplayName("the submissions of the tasks of running evaluations are found by the ID of the task")
    fun registry() {
        val submissions = create()
        assertNull(TaskSubmissions.of("task1"))
        TaskSubmissions.register(submissions)
        assertSame(submissions, TaskSubmissions.of("task1"))
        TaskSubmissions.unregister("task1")
        assertNull(TaskSubmissions.of("task1"))
    }
}
