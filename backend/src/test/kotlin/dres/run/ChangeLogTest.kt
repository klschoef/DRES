package dres.run

import dev.dres.api.rest.handler.evaluation.admin.AdjustPropertiesHandler
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.api.rest.types.system.ApiChangeKind
import dev.dres.data.model.run.ApiRunProperties
import dev.dres.mgmt.admin.LoginLimit
import dev.dres.run.audit.ChangeLog
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** Tests for the change log of the administrators, and for what it says about the settings of an evaluation. */
class ChangeLogTest {

    private val t0 = 1_800_000_000_000L

    @BeforeEach
    fun before() = ChangeLog.configure(null)

    @AfterEach
    fun after() = ChangeLog.configure(null)

    private fun fill() {
        ChangeLog.template("admin", ApiChangeAction.CREATED, "template-1", "VBS 2027", "Template", now = t0)
        ChangeLog.template("admin", ApiChangeAction.ADDED, "template-1", "VBS 2027", "Task 'kisv-1'", "group 'KIS-V', type 'KIS-V', 300 s", t0 + 1000)
        ChangeLog.template("klaus", ApiChangeAction.MODIFIED, "template-1", "VBS 2027", "Task 'kisv-1'", "duration 300 s → 360 s", t0 + 2000)
        ChangeLog.evaluation("klaus", ApiChangeAction.CREATED, "evaluation-1", "VBS 2027 day 1", "Evaluation", "from template 'VBS 2027'", t0 + 3000)
        ChangeLog.evaluation("klaus", ApiChangeAction.STARTED, "evaluation-1", "VBS 2027 day 1", "Evaluation", now = t0 + 4000)
        ChangeLog.evaluation("admin", ApiChangeAction.STARTED, "evaluation-1", "VBS 2027 day 1", "Task 'kisv-1'", now = t0 + 5000)
        ChangeLog.evaluation(null, ApiChangeAction.STOPPED, "evaluation-1", "VBS 2027 day 1", "Task 'kisv-1'", "ended: its time is over", t0 + 6000)
        ChangeLog.template("admin", ApiChangeAction.DELETED, "template-2", "Old", "Template", "with 3 task(s) and 2 team(s)", t0 + 7000)
    }

    @Test
    @DisplayName("who has changed what and when: the latest first, each entry with a number of its own")
    fun entries() {
        fill()
        val log = ChangeLog.log(now = t0 + 9000)
        assertEquals(8, log.total)
        assertEquals(8, log.matching)
        assertEquals(t0 + 9000, log.now)
        assertEquals((8L downTo 1L).toList(), log.changes.map { it.id })
        val first = log.changes.last()
        assertEquals(ApiChangeKind.TEMPLATE, first.kind)
        assertEquals(ApiChangeAction.CREATED, first.action)
        assertEquals("admin", first.user)
        assertEquals("template-1", first.targetId)
        assertEquals("VBS 2027", first.target)
        assertEquals("Template", first.what)
        assertNull(first.details)
        assertEquals(t0, first.timestamp)
        /* What the server did by itself has no user. */
        val ended = log.changes[1]
        assertNull(ended.user)
        assertEquals(ApiChangeKind.EVALUATION, ended.kind)
        assertEquals(ApiChangeAction.STOPPED, ended.action)
        assertEquals("Task 'kisv-1'", ended.what)
        assertEquals("ended: its time is over", ended.details)
    }

    @Test
    @DisplayName("limit, kind and filter")
    fun limitKindFilter() {
        fill()
        var log = ChangeLog.log(limit = 3)
        assertEquals(listOf(8L, 7L, 6L), log.changes.map { it.id })
        assertEquals(8, log.matching)
        assertTrue(ChangeLog.log(limit = 0).changes.isEmpty())
        assertTrue(ChangeLog.log(limit = -5).changes.isEmpty())
        assertEquals(8, ChangeLog.log(limit = 1_000_000).changes.size)

        log = ChangeLog.log(kind = ApiChangeKind.TEMPLATE)
        assertEquals(listOf(8L, 3L, 2L, 1L), log.changes.map { it.id })
        assertEquals(4, log.matching)
        assertEquals(8, log.total)
        assertEquals(listOf(7L, 6L, 5L, 4L), ChangeLog.log(kind = ApiChangeKind.EVALUATION).changes.map { it.id })

        /* By user, by the name of the template or evaluation, by what was changed, by the details; the case does not matter. */
        assertEquals(listOf(5L, 4L, 3L), ChangeLog.log(filter = "KLAUS").changes.map { it.id })
        assertEquals(listOf(7L, 6L, 5L, 4L), ChangeLog.log(filter = "day 1").changes.map { it.id })
        assertEquals(listOf(7L, 6L, 3L, 2L), ChangeLog.log(filter = "task 'kisv-1'").changes.map { it.id })
        assertEquals(listOf(3L), ChangeLog.log(filter = "360 s").changes.map { it.id })
        assertEquals(listOf(8L), ChangeLog.log(filter = " deleted ").changes.map { it.id })
        assertEquals(listOf(3L), ChangeLog.log(filter = "klaus", kind = ApiChangeKind.TEMPLATE).changes.map { it.id })
        assertEquals(1, ChangeLog.log(filter = "klaus", kind = ApiChangeKind.TEMPLATE, limit = 0).matching)
        assertTrue(ChangeLog.log(filter = "nothing like this").changes.isEmpty())
        assertEquals(8, ChangeLog.log(filter = "   ").changes.size)
    }

    @Test
    @DisplayName("what does not belong into the log is left out: line breaks, and whatever is too long")
    fun cleaned() {
        ChangeLog.template("ad\nmin\u0007", ApiChangeAction.MODIFIED, "t", "Name\r\nwith a break", "Task '" + "x".repeat(500) + "'", "d".repeat(5000), t0)
        ChangeLog.evaluation("   ", ApiChangeAction.STARTED, null, null, "Evaluation", "   ", t0)
        val (second, first) = ChangeLog.log().changes
        assertEquals("ad min", first.user)
        assertEquals("Name  with a break", first.target)
        assertEquals(ChangeLog.MAX_NAME, first.what.length)
        assertTrue(first.what.endsWith("…"))
        assertEquals(ChangeLog.MAX_DETAILS, first.details!!.length)
        assertNull(second.user)
        assertNull(second.targetId)
        assertNull(second.target)
        assertNull(second.details)
    }

    @Test
    @DisplayName("the log is kept in a file and is there again after a restart; entries get the numbers that follow")
    fun file() {
        val folder = Files.createTempDirectory("dres-change-log")
        try {
            ChangeLog.configure(folder)
            fill()
            val before = ChangeLog.log(now = t0)
            ChangeLog.close()
            val lines = Files.readAllLines(folder.resolve("changes.jsonl"))
            assertEquals(8, lines.size)
            assertTrue(lines[0].contains("\"user\":\"admin\"") && lines[0].contains("\"what\":\"Template\""))
            /* What has its usual value is left out. */
            assertFalse(lines[6].contains("\"user\""))

            /* A line that was cut off (the server was stopped while writing) is skipped. */
            Files.writeString(folder.resolve("changes.jsonl"), Files.readString(folder.resolve("changes.jsonl")) + "{\"id\":9,\"timest")
            ChangeLog.configure(folder)
            assertEquals(before, ChangeLog.log(now = t0))
            ChangeLog.evaluation("admin", ApiChangeAction.STOPPED, "evaluation-1", "VBS 2027 day 1", "Evaluation", "terminated", t0 + 8000)
            assertEquals(9L, ChangeLog.log().changes.first().id)
            ChangeLog.close()
            ChangeLog.configure(folder)
            assertEquals(9, ChangeLog.log().total)
            assertEquals("terminated", ChangeLog.log().changes.first().details)
        } finally {
            ChangeLog.configure(null)
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test
    @DisplayName("only so many entries are kept, the latest ones")
    fun limits() {
        for (i in 1..ChangeLog.MAX_KEPT + 25) {
            ChangeLog.evaluation("admin", ApiChangeAction.SWITCHED, "e", "E", "Task '$i'", now = t0 + i)
        }
        val log = ChangeLog.log(limit = 2)
        assertEquals(ChangeLog.MAX_KEPT, log.total)
        assertEquals("Task '${ChangeLog.MAX_KEPT + 25}'", log.changes[0].what)
        assertEquals(1, ChangeLog.log(filter = "Task '26'").matching)
        assertEquals(0, ChangeLog.log(filter = "Task '25'").matching)
    }

    @Test
    @DisplayName("changes at the same moment from several threads: none is lost, each has its number")
    fun concurrent() {
        val threads = (0 until 8).map { t ->
            Thread { for (i in 0 until 250) ChangeLog.template("user$t", ApiChangeAction.MODIFIED, "t", "T", "Task '$t-$i'", now = t0) }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        val log = ChangeLog.log(limit = 5000)
        assertEquals(2000, log.total)
        assertEquals(2000, log.changes.map { it.id }.toSet().size)
        assertEquals((2000L downTo 1L).toList(), log.changes.map { it.id })
    }

    @Test
    @DisplayName("the settings of an evaluation: the log says which ones are different")
    fun settings() {
        val old = ApiRunProperties(true, false, false, 0, true, 100, true, 1)
        assertNull(AdjustPropertiesHandler.describe(old, old))
        assertNull(AdjustPropertiesHandler.describe(old, ApiRunProperties(true, false, false, 0, true, 100, true, 1)))
        assertEquals("logins per user: 1 → 2", AdjustPropertiesHandler.describe(old, old.copy(loginsPerUser = 2)))
        assertEquals("logins per user: 2 → unlimited", AdjustPropertiesHandler.describe(old.copy(loginsPerUser = 2), old.copy(loginsPerUser = 0)))
        assertEquals(
            "participants see the tasks in their own viewer: on → off; automatic rating of overlapping segments: 100 % → 90 %; winner animation: on → off",
            AdjustPropertiesHandler.describe(old, old.copy(participantCanSeeHints = false, judgementOverlap = 90, winnerAnimation = false))
        )
        assertEquals("participants can view: on → off; repeated tasks: off → on; submission previews: 0 → 5", AdjustPropertiesHandler.describe(old, old.copy(participantCanView = false, allowRepeatedTasks = true, limitSubmissionPreviews = 5)))
    }

    @Test
    @DisplayName("the number of logins per user: 1 to 99, or 0 for any number; what a client is told")
    fun logins() {
        assertTrue(listOf(null, 0, 1, 2, 3, 4, 99).all { ApiRunProperties.validLogins(it) })
        assertTrue(listOf(-1, 100, Int.MAX_VALUE, Int.MIN_VALUE).none { ApiRunProperties.validLogins(it) })
        /* As it is stored: any number is -1, since 0 is what an evaluation has for which it was never set. */
        assertEquals(listOf(-1, -1, 1, 4, 99, 99), listOf(0, -7, 1, 4, 99, 500).map { ApiRunProperties.storedLogins(it) })

        assertEquals("only the latest login of a user counts", LoginLimit.rule(1))
        assertEquals("only the latest 3 logins of a user count", LoginLimit.rule(3))
        assertEquals("You have been logged off, because this user has logged in again elsewhere. Only the latest login of a user counts.", LoginLimit.replaced(1).first)
        assertEquals("You have been logged off, because this user has logged in again elsewhere. Only the latest 2 logins of a user count.", LoginLimit.replaced(2).first)
        assertEquals("this login was ended by a later login of the same user", LoginLimit.replaced(4).second)
    }
}
