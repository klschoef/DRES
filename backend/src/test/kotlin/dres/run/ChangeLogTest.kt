package dres.run

import dev.dres.api.rest.handler.evaluation.admin.AdjustPropertiesHandler
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.api.rest.types.system.ApiChangeField
import dev.dres.api.rest.types.system.ApiChangeKind
import dev.dres.data.model.run.ApiRunProperties
import dev.dres.mgmt.EvaluationChanges
import dev.dres.mgmt.admin.LoginLimit
import dev.dres.run.audit.ChangeLog
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

    private val duration = listOf(ApiChangeField("Duration", "300 s", "360 s"), ApiChangeField("Target", "Media item v_00101, 0:01.000 – 0:09.000", "Media item v_09999, 0:01.000 – 0:09.000"))

    @Test
    @DisplayName("the details of a change are kept with its entry and handed out for that entry only, not with the list")
    fun details() {
        ChangeLog.template("admin", ApiChangeAction.MODIFIED, "template-1", "VBS 2027", "Task 'kisv-1'", "duration 300 s → 360 s; target", t0, duration)
        ChangeLog.evaluation("admin", ApiChangeAction.STARTED, "evaluation-1", "VBS 2027 day 1", "Evaluation", now = t0 + 1000)
        ChangeLog.evaluation(null, ApiChangeAction.STOPPED, "evaluation-1", "VBS 2027 day 1", "Task 'kisv-1'", "ended: its time is over", t0 + 2000, listOf(ApiChangeField("Task", value = "kisv-1")))

        val log = ChangeLog.log(now = t0)
        assertEquals(listOf(true, false, true), log.changes.map { it.detailed })
        /* The list says that there are details, not what they are: no target of a task is in it. */
        val listed = Json.encodeToString(log)
        assertFalse(listed.contains("v_09999"))
        assertFalse(listed.contains("fields"))
        assertTrue(listed.contains("\"detailed\":true"))

        val first = ChangeLog.details(1L)!!
        assertEquals(log.changes[2], first.change)
        assertEquals(duration, first.fields)
        assertEquals(emptyList<ApiChangeField>(), ChangeLog.details(2L)!!.fields)
        assertEquals(listOf(ApiChangeField("Task", value = "kisv-1")), ChangeLog.details(3L)!!.fields)
        assertEquals("ended: its time is over", ChangeLog.details(3L)!!.change.details)
        /* An entry the log does not have. */
        assertNull(ChangeLog.details(4L))
        assertNull(ChangeLog.details(0L))
        assertNull(ChangeLog.details(-5L))
        assertNull(ChangeLog.details(Long.MAX_VALUE))
    }

    @Test
    @DisplayName("an entry is found by its number among many, also when the first ones are not kept anymore")
    fun detailsAmongMany() {
        for (i in 1..ChangeLog.MAX_KEPT + 40) {
            ChangeLog.template("admin", ApiChangeAction.MODIFIED, "template-1", "VBS 2027", "Task '$i'", null, t0 + i, listOf(ApiChangeField("Number", value = i.toString())))
        }
        assertNull(ChangeLog.details(1L))
        assertNull(ChangeLog.details(40L))
        for (id in listOf(41L, 42L, 5000L, ChangeLog.MAX_KEPT + 39L, ChangeLog.MAX_KEPT + 40L)) {
            val found = ChangeLog.details(id)
            assertNotNull(found)
            assertEquals(id, found!!.change.id)
            assertEquals(id.toString(), found.fields[0].value)
        }
        assertNull(ChangeLog.details(ChangeLog.MAX_KEPT + 41L))
    }

    @Test
    @DisplayName("the details are in the file and are there again after a restart; entries from before there were details have none")
    fun detailsInFile() {
        val folder = Files.createTempDirectory("dres-change-details")
        try {
            /* A file as an earlier version has written it. */
            Files.writeString(
                folder.resolve("changes.jsonl"),
                "{\"id\":1,\"timestamp\":$t0,\"kind\":\"TEMPLATE\",\"action\":\"MODIFIED\",\"user\":\"admin\",\"targetId\":\"template-1\",\"target\":\"VBS 2027\",\"what\":\"Task 'kisv-1'\",\"details\":\"target; hints\"}\n"
            )
            ChangeLog.configure(folder)
            assertEquals(1, ChangeLog.log().total)
            assertFalse(ChangeLog.log().changes[0].detailed)
            assertEquals(emptyList<ApiChangeField>(), ChangeLog.details(1L)!!.fields)
            assertEquals("target; hints", ChangeLog.details(1L)!!.change.details)

            ChangeLog.template("admin", ApiChangeAction.MODIFIED, "template-1", "VBS 2027", "Task 'kisv-1'", "duration 300 s → 360 s; target", t0 + 1000, duration)
            ChangeLog.evaluation("admin", ApiChangeAction.STARTED, "evaluation-1", "VBS 2027 day 1", "Evaluation", now = t0 + 2000)
            val before = ChangeLog.log(now = t0)
            ChangeLog.close()

            val lines = Files.readAllLines(folder.resolve("changes.jsonl"))
            assertEquals(3, lines.size)
            assertTrue(lines[1].contains("\"detailed\":true"))
            assertTrue(lines[1].contains("\"fields\":[{\"name\":\"Duration\",\"before\":\"300 s\",\"after\":\"360 s\"}"))
            /* An entry without details is written as it always was. */
            assertFalse(lines[2].contains("fields"))
            assertFalse(lines[2].contains("detailed"))

            ChangeLog.configure(folder)
            assertEquals(before, ChangeLog.log(now = t0))
            assertEquals(duration, ChangeLog.details(2L)!!.fields)
            assertEquals(emptyList<ApiChangeField>(), ChangeLog.details(3L)!!.fields)

            /* A line that says it has details but has none (or the other way round) is taken by what it has. */
            ChangeLog.close()
            Files.writeString(
                folder.resolve("changes.jsonl"),
                Files.readString(folder.resolve("changes.jsonl")) +
                    "{\"id\":4,\"timestamp\":$t0,\"kind\":\"EVALUATION\",\"action\":\"STARTED\",\"what\":\"Evaluation\",\"detailed\":true}\n" +
                    "{\"id\":5,\"timestamp\":$t0,\"kind\":\"EVALUATION\",\"action\":\"STOPPED\",\"what\":\"Evaluation\",\"fields\":[{\"name\":\"Tasks\",\"value\":\"3\"}]}\n" +
                    /* A line whose details are no list is skipped like any line that cannot be read; so is one with a number that was there before. */
                    "{\"id\":6,\"timestamp\":$t0,\"kind\":\"EVALUATION\",\"action\":\"STOPPED\",\"what\":\"Evaluation\",\"fields\":\"none\"}\n" +
                    "{\"id\":2,\"timestamp\":$t0,\"kind\":\"EVALUATION\",\"action\":\"STOPPED\",\"what\":\"Again\"}\n"
            )
            ChangeLog.configure(folder)
            assertEquals(listOf(5L, 4L, 3L, 2L, 1L), ChangeLog.log().changes.map { it.id })
            assertFalse(ChangeLog.details(4L)!!.change.detailed)
            assertTrue(ChangeLog.details(5L)!!.change.detailed)
            assertEquals(listOf(ApiChangeField("Tasks", value = "3")), ChangeLog.details(5L)!!.fields)
            assertEquals("Task 'kisv-1'", ChangeLog.details(2L)!!.change.what)
            /* The next entry gets the number that follows. */
            ChangeLog.evaluation("admin", ApiChangeAction.STOPPED, "evaluation-1", "VBS 2027 day 1", "Evaluation", "terminated", t0 + 3000)
            assertEquals(6L, ChangeLog.log().changes.first().id)
        } finally {
            ChangeLog.configure(null)
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test
    @DisplayName("a file that is full is started anew and the one before is kept: after a restart the details of both are there")
    fun detailsInTwoFiles() {
        val folder = Files.createTempDirectory("dres-change-rotation")
        try {
            ChangeLog.configure(folder)
            ChangeLog.maxFileBytes = 4000L
            for (i in 1..60) {
                ChangeLog.template("admin", ApiChangeAction.MODIFIED, "template-1", "VBS 2027", "Task '$i'", "duration", t0 + i, listOf(ApiChangeField("Duration", "$i s", "${i + 1} s")))
            }
            ChangeLog.close()
            assertTrue(Files.exists(folder.resolve("changes.1.jsonl")))
            assertTrue(Files.size(folder.resolve("changes.jsonl")) <= 4400L)
            ChangeLog.configure(folder)
            val kept = ChangeLog.log().changes
            assertTrue(kept.size in 20..60, "kept ${kept.size}")
            assertEquals(60L, kept.first().id)
            /* The entries of both files are there, in the order of their numbers. */
            assertEquals(kept.map { it.id }.sortedDescending(), kept.map { it.id })
            assertEquals(kept.size, kept.map { it.id }.toSet().size)
            for (change in listOf(kept.first(), kept.last())) {
                assertEquals(listOf(ApiChangeField("Duration", "${change.id} s", "${change.id + 1} s")), ChangeLog.details(change.id)!!.fields)
            }
        } finally {
            ChangeLog.maxFileBytes = ChangeLog.MAX_FILE_BYTES
            ChangeLog.configure(null)
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test
    @DisplayName("the details are kept clean and within limits: long values are shortened, too many lines are left out and it says so")
    fun detailsWithinLimits() {
        ChangeLog.template(
            "admin", ApiChangeAction.MODIFIED, "t", "T", "Task 'x'", null, t0,
            listOf(
                ApiChangeField("Description", "one\r\ntwo\u0007\nthree  ", "x".repeat(ChangeLog.MAX_VALUE + 500)),
                ApiChangeField("   ", "a", "b"),
                ApiChangeField("Nothing", "  ", null, "\n"),
                ApiChangeField("n".repeat(500) + "\nname", value = "kept")
            )
        )
        val fields = ChangeLog.details(1L)!!.fields
        assertEquals(2, fields.size)
        /* Line breaks stay (a description can have several lines), other control characters do not. */
        assertEquals("one\ntwo \nthree", fields[0].before)
        assertEquals(ChangeLog.MAX_VALUE, fields[0].after!!.length)
        assertTrue(fields[0].after!!.endsWith("…"))
        assertEquals(ChangeLog.MAX_NAME, fields[1].name.length)
        assertFalse(fields[1].name.contains("\n"))

        /* More lines than are kept. */
        ChangeLog.template("admin", ApiChangeAction.ADDED, "t", "T", "900 teams", null, t0, (1..900).map { ApiChangeField("Team $it", after = "Users: user$it") })
        val many = ChangeLog.details(2L)!!.fields
        assertEquals(ChangeLog.MAX_FIELDS, many.size)
        assertEquals(ApiChangeField("Team 249", after = "Users: user249"), many[ChangeLog.MAX_FIELDS - 2])
        assertEquals(ApiChangeField("…", value = "651 further line(s) are not kept."), many.last())

        /* Lines that are long together. */
        ChangeLog.template("admin", ApiChangeAction.ADDED, "t", "T", "100 tasks", null, t0, (1..100).map { ApiChangeField("Task $it", after = "y".repeat(3000)) })
        val long = ChangeLog.details(3L)!!.fields
        assertTrue(long.size in 15..25, "kept ${long.size}")
        assertTrue(long.dropLast(1).sumOf { it.name.length + it.after!!.length } <= ChangeLog.MAX_FIELD_CHARS)
        assertEquals("${100 - (long.size - 1)} further line(s) are not kept.", long.last().value)

        /* An entry whose details are all empty has none. */
        ChangeLog.template("admin", ApiChangeAction.ADDED, "t", "T", "Task 'y'", null, t0, listOf(ApiChangeField("Comment", "", " ")))
        assertFalse(ChangeLog.log().changes.first().detailed)
        assertEquals(emptyList<ApiChangeField>(), ChangeLog.details(4L)!!.fields)
    }

    @Test
    @DisplayName("the details of all entries together stay within a limit: beyond it, the earliest entries give up theirs")
    fun detailsWithinMemory() {
        val folder = Files.createTempDirectory("dres-change-memory")
        try {
            ChangeLog.configure(folder)
            ChangeLog.maxDetailChars = 1000L
            /* Each entry has details of 108 characters ("Description" and a text of 97). */
            fun text(i: Int) = "%03d".format(i) + "x".repeat(94)
            for (i in 1..30) {
                ChangeLog.template("admin", ApiChangeAction.MODIFIED, "t", "T", "Task '$i'", null, t0 + i, listOf(ApiChangeField("Description", after = text(i))))
                /* An entry without details in between changes nothing. */
                if (i % 10 == 0) ChangeLog.evaluation("admin", ApiChangeAction.STARTED, "e", "E", "Evaluation", now = t0 + i)
            }
            val log = ChangeLog.log()
            assertEquals(33, log.total)
            /* The latest nine have their details (9 × 108 ≤ 1000), the ones before have given them up; all entries are still there. */
            val detailed = log.changes.filter { it.detailed }
            assertEquals((22..30).map { "Task '$it'" }.reversed(), detailed.map { it.what })
            assertEquals(listOf(ApiChangeField("Description", after = text(30))), ChangeLog.details(detailed.first().id)!!.fields)
            assertEquals(listOf(ApiChangeField("Description", after = text(22))), ChangeLog.details(detailed.last().id)!!.fields)
            val first = ChangeLog.details(1L)!!
            assertEquals("Task '1'", first.change.what)
            assertFalse(first.change.detailed)
            assertEquals(emptyList<ApiChangeField>(), first.fields)

            /* An entry whose details alone are beyond the limit keeps them as long as it is the latest. */
            ChangeLog.template("admin", ApiChangeAction.MODIFIED, "t", "T", "Task 'large'", null, t0 + 100, listOf(ApiChangeField("Description", after = "y".repeat(3000))))
            assertEquals(listOf("Task 'large'"), ChangeLog.log().changes.filter { it.detailed }.map { it.what })
            assertEquals(3000, ChangeLog.details(ChangeLog.log().changes.first().id)!!.fields[0].after!!.length)
            ChangeLog.template("admin", ApiChangeAction.MODIFIED, "t", "T", "Task 'small'", null, t0 + 101, listOf(ApiChangeField("Duration", "1 s", "2 s")))
            assertEquals(listOf("Task 'small'"), ChangeLog.log().changes.filter { it.detailed }.map { it.what })

            /* The file has them all: with the usual limit, they are there again after a restart. */
            ChangeLog.maxDetailChars = ChangeLog.MAX_DETAIL_CHARS
            ChangeLog.configure(folder)
            assertEquals(32, ChangeLog.log().changes.count { it.detailed })
            assertEquals(listOf(ApiChangeField("Description", after = text(1))), ChangeLog.details(1L)!!.fields)
            /* And with a small limit, the latest ones only. */
            ChangeLog.maxDetailChars = 500L
            ChangeLog.configure(folder)
            assertEquals(listOf("Task 'small'"), ChangeLog.log().changes.filter { it.detailed }.map { it.what })
            assertEquals(35, ChangeLog.log().total)
        } finally {
            ChangeLog.maxDetailChars = ChangeLog.MAX_DETAIL_CHARS
            ChangeLog.configure(null)
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test
    @DisplayName("the limit holds while entries beyond the number that is kept are dropped")
    fun detailsWithinMemoryAmongMany() {
        try {
            ChangeLog.maxDetailChars = 2000L
            for (i in 1..ChangeLog.MAX_KEPT + 300) {
                ChangeLog.template("admin", ApiChangeAction.MODIFIED, "t", "T", "Task '$i'", null, t0 + i, listOf(ApiChangeField("Number", value = "%04d".format(i % 10000))))
            }
            /* Ten characters each: the latest 200 have their details. */
            val log = ChangeLog.log(limit = ChangeLog.MAX_LIMIT)
            assertEquals(ChangeLog.MAX_KEPT, log.total)
            assertEquals(200, log.changes.count { it.detailed })
            assertTrue(log.changes.take(200).all { it.detailed })
            assertEquals(emptyList<ApiChangeField>(), ChangeLog.details(log.changes[200].id)!!.fields)
            assertEquals(1, ChangeLog.details(log.changes[199].id)!!.fields.size)
            assertNull(ChangeLog.details(300L))
            assertNotNull(ChangeLog.details(301L))
        } finally {
            ChangeLog.maxDetailChars = ChangeLog.MAX_DETAIL_CHARS
        }
    }

    @Test
    @DisplayName("putting the details together: nothing for what is not there, and an error leaves what was there by then")
    fun fieldsBuilder() {
        val fields = ChangeLog.fields {
            fact("Task", "kisv-1")
            fact("Submissions", 12)
            fact("Comment", null)
            fact("Empty", "  ")
            change("Duration", "300 s", "360 s")
            change("Hint 2", null, "Text “x”")
            change("Hint 3", "Text “y”", null)
            change("Nothing", null, " ")
            all(listOf(ApiChangeField("Position", value = "3 of 12")))
        }
        assertEquals(
            listOf(
                ApiChangeField("Task", value = "kisv-1"), ApiChangeField("Submissions", value = "12"), ApiChangeField("Duration", "300 s", "360 s"),
                ApiChangeField("Hint 2", after = "Text “x”"), ApiChangeField("Hint 3", before = "Text “y”"), ApiChangeField("Position", value = "3 of 12")
            ),
            fields
        )
        val broken = ChangeLog.fields {
            fact("Task", "kisv-1")
            throw IllegalStateException("no task is running")
        }
        assertEquals(listOf(ApiChangeField("Task", value = "kisv-1")), broken)
    }

    @Test
    @DisplayName("the details of changes of an evaluation: its settings, verdicts, answers and spans of time")
    fun evaluationDetails() {
        val old = ApiRunProperties(true, false, false, 0, true, 100, true, 1)
        assertEquals(emptyList<ApiChangeField>(), EvaluationChanges.settings(old, old))
        assertEquals(
            listOf(
                ApiChangeField("Participants see the tasks in their own viewer", "on", "off"),
                ApiChangeField("Automatic rating of overlapping segments", "100 %", "90 %"),
                ApiChangeField("Logins per user", "1", "unlimited")
            ),
            EvaluationChanges.settings(old, old.copy(participantCanSeeHints = false, judgementOverlap = 90, loginsPerUser = 0))
        )
        /* What is not set has its usual value: that is no change. */
        assertEquals(emptyList<ApiChangeField>(), EvaluationChanges.settings(old.copy(judgementOverlap = null, winnerAnimation = null), old))
        /* All settings of an evaluation, e.g., when it is created. */
        assertEquals(
            listOf(
                "Participants can view" to "on", "Participants see the tasks in their own viewer" to "on", "Repeated tasks" to "off", "Shuffled tasks" to "off",
                "Submission previews" to "0", "Automatic rating of overlapping segments" to "100 %", "Winner animation" to "on", "Logins per user" to "1"
            ),
            EvaluationChanges.settings(old).map { it.name to it.value }
        )
        /* Every setting the line of a change can name is among the details. */
        val everything = ApiRunProperties(false, true, true, 5, false, 90, false, 3)
        assertEquals(8, EvaluationChanges.settings(old, everything).size)
        assertEquals(AdjustPropertiesHandler.describe(old, everything)!!.split("; ").size, EvaluationChanges.settings(old, everything).size)

        assertEquals(listOf("Correct", "Wrong", "Undecided", "Waiting for a verdict", "Waiting for a verdict"),
            listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG, ApiVerdictStatus.UNDECIDABLE, ApiVerdictStatus.INDETERMINATE, null).map { EvaluationChanges.verdict(it) })

        assertEquals("v_00200 · 0:01.000 – 1:07.250", EvaluationChanges.answer("v_00200", 1000, 67_250, null))
        assertEquals("“a red car”", EvaluationChanges.answer(null, null, null, "a red car"))
        assertEquals("v_00200", EvaluationChanges.answer("v_00200", null, null, " "))
        assertEquals("nothing", EvaluationChanges.answer(null, null, null, null))

        assertEquals(listOf("0 s", "59 s", "1 min 0 s", "2 min 5 s", "0 s"), listOf(0L, 59_999L, 60_000L, 125_000L, -5L).map { EvaluationChanges.span(it) })
    }
}
