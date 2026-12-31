package dev.dres.mgmt

import dev.dres.api.rest.types.collection.time.ApiTemporalRange
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.api.rest.types.template.tasks.ApiHint
import dev.dres.api.rest.types.template.tasks.ApiTarget
import dev.dres.api.rest.types.template.tasks.ApiTaskGroup
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.team.ApiTeam
import dev.dres.api.rest.types.template.team.ApiTeamGroup
import dev.dres.api.rest.types.users.ApiUser

/**
 * Says what has changed between two versions of an evaluation template, for the change log: which tasks, task types,
 * task groups, teams and team groups were added, modified or deleted, and what else is different (name, description,
 * order of the tasks, judges, viewers).
 *
 * Of a task that was modified, it is said what of it is different. The targets and hints of tasks are only named
 * ("target", "hints"), never written out: the log is no place for the solutions of tasks.
 *
 * @version 1.0.0
 */
object TemplateChanges {

    /** One change, as it is noted in the change log. */
    data class Change(val action: ApiChangeAction, val what: String, val details: String? = null)

    /** More changes of one kind than this (e.g., teams that were added) are noted as one entry that names the first ones. */
    const val MAX_SINGLE = 8

    /**
     * Compares two versions of a template.
     *
     * @param old The template as it was.
     * @param new The template as it is to be.
     * @param userName Returns the name of a user for an ID (for judges and viewers, which are stated as IDs).
     * @return The changes; empty, if nothing is different.
     */
    fun between(old: ApiEvaluationTemplate, new: ApiEvaluationTemplate, userName: (String) -> String? = { null }): List<Change> {
        val changes = ArrayList<Change>()

        /* The template itself. */
        val own = ArrayList<String>()
        if (old.name != new.name) own.add("name '${old.name}' → '${new.name}'")
        if ((old.description ?: "") != (new.description ?: "")) own.add("description")
        if (own.isNotEmpty()) changes.add(Change(ApiChangeAction.MODIFIED, "Template", own.joinToString("; ")))

        /* Task types and task groups are known by their names. */
        changes.addAll(compare("Task type", "task types", old.taskTypes, new.taskTypes, { it.name }, { it.name }, { null }, ::differences))
        changes.addAll(compare("Task group", "task groups", old.taskGroups, new.taskGroups, { it.name }, { it.name }, { "type '${it.type}'" }, ::differences))

        /* Tasks are known by their IDs; a task without one is new. */
        changes.addAll(compare("Task", "tasks", old.tasks, new.tasks, { it.id }, { it.name }, { "group '${it.taskGroup}', type '${it.taskType}'${it.duration?.let { d -> ", $d s" } ?: ""}" }, ::differences))
        val before = old.tasks.mapNotNull { it.id }
        val after = new.tasks.mapNotNull { it.id }
        if (before.filter { it in after } != after.filter { it in before }) {
            changes.add(Change(ApiChangeAction.MODIFIED, "Tasks", "order changed"))
        }

        /* Teams and team groups, likewise. */
        changes.addAll(compare("Team", "teams", old.teams, new.teams, { it.id }, { it.name ?: "?" }, { team -> team.users.takeIf { it.isNotEmpty() }?.let { "users ${names(it, userName)}" } }) { a, b -> differences(a, b, userName) })
        changes.addAll(compare("Team group", "team groups", old.teamGroups, new.teamGroups, { it.id }, { it.name ?: "?" }, { group -> group.teams.takeIf { it.isNotEmpty() }?.let { "teams ${it.map { team -> team.name ?: "?" }.sorted().joinToString(", ")}" } }, ::differences))

        /* Judges and viewers. */
        people("Judges", old.judges, new.judges, userName)?.let { changes.add(it) }
        people("Viewers", old.viewers, new.viewers, userName)?.let { changes.add(it) }
        return changes
    }

    /**
     * Compares two lists of things that are known by a key: what is only in the second list was added, what is only in
     * the first was deleted, and what is in both and differs was modified. Something without a key is new.
     */
    private fun <T> compare(
        one: String,
        many: String,
        old: List<T>,
        new: List<T>,
        key: (T) -> String?,
        name: (T) -> String,
        about: (T) -> String?,
        differences: (T, T) -> List<String>
    ): List<Change> {
        val before = old.mapNotNull { item -> key(item)?.let { it to item } }.toMap()
        val kept = HashSet<String>()
        val added = ArrayList<Change>()
        val modified = ArrayList<Change>()
        for (item in new) {
            val id = key(item)
            val was = if (id != null) before[id] else null
            if (id == null || was == null) {
                added.add(Change(ApiChangeAction.ADDED, "$one '${name(item)}'", about(item)))
            } else {
                kept.add(id)
                val different = differences(was, item)
                if (different.isNotEmpty()) {
                    /* Known by the name it had; a new name is among what is different. */
                    modified.add(Change(ApiChangeAction.MODIFIED, "$one '${name(was)}'", different.joinToString("; ")))
                }
            }
        }
        val deleted = before.filterKeys { it !in kept }.values.map { Change(ApiChangeAction.DELETED, "$one '${name(it)}'") }
        return listOf(added, modified, deleted).flatMap { summed(it, one, many) }
    }

    /** Many changes of one kind become one entry that says how many there are and names the first ones. */
    private fun summed(changes: List<Change>, one: String, many: String): List<Change> {
        if (changes.size <= MAX_SINGLE) return changes
        val names = changes.map { it.what.removePrefix("$one ") }
        val listed = names.take(MAX_SINGLE).joinToString(", ") + " and ${names.size - MAX_SINGLE} more"
        return listOf(Change(changes.first().action, "${changes.size} $many", listed))
    }

    private fun differences(old: ApiTaskType, new: ApiTaskType): List<String> {
        val out = ArrayList<String>()
        if (old.duration != new.duration) out.add("duration ${seconds(old.duration)} → ${seconds(new.duration)}")
        if (old.targetOption != new.targetOption) out.add("target option ${old.targetOption} → ${new.targetOption}")
        if (old.scoreOption != new.scoreOption) out.add("scoring ${old.scoreOption} → ${new.scoreOption}")
        if (old.hintOptions.toSet() != new.hintOptions.toSet()) out.add("hint options ${listed(old.hintOptions)} → ${listed(new.hintOptions)}")
        if (old.submissionOptions.toSet() != new.submissionOptions.toSet()) out.add("submission options ${listed(old.submissionOptions)} → ${listed(new.submissionOptions)}")
        if (old.taskOptions.toSet() != new.taskOptions.toSet()) out.add("task options ${listed(old.taskOptions)} → ${listed(new.taskOptions)}")
        if (old.configuration != new.configuration) {
            val keys = (old.configuration.keys + new.configuration.keys).filter { old.configuration[it] != new.configuration[it] }.sorted()
            out.add("configuration " + keys.joinToString(", ") { "$it ${old.configuration[it] ?: "–"} → ${new.configuration[it] ?: "–"}" })
        }
        return out
    }

    private fun differences(old: ApiTaskGroup, new: ApiTaskGroup): List<String> =
        if (old.type != new.type) listOf("type '${old.type}' → '${new.type}'") else emptyList()

    private fun differences(old: ApiTaskTemplate, new: ApiTaskTemplate): List<String> {
        val out = ArrayList<String>()
        if (old.name != new.name) out.add("name '${old.name}' → '${new.name}'")
        if (old.taskGroup != new.taskGroup) out.add("group '${old.taskGroup}' → '${new.taskGroup}'")
        if (old.taskType != new.taskType) out.add("type '${old.taskType}' → '${new.taskType}'")
        if (old.duration != new.duration) out.add("duration ${seconds(old.duration)} → ${seconds(new.duration)}")
        if (old.collectionId != new.collectionId) out.add("media collection")
        /* What the target and the hints are is not said here. */
        if (old.targets.map { key(it) } != new.targets.map { key(it) }) out.add("target")
        if (old.hints.map { key(it) } != new.hints.map { key(it) }) {
            if (old.hints.map { content(it) } == new.hints.map { content(it) }) {
                /* The same hints at other times: when they are shown is said, since it is no secret. */
                val times = old.hints.indices.filter { old.hints[it].start != new.hints[it].start || old.hints[it].end != new.hints[it].end }.map { index ->
                    val before = old.hints[index]
                    val after = new.hints[index]
                    val parts = ArrayList<String>()
                    if ((before.start ?: 0L) != (after.start ?: 0L)) parts.add("start ${before.start ?: 0} s → ${after.start ?: 0} s")
                    if (before.end != after.end) parts.add("end ${ending(before.end)} → ${ending(after.end)}")
                    "hint ${index + 1}: ${parts.joinToString(", ")}"
                }.filter { !it.endsWith(": ") }
                if (times.isNotEmpty()) {
                    out.add(if (times.size <= 3) times.joinToString("; ") else times.take(3).joinToString("; ") + " and ${times.size - 3} more")
                }
            } else {
                out.add("hints")
            }
        }
        if ((old.comment ?: "") != (new.comment ?: "")) out.add("comment")
        return out
    }

    private fun differences(old: ApiTeam, new: ApiTeam, userName: (String) -> String?): List<String> {
        val out = ArrayList<String>()
        if (old.name != new.name) out.add("name '${old.name}' → '${new.name}'")
        if (!old.color.equals(new.color, ignoreCase = true)) out.add("colour ${old.color} → ${new.color}")
        val before = old.users.associateBy { it.id ?: it.username }
        val after = new.users.associateBy { it.id ?: it.username }
        val joined = after.filterKeys { it !in before.keys }.values.toList()
        val left = before.filterKeys { it !in after.keys }.values.toList()
        if (joined.isNotEmpty()) out.add("users added: ${names(joined, userName)}")
        if (left.isNotEmpty()) out.add("users removed: ${names(left, userName)}")
        /* A logo is only sent along when it is a new one. */
        if (new.logoData != null && new.logoData != old.logoData) out.add("logo")
        return out
    }

    private fun differences(old: ApiTeamGroup, new: ApiTeamGroup): List<String> {
        val out = ArrayList<String>()
        if (old.name != new.name) out.add("name '${old.name}' → '${new.name}'")
        if (old.aggregation != new.aggregation) out.add("aggregation ${old.aggregation} → ${new.aggregation}")
        val before = old.teams.map { it.name ?: "?" }.toSet()
        val after = new.teams.map { it.name ?: "?" }.toSet()
        if (before != after) {
            val joined = (after - before).sorted()
            val left = (before - after).sorted()
            if (joined.isNotEmpty()) out.add("teams added: ${joined.joinToString(", ")}")
            if (left.isNotEmpty()) out.add("teams removed: ${left.joinToString(", ")}")
        }
        return out
    }

    /** Who was added to and removed from the judges or the viewers of a template. */
    private fun people(what: String, old: List<String>, new: List<String>, userName: (String) -> String?): Change? {
        val joined = new.filter { it !in old }.distinct()
        val left = old.filter { it !in new }.distinct()
        if (joined.isEmpty() && left.isEmpty()) return null
        val details = ArrayList<String>()
        if (joined.isNotEmpty()) details.add("added: ${listed(joined.map { userName(it) ?: it }.sorted())}")
        if (left.isNotEmpty()) details.add("removed: ${listed(left.map { userName(it) ?: it }.sorted())}")
        return Change(ApiChangeAction.MODIFIED, what, details.joinToString("; "))
    }

    private fun names(users: List<ApiUser>, userName: (String) -> String?): String =
        listed(users.map { user -> user.username ?: user.id?.let { userName(it) } ?: user.id ?: "?" }.sorted())

    /** The first few of a list, and how many more there are. */
    private fun listed(items: Collection<Any>): String {
        if (items.isEmpty()) return "none"
        val all = items.map { it.toString() }
        return if (all.size <= MAX_SINGLE) all.joinToString(", ") else all.take(MAX_SINGLE).joinToString(", ") + " and ${all.size - MAX_SINGLE} more"
    }

    private fun seconds(duration: Long?): String = duration?.let { "$it s" } ?: "none"

    /** What makes a target what it is, without the details of the media item (which are not the template's). */
    private fun key(target: ApiTarget): List<Any?> = listOf(target.type, target.target ?: target.item?.mediaItemId, key(target.range))

    private fun key(hint: ApiHint): List<Any?> = listOf(hint.start ?: 0L, hint.end) + content(hint)

    /**
     * What a hint shows, without the times at which it is shown. The type of its data is left out (the server works it
     * out, the builder does not send it), and a text that is empty is no text.
     */
    private fun content(hint: ApiHint): List<Any?> =
        listOf(hint.type, hint.description?.takeIf { it.isNotEmpty() }, hint.path?.takeIf { it.isNotEmpty() }, hint.item?.mediaItemId, key(hint.range))

    /** When a hint ends: after so many seconds, or with the task. */
    private fun ending(end: Long?): String = end?.let { "$it s" } ?: "with the task"

    private fun key(range: ApiTemporalRange?): List<Any?>? = range?.let { listOf(it.start.value, it.start.unit, it.end.value, it.end.unit) }
}
