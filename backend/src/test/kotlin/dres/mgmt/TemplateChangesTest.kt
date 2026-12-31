package dres.mgmt

import dev.dres.api.rest.types.collection.time.ApiTemporalPoint
import dev.dres.api.rest.types.collection.time.ApiTemporalRange
import dev.dres.api.rest.types.collection.time.ApiTemporalUnit
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.api.rest.types.system.ApiChangeField
import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.api.rest.types.template.tasks.ApiHint
import dev.dres.api.rest.types.template.tasks.ApiHintType
import dev.dres.api.rest.types.template.tasks.ApiTarget
import dev.dres.api.rest.types.template.tasks.ApiTargetType
import dev.dres.api.rest.types.template.tasks.ApiTaskGroup
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.options.ApiHintOption
import dev.dres.api.rest.types.template.tasks.options.ApiScoreOption
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.tasks.options.ApiTargetOption
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.api.rest.types.template.team.ApiTeam
import dev.dres.api.rest.types.template.team.ApiTeamAggregatorType
import dev.dres.api.rest.types.template.team.ApiTeamGroup
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.mgmt.TemplateChanges
import dev.dres.mgmt.TemplateChanges.Change
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** Tests for what the change log says about two versions of an evaluation template. */
class TemplateChangesTest {

    private val kis = ApiTaskType(
        "KIS-V", 300, ApiTargetOption.SINGLE_MEDIA_SEGMENT, listOf(ApiHintOption.VIDEO_ITEM_SEGMENT),
        listOf(ApiSubmissionOption.TEMPORAL_SUBMISSION), listOf(ApiTaskOption.MAP_TO_SEGMENT), ApiScoreOption.KIS, mapOf("kis.maxPointsPerTask" to "1000")
    )
    private val avs = ApiTaskType(
        "AVS", 600, ApiTargetOption.JUDGEMENT, listOf(ApiHintOption.TEXT),
        listOf(ApiSubmissionOption.TEMPORAL_SUBMISSION, ApiSubmissionOption.LIMIT_TOTAL_PER_MEMBER), emptyList(), ApiScoreOption.AVS, mapOf("LIMIT_TOTAL_PER_MEMBER.limit" to "30")
    )

    private fun segment(from: Long, to: Long) = ApiTemporalRange(ApiTemporalPoint(from.toString(), ApiTemporalUnit.MILLISECONDS), ApiTemporalPoint(to.toString(), ApiTemporalUnit.MILLISECONDS))

    private fun task(id: String?, name: String, group: String = "KIS-V", type: String = "KIS-V", duration: Long? = 300, item: String = "item-1", text: String = "Find the red car.") = ApiTaskTemplate(
        id, name, group, type, duration, "collection-1",
        listOf(ApiTarget(ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE, item, segment(1000, 9000))),
        listOf(ApiHint(ApiHintType.TEXT, 0, null, text), ApiHint(ApiHintType.TEXT, 60, null, "$text It is night.")),
        null
    )

    private fun user(name: String) = ApiUser("id-$name", name, ApiRole.PARTICIPANT)

    private fun team(id: String?, name: String, vararg users: String, color: String = "#BF0000", logo: String? = null) = ApiTeam(id, name, color, users.map { user(it) }, logo)

    private fun template(
        name: String = "VBS 2027",
        description: String? = "The evaluation of VBS 2027",
        taskTypes: List<ApiTaskType> = listOf(kis, avs),
        taskGroups: List<ApiTaskGroup> = listOf(ApiTaskGroup(null, "KIS-V", "KIS-V"), ApiTaskGroup(null, "AVS", "AVS")),
        tasks: List<ApiTaskTemplate> = listOf(task("t1", "kisv-1"), task("t2", "kisv-2", item = "item-2"), task("t3", "avs-1", "AVS", "AVS", 600)),
        teams: List<ApiTeam> = listOf(team("team-a", "aurora", "aurora1", "aurora2"), team("team-b", "borealis", "borealis1", "borealis2", color = "#0000BF")),
        teamGroups: List<ApiTeamGroup> = emptyList(),
        judges: List<String> = listOf("id-judge1"),
        viewers: List<String> = emptyList()
    ) = ApiEvaluationTemplate("template-1", name, description, 1L, 2L, taskTypes, taskGroups, tasks, teams, teamGroups, judges, viewers)

    private val names = mapOf("id-judge1" to "judge1", "id-judge2" to "judge2", "id-viewer1" to "viewer1")

    /** The names of the media items and collections that the templates of these tests state as IDs. */
    private val items = mapOf("item-1" to "v_00101", "item-2" to "v_00202", "item-secret" to "v_09999")
    private val collections = mapOf("collection-1" to "V3C1", "collection-2" to "MVK")

    /** The changes as they are listed: what was done to what, and the line that says what of it is different. */
    private fun changes(old: ApiEvaluationTemplate, new: ApiEvaluationTemplate) = detailed(old, new).map { it.copy(fields = emptyList()) }

    /** The changes with their details. */
    private fun detailed(old: ApiEvaluationTemplate, new: ApiEvaluationTemplate) =
        TemplateChanges.between(old, new, userName = { this.names[it] }, itemName = { this.items[it] }, collectionName = { this.collections[it] })

    private fun changed(name: String, before: String?, after: String?) = ApiChangeField(name, before, after)

    @Test
    @DisplayName("a template that is saved as it is: nothing has changed")
    fun nothing() {
        assertTrue(changes(template(), template()).isEmpty())
        /* What the server sets (the times) and what does not matter (the case of a colour, a logo that is not sent along) is no change. */
        val again = template(teams = listOf(team("team-a", "aurora", "aurora2", "aurora1", color = "#bf0000"), team("team-b", "borealis", "borealis1", "borealis2", color = "#0000BF")))
        assertTrue(changes(template(), again.copy(modified = 99L, created = 98L)).isEmpty())
        assertTrue(changes(template(description = null), template(description = "")).isEmpty())
    }

    @Test
    @DisplayName("a task was added, another one deleted")
    fun addedAndDeleted() {
        val new = template(tasks = listOf(task("t1", "kisv-1"), task("t3", "avs-1", "AVS", "AVS", 600), task(null, "kisv-3", item = "item-3")))
        assertEquals(
            listOf(
                Change(ApiChangeAction.ADDED, "Task 'kisv-3'", "group 'KIS-V', type 'KIS-V', 300 s"),
                Change(ApiChangeAction.DELETED, "Task 'kisv-2'")
            ),
            changes(template(), new)
        )
        /* A task with an ID the template does not have is new as well; one without a duration says none. */
        assertEquals(listOf(Change(ApiChangeAction.ADDED, "Task 'endless'", "group 'AVS', type 'AVS'")), changes(template(), template(tasks = template().tasks + task("t9", "endless", "AVS", "AVS", null))))
    }

    @Test
    @DisplayName("a task was modified: it is said what of it is different, but not what its target and hints are")
    fun modifiedTask() {
        val tasks = template().tasks
        var result = changes(template(), template(tasks = listOf(tasks[0].copy(name = "kisv-one", duration = 360, comment = "checked"), tasks[1], tasks[2])))
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-1'", "name 'kisv-1' → 'kisv-one'; duration 300 s → 360 s; comment")), result)

        result = changes(template(), template(tasks = listOf(tasks[0], task("t2", "kisv-2", item = "item-secret", text = "Find the secret scene."), tasks[2])))
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-2'", "target; hints")), result)
        assertFalse(result.toString().contains("secret"))

        /* The same hints at other times: when they are shown is no secret, so it is said (the builder sets the end of a hint when a task is edited). */
        val timed = tasks[0].copy(duration = 360, hints = listOf(tasks[0].hints[0].copy(end = 300), tasks[0].hints[1].copy(start = 90)))
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-1'", "duration 300 s → 360 s; hint 1: end with the task → 300 s; hint 2: start 60 s → 90 s")),
            changes(template(), template(tasks = listOf(timed, tasks[1], tasks[2])))
        )
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-1'", "hint 1: end 300 s → with the task; hint 2: start 90 s → 60 s")),
            changes(template(tasks = listOf(timed.copy(duration = 300), tasks[1], tasks[2])), template())
        )
        /* What the builder sends differently without it being different: no type of the data, an empty text for none. */
        val sent = tasks[0].copy(hints = tasks[0].hints.map { it.copy(dataType = null, path = "") }, comment = "")
        val stored = tasks[0].copy(hints = tasks[0].hints.map { it.copy(dataType = "text/plain", path = null) }, comment = null)
        assertTrue(changes(template(tasks = listOf(stored, tasks[1], tasks[2])), template(tasks = listOf(sent, tasks[1], tasks[2]))).isEmpty())
        /* A start that is not stated is the start of the task. */
        assertTrue(changes(template(), template(tasks = listOf(tasks[0].copy(hints = listOf(tasks[0].hints[0].copy(start = null), tasks[0].hints[1])), tasks[1], tasks[2]))).isEmpty())
        /* Other hints, or another number of them: only that the hints are different. */
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-1'", "hints")), changes(template(), template(tasks = listOf(tasks[0].copy(hints = tasks[0].hints.take(1)), tasks[1], tasks[2]))))

        /* The same item, another segment: the target is different. */
        val moved = tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE, "item-1", segment(2000, 9000))))
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-1'", "target")), changes(template(), template(tasks = listOf(moved, tasks[1], tasks[2]))))

        result = changes(template(), template(tasks = listOf(tasks[0].copy(taskGroup = "AVS", taskType = "AVS", collectionId = "collection-2", duration = null), tasks[1], tasks[2])))
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Task 'kisv-1'", "group 'KIS-V' → 'AVS'; type 'KIS-V' → 'AVS'; duration 300 s → none; media collection")), result)
    }

    @Test
    @DisplayName("the order of the tasks was changed")
    fun reordered() {
        val tasks = template().tasks
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Tasks", "order changed")), changes(template(), template(tasks = listOf(tasks[2], tasks[0], tasks[1]))))
        /* A task that is added or deleted in between does not change the order of the others. */
        assertEquals(listOf(Change(ApiChangeAction.DELETED, "Task 'kisv-2'")), changes(template(), template(tasks = listOf(tasks[0], tasks[2]))))
        assertEquals(1, changes(template(), template(tasks = listOf(task(null, "first"), tasks[0], tasks[1], tasks[2]))).size)
    }

    @Test
    @DisplayName("task types and task groups: added, modified, deleted")
    fun typesAndGroups() {
        val qa = ApiTaskType("QA", 180, ApiTargetOption.TEXT, listOf(ApiHintOption.TEXT), listOf(ApiSubmissionOption.TEXTUAL_SUBMISSION), listOf(ApiTaskOption.HIDDEN_RESULTS), ApiScoreOption.KIS, emptyMap())
        var result = changes(template(), template(taskTypes = listOf(kis, avs, qa), taskGroups = template().taskGroups + ApiTaskGroup(null, "QA", "QA")))
        assertEquals(listOf(Change(ApiChangeAction.ADDED, "Task type 'QA'"), Change(ApiChangeAction.ADDED, "Task group 'QA'", "type 'QA'")), result)

        val limited = avs.copy(duration = 300, taskOptions = listOf(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER), configuration = mapOf("LIMIT_TOTAL_PER_MEMBER.limit" to "20", "avs.x" to "1"))
        result = changes(template(), template(taskTypes = listOf(kis, limited)))
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Task type 'AVS'", "duration 600 s → 300 s; task options none → IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER; configuration LIMIT_TOTAL_PER_MEMBER.limit 30 → 20, avs.x – → 1")),
            result
        )
        result = changes(template(), template(taskTypes = listOf(kis.copy(scoreOption = ApiScoreOption.LEGACY_AVS, targetOption = ApiTargetOption.SINGLE_MEDIA_ITEM), avs)))
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Task type 'KIS-V'", "target option SINGLE_MEDIA_SEGMENT → SINGLE_MEDIA_ITEM; scoring KIS → LEGACY_AVS")), result)

        result = changes(template(), template(taskTypes = listOf(kis), taskGroups = listOf(ApiTaskGroup(null, "KIS-V", "KIS-V")), tasks = template().tasks.take(2)))
        assertEquals(
            listOf(Change(ApiChangeAction.DELETED, "Task type 'AVS'"), Change(ApiChangeAction.DELETED, "Task group 'AVS'"), Change(ApiChangeAction.DELETED, "Task 'avs-1'")),
            result
        )
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Task group 'AVS'", "type 'AVS' → 'KIS-V'")),
            changes(template(), template(taskGroups = listOf(ApiTaskGroup(null, "KIS-V", "KIS-V"), ApiTaskGroup(null, "AVS", "KIS-V"))))
        )
    }

    @Test
    @DisplayName("teams: added with their users, modified (name, colour, users, logo), deleted")
    fun teams() {
        val teams = template().teams
        var result = changes(template(), template(teams = teams + team(null, "comet", "comet1", "comet2")))
        assertEquals(listOf(Change(ApiChangeAction.ADDED, "Team 'comet'", "users comet1, comet2")), result)
        assertEquals(listOf(Change(ApiChangeAction.ADDED, "Team 'empty'")), changes(template(), template(teams = teams + team(null, "empty"))))

        result = changes(template(), template(teams = listOf(team("team-a", "Aurora", "aurora1", "aurora3", color = "#00BF00", logo = "data:image/png;base64,AAAA"), teams[1])))
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Team 'aurora'", "name 'aurora' → 'Aurora'; colour #BF0000 → #00BF00; users added: aurora3; users removed: aurora2; logo")),
            result
        )
        /* The picture of a logo is not written into the log. */
        assertFalse(result.toString().contains("AAAA"))
        assertEquals(listOf(Change(ApiChangeAction.DELETED, "Team 'borealis'")), changes(template(), template(teams = teams.take(1))))
    }

    @Test
    @DisplayName("many changes of one kind are one entry that says how many and names the first ones")
    fun manyAtOnce() {
        val many = (1..50).map { team(null, "team%02d".format(it), "user${it}a", "user${it}b") }
        val result = changes(template(teams = emptyList()), template(teams = many))
        assertEquals(1, result.size)
        assertEquals(ApiChangeAction.ADDED, result[0].action)
        assertEquals("50 teams", result[0].what)
        assertEquals("'team01', 'team02', 'team03', 'team04', 'team05', 'team06', 'team07', 'team08' and 42 more", result[0].details)

        /* Up to eight, each has its entry. */
        assertEquals(8, changes(template(teams = emptyList()), template(teams = many.take(8))).size)
        assertEquals(listOf(Change(ApiChangeAction.DELETED, "9 teams", "'team01', 'team02', 'team03', 'team04', 'team05', 'team06', 'team07', 'team08' and 1 more")),
            changes(template(teams = many.take(9).mapIndexed { i, t -> t.copy(id = "id-$i") }), template(teams = emptyList())))
        /* A team with many users names the first ones. */
        val crowd = team(null, "crowd", *(1..12).map { "member%02d".format(it) }.toTypedArray())
        assertEquals("users member01, member02, member03, member04, member05, member06, member07, member08 and 4 more", changes(template(), template(teams = template().teams + crowd))[0].details)
    }

    @Test
    @DisplayName("the template itself, team groups, judges and viewers")
    fun theRest() {
        assertEquals(listOf(Change(ApiChangeAction.MODIFIED, "Template", "name 'VBS 2027' → 'VBS 2027 final'; description")), changes(template(), template(name = "VBS 2027 final", description = "Final")))

        val teams = template().teams
        val group = ApiTeamGroup("group-1", "north", teams, ApiTeamAggregatorType.MAX)
        assertEquals(listOf(Change(ApiChangeAction.ADDED, "Team group 'north'", "teams aurora, borealis")), changes(template(), template(teamGroups = listOf(group.copy(id = null)))))
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Team group 'north'", "name 'north' → 'south'; aggregation MAX → MEAN; teams removed: borealis")),
            changes(template(teamGroups = listOf(group)), template(teamGroups = listOf(ApiTeamGroup("group-1", "south", teams.take(1), ApiTeamAggregatorType.MEAN))))
        )
        assertEquals(listOf(Change(ApiChangeAction.DELETED, "Team group 'north'")), changes(template(teamGroups = listOf(group)), template()))

        /* Judges and viewers are stated as IDs and named by their user names; an ID nobody knows stays as it is. */
        assertEquals(
            listOf(Change(ApiChangeAction.MODIFIED, "Judges", "added: id-unknown, judge2; removed: judge1"), Change(ApiChangeAction.MODIFIED, "Viewers", "added: viewer1")),
            changes(template(), template(judges = listOf("id-judge2", "id-unknown"), viewers = listOf("id-viewer1")))
        )
    }

    @Test
    @DisplayName("several things at once come in the order of the template: itself, types, groups, tasks, teams, people")
    fun everythingAtOnce() {
        val tasks = template().tasks
        val result = changes(
            template(),
            template(name = "New", tasks = listOf(tasks[1], tasks[0].copy(duration = 200), task(null, "new-task")), teams = template().teams.take(1), judges = emptyList())
        )
        assertEquals(
            listOf("Template", "Task 'new-task'", "Task 'kisv-1'", "Task 'avs-1'", "Tasks", "Team 'borealis'", "Judges"),
            result.map { it.what }
        )
        assertEquals(
            listOf(ApiChangeAction.MODIFIED, ApiChangeAction.ADDED, ApiChangeAction.MODIFIED, ApiChangeAction.DELETED, ApiChangeAction.MODIFIED, ApiChangeAction.DELETED, ApiChangeAction.MODIFIED),
            result.map { it.action }
        )
    }

    @Test
    @DisplayName("the details of a modified task: what each thing that is different was before and what it is after")
    fun detailsOfModifiedTask() {
        val tasks = template().tasks
        var result = detailed(template(), template(tasks = listOf(tasks[0].copy(name = "kisv-one", duration = 360, comment = "checked"), tasks[1], tasks[2])))
        assertEquals(1, result.size)
        assertEquals(
            listOf(changed("Name", "kisv-1", "kisv-one"), changed("Duration", "300 s", "360 s"), changed("Comment", "none", "checked")),
            result[0].fields
        )

        /* Target and hints: the line of the entry only names them, the details say what they were and are. */
        result = detailed(template(), template(tasks = listOf(tasks[0], task("t2", "kisv-2", item = "item-secret", text = "Find the secret scene."), tasks[2])))
        assertEquals("target; hints", result[0].details)
        assertEquals(
            listOf(
                changed("Target", "Media item v_00202, 0:01.000 – 0:09.000", "Media item v_09999, 0:01.000 – 0:09.000"),
                changed("Hint 1", "Text “Find the red car.”\nshown from the start of the task until the task ends", "Text “Find the secret scene.”\nshown from the start of the task until the task ends"),
                changed("Hint 2", "Text “Find the red car. It is night.”\nshown from 60 s until the task ends", "Text “Find the secret scene. It is night.”\nshown from 60 s until the task ends")
            ),
            result[0].fields
        )

        /* Only the hint whose time is different is listed, with both times. */
        val timed = tasks[0].copy(hints = listOf(tasks[0].hints[0].copy(end = 300), tasks[0].hints[1]))
        assertEquals(
            listOf(changed("Hint 1", "Text “Find the red car.”\nshown from the start of the task until the task ends", "Text “Find the red car.”\nshown from the start of the task until 300 s")),
            detailed(template(), template(tasks = listOf(timed, tasks[1], tasks[2])))[0].fields
        )

        /* A hint that is gone has nothing after, one that is new nothing before. */
        assertEquals(
            listOf(changed("Hint 2", "Text “Find the red car. It is night.”\nshown from 60 s until the task ends", null)),
            detailed(template(), template(tasks = listOf(tasks[0].copy(hints = tasks[0].hints.take(1)), tasks[1], tasks[2])))[0].fields
        )
        assertEquals(
            listOf(changed("Hint 2", null, "Text “Find the red car. It is night.”\nshown from 60 s until the task ends")),
            detailed(template(tasks = listOf(tasks[0].copy(hints = tasks[0].hints.take(1)), tasks[1], tasks[2])), template())[0].fields
        )

        /* Group, type, no duration anymore, and the media collection by its name; a collection nobody knows stays an ID. */
        assertEquals(
            listOf(changed("Task group", "KIS-V", "AVS"), changed("Task type", "KIS-V", "AVS"), changed("Duration", "300 s", "none"), changed("Media collection", "V3C1", "MVK")),
            detailed(template(), template(tasks = listOf(tasks[0].copy(taskGroup = "AVS", taskType = "AVS", collectionId = "collection-2", duration = null), tasks[1], tasks[2])))[0].fields
        )
        assertEquals(
            listOf(changed("Media collection", "V3C1", "collection-9")),
            detailed(template(), template(tasks = listOf(tasks[0].copy(collectionId = "collection-9"), tasks[1], tasks[2])))[0].fields
        )
    }

    @Test
    @DisplayName("the details say what kinds of targets and hints are: items, segments, texts, judges, videos and images")
    fun detailsOfTargetsAndHints() {
        val tasks = template().tasks
        fun fields(task: ApiTaskTemplate) = detailed(template(), template(tasks = listOf(task, tasks[1], tasks[2])))[0].fields
        val was = "Media item v_00101, 0:01.000 – 0:09.000"

        assertEquals(listOf(changed("Target", was, "Decided by judges")), fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.JUDGEMENT)))))
        assertEquals(listOf(changed("Target", was, "Decided by judges, with a vote of the audience")), fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.JUDGEMENT_WITH_VOTE)))))
        assertEquals(listOf(changed("Target", was, "Text “a red car”")), fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.TEXT, "a red car")))))
        /* An item nobody knows stays an ID; one more target is numbered. */
        assertEquals(
            listOf(changed("Target 1", was, "Media item item-7"), changed("Target 2", null, "Media item v_00202, 1:05.500 – 2:00.000")),
            fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.MEDIA_ITEM, "item-7"), ApiTarget(ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE, "item-2", segment(65_500, 120_000)))))
        )
        /* Segments in other units. */
        val seconds = ApiTemporalRange(ApiTemporalPoint("2.5", ApiTemporalUnit.SECONDS), ApiTemporalPoint("70", ApiTemporalUnit.SECONDS))
        val frames = ApiTemporalRange(ApiTemporalPoint("25", ApiTemporalUnit.FRAME_NUMBER), ApiTemporalPoint("250", ApiTemporalUnit.FRAME_NUMBER))
        val timecode = ApiTemporalRange(ApiTemporalPoint("00:00:01:00", ApiTemporalUnit.TIMECODE), ApiTemporalPoint("00:00:09:00", ApiTemporalUnit.TIMECODE))
        assertEquals("Media item v_00101, 0:02.500 – 1:10.000", fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE, "item-1", seconds))))[0].after)
        assertEquals("Media item v_00101, frame 25 – frame 250", fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE, "item-1", frames))))[0].after)
        assertEquals("Media item v_00101, 00:00:01:00 – 00:00:09:00", fields(tasks[0].copy(targets = listOf(ApiTarget(ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE, "item-1", timecode))))[0].after)

        /* Hints: an external video with its segment, an external image, nothing. */
        val hints = listOf(
            ApiHint(ApiHintType.VIDEO, 0, 120, null, "clips/query.mp4", "video/mp4", null, segment(0, 20_000)),
            ApiHint(ApiHintType.IMAGE, 30, null, null, "images/query.png", "image/png"),
            ApiHint(ApiHintType.EMPTY, 90, 100)
        )
        assertEquals(
            listOf(
                "External video clips/query.mp4, 0:00.000 – 0:20.000\nshown from the start of the task until 120 s",
                "External image images/query.png\nshown from 30 s until the task ends",
                "Nothing\nshown from 90 s until 100 s"
            ),
            fields(tasks[0].copy(hints = hints)).map { it.after }
        )
    }

    @Test
    @DisplayName("the details of what was added and deleted: everything about it, after or before")
    fun detailsOfAddedAndDeleted() {
        val result = detailed(template(), template(tasks = listOf(task("t1", "kisv-1"), task("t3", "avs-1", "AVS", "AVS", 600), task(null, "kisv-3", item = "item-2"))))
        assertEquals(listOf(ApiChangeAction.ADDED, ApiChangeAction.DELETED), result.map { it.action })
        assertEquals(
            listOf(
                changed("Name", null, "kisv-3"), changed("Task group", null, "KIS-V"), changed("Task type", null, "KIS-V"), changed("Duration", null, "300 s"),
                changed("Media collection", null, "V3C1"), changed("Target", null, "Media item v_00202, 0:01.000 – 0:09.000"),
                changed("Hint 1", null, "Text “Find the red car.”\nshown from the start of the task until the task ends"),
                changed("Hint 2", null, "Text “Find the red car. It is night.”\nshown from 60 s until the task ends")
            ),
            result[0].fields
        )
        /* The deleted task has the same lines, with what it was. */
        assertEquals(listOf("Name", "Task group", "Task type", "Duration", "Media collection", "Target", "Hint 1", "Hint 2"), result[1].fields.map { it.name })
        assertTrue(result[1].fields.all { it.before != null && it.after == null })
        assertEquals("kisv-2", result[1].fields[0].before)

        /* A team: colour and users; a logo is only said to be there. */
        val teams = detailed(template(), template(teams = template().teams + team(null, "comet", "comet1", "comet2", color = "#00BF00", logo = "data:image/png;base64,AAAA")))
        assertEquals(listOf(changed("Colour", null, "#00BF00"), changed("Users", null, "comet1, comet2"), changed("Logo", null, "uploaded")), teams[0].fields)

        /* A task type: everything it is made of. */
        val types = detailed(template(taskTypes = listOf(kis)), template())
        assertEquals(
            listOf(
                changed("Duration", null, "600 s"), changed("Target option", null, "JUDGEMENT"), changed("Scoring", null, "AVS"), changed("Hint options", null, "TEXT"),
                changed("Submission options", null, "LIMIT_TOTAL_PER_MEMBER, TEMPORAL_SUBMISSION"), changed("Configuration", null, "LIMIT_TOTAL_PER_MEMBER.limit = 30")
            ),
            types[0].fields
        )
    }

    @Test
    @DisplayName("the details of task types, teams, team groups, people, the order of tasks and the template itself")
    fun detailsOfTheRest() {
        /* A task type: the options before and after, and each setting of the configuration that is different. */
        val limited = avs.copy(duration = 300, submissionOptions = listOf(ApiSubmissionOption.TEMPORAL_SUBMISSION), configuration = mapOf("LIMIT_TOTAL_PER_MEMBER.limit" to "20", "new" to "1"))
        assertEquals(
            listOf(
                changed("Duration", "600 s", "300 s"),
                changed("Submission options", "LIMIT_TOTAL_PER_MEMBER, TEMPORAL_SUBMISSION", "TEMPORAL_SUBMISSION"),
                changed("Configuration: LIMIT_TOTAL_PER_MEMBER.limit", "30", "20"),
                changed("Configuration: new", null, "1")
            ),
            detailed(template(), template(taskTypes = listOf(kis, limited)))[0].fields
        )

        /* A team: its name, colour and users before and after. */
        val teams = template().teams
        assertEquals(
            listOf(changed("Name", "aurora", "aurora borealis"), changed("Colour", "#BF0000", "#00BFBF"), changed("Users", "aurora1, aurora2", "aurora1, aurora3"), changed("Logo", "the logo before", "a new logo")),
            detailed(template(), template(teams = listOf(team("team-a", "aurora borealis", "aurora1", "aurora3", color = "#00BFBF", logo = "data:image/png;base64,BBBB"), teams[1])))[0].fields
        )

        val group = ApiTeamGroup("group-1", "north", teams, ApiTeamAggregatorType.MAX)
        assertEquals(
            listOf(changed("Name", "north", "south"), changed("Aggregation", "MAX", "MEAN"), changed("Teams", "aurora, borealis", "aurora")),
            detailed(template(teamGroups = listOf(group)), template(teamGroups = listOf(ApiTeamGroup("group-1", "south", teams.take(1), ApiTeamAggregatorType.MEAN))))[0].fields
        )

        /* Judges and viewers: everyone before and everyone after. */
        val people = detailed(template(), template(judges = listOf("id-judge2", "id-unknown"), viewers = listOf("id-viewer1")))
        assertEquals(listOf(changed("Judges", "judge1", "id-unknown, judge2")), people[0].fields)
        assertEquals(listOf(changed("Viewers", "none", "viewer1")), people[1].fields)

        /* The order of the tasks, numbered. */
        val tasks = template().tasks
        assertEquals(
            listOf(changed("Order of the tasks", "1. kisv-1\n2. kisv-2\n3. avs-1", "1. avs-1\n2. kisv-1\n3. kisv-2")),
            detailed(template(), template(tasks = listOf(tasks[2], tasks[0], tasks[1])))[0].fields
        )

        /* The template itself: the description as it was and is (the line of the entry only says that it is different). */
        assertEquals(
            listOf(changed("Name", "VBS 2027", "VBS 2027 final"), changed("Description", "The evaluation of VBS 2027", "Final")),
            detailed(template(), template(name = "VBS 2027 final", description = "Final"))[0].fields
        )
        assertEquals(listOf(changed("Description", "The evaluation of VBS 2027", "none")), detailed(template(), template(description = null))[0].fields)
    }

    @Test
    @DisplayName("many changes of one kind in one entry: its details have a line for each of them")
    fun detailsOfMany() {
        val many = (1..50).map { team(null, "team%02d".format(it), "user${it}a", "user${it}b", color = "#0000%02d".format(it)) }
        val added = detailed(template(teams = emptyList()), template(teams = many))
        assertEquals(1, added.size)
        assertEquals(50, added[0].fields.size)
        assertEquals(changed("Team 'team01'", null, "Colour: #000001\nUsers: user1a, user1b"), added[0].fields[0])
        assertEquals(changed("Team 'team50'", null, "Colour: #000050\nUsers: user50a, user50b"), added[0].fields[49])

        val deleted = detailed(template(teams = many.mapIndexed { i, t -> t.copy(id = "id-$i") }), template(teams = emptyList()))
        assertEquals(changed("Team 'team01'", "Colour: #000001\nUsers: user1a, user1b", null), deleted[0].fields[0])

        /* Many tasks that were modified: what is different about each, before and after. */
        val tasks = (1..12).map { task("t$it", "task%02d".format(it)) }
        val modified = detailed(template(tasks = tasks), template(tasks = tasks.map { it.copy(duration = 200, comment = "x") }))
        assertEquals(1, modified.size)
        assertEquals("12 tasks", modified[0].what)
        assertEquals(12, modified[0].fields.size)
        assertEquals(changed("Task 'task01'", "Duration: 300 s\nComment: none", "Duration: 200 s\nComment: x"), modified[0].fields[0])
    }

    @Test
    @DisplayName("every change has details, and the line of an entry still never says what a target or a hint is")
    fun detailsEverywhere() {
        val tasks = template().tasks
        val result = detailed(
            template(),
            template(
                name = "New", taskTypes = listOf(kis.copy(duration = 200)), taskGroups = listOf(ApiTaskGroup(null, "KIS-V", "KIS-V"), ApiTaskGroup(null, "QA", "KIS-V")),
                tasks = listOf(tasks[1], task("t1", "kisv-1", item = "item-secret", text = "Find the secret scene."), task(null, "new-task", text = "Another secret.")),
                teams = template().teams.take(1) + team(null, "comet", "comet1"), judges = emptyList(), viewers = listOf("id-viewer1")
            )
        )
        assertTrue(result.size >= 10)
        result.forEach { change ->
            assertTrue(change.fields.isNotEmpty(), "no details for ${change.what}")
            assertFalse("${change.what} ${change.details}".contains("secret", ignoreCase = true), "the line of ${change.what} says a secret")
            assertFalse("${change.what} ${change.details}".contains("v_0"), "the line of ${change.what} names a target")
        }
        /* The details do say them: they are for the administrator who opens an entry. */
        assertTrue(result.flatMap { it.fields }.any { it.after?.contains("Find the secret scene.") == true })
        assertTrue(result.flatMap { it.fields }.any { it.after?.contains("v_09999") == true })
    }

    @Test
    @DisplayName("the overview of a template, for an entry that says it was created, copied, imported or deleted")
    fun overview() {
        val group = ApiTeamGroup("group-1", "north", template().teams, ApiTeamAggregatorType.MAX)
        val fields = TemplateChanges.overview(template(teamGroups = listOf(group), viewers = listOf("id-viewer1")), { this.names[it] })
        assertEquals(
            listOf(
                changed("Name", null, "VBS 2027"),
                changed("Description", null, "The evaluation of VBS 2027"),
                changed("Task types", null, "2: KIS-V, AVS"),
                changed("Task groups", null, "2: KIS-V (KIS-V), AVS (AVS)"),
                changed("Tasks", null, "3: kisv-1 (KIS-V, 300 s), kisv-2 (KIS-V, 300 s), avs-1 (AVS, 600 s)"),
                changed("Teams", null, "2: aurora: aurora1, aurora2, borealis: borealis1, borealis2"),
                changed("Team groups", null, "1: north"),
                changed("Judges", null, "1: judge1"),
                changed("Viewers", null, "1: viewer1")
            ),
            fields
        )
        /* The overview of a task says its group and duration, not its target or hints. */
        assertFalse(fields.toString().contains("red car"))
        assertFalse(fields.toString().contains("item-1"))

        /* A deleted template: what was there. An empty one: only what it has. */
        val deleted = TemplateChanges.overview(template(), { this.names[it] }, deleted = true)
        assertTrue(deleted.all { it.before != null && it.after == null })
        assertEquals(
            listOf(changed("Name", null, "Empty")),
            TemplateChanges.overview(ApiEvaluationTemplate("template-2", "Empty", null, 1L, 2L, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
        )
    }
}
