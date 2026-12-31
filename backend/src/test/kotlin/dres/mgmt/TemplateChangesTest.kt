package dres.mgmt

import dev.dres.api.rest.types.collection.time.ApiTemporalPoint
import dev.dres.api.rest.types.collection.time.ApiTemporalRange
import dev.dres.api.rest.types.collection.time.ApiTemporalUnit
import dev.dres.api.rest.types.system.ApiChangeAction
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

    private fun changes(old: ApiEvaluationTemplate, new: ApiEvaluationTemplate) = TemplateChanges.between(old, new) { this.names[it] }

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
}
