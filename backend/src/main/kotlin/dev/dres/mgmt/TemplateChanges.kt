package dev.dres.mgmt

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
import dev.dres.api.rest.types.template.team.ApiTeam
import dev.dres.api.rest.types.template.team.ApiTeamGroup
import dev.dres.api.rest.types.users.ApiUser

/**
 * Says what has changed between two versions of an evaluation template, for the change log: which tasks, task types,
 * task groups, teams and team groups were added, modified or deleted, and what else is different (name, description,
 * order of the tasks, judges, viewers).
 *
 * Each change comes in two forms. Its line ([Change.what] and [Change.details]) says in a few words what of a thing is
 * different; the targets and hints of tasks are only named there ("target", "hints"), never written out: the line is
 * what the list of the log shows. Its details ([Change.fields]) say what each thing that is different was before and
 * what it is after, the targets and hints included; these are for the administrator who asks for the details of an
 * entry.
 *
 * @version 1.1.0
 */
object TemplateChanges {

    /**
     * One change, as it is noted in the change log.
     *
     * @param action What was done.
     * @param what What it was done to, e.g., "Task 'kis-v-3'".
     * @param details What of it is different, in a line; targets and hints are only named.
     * @param fields What is different in detail: what it was before and what it is after.
     */
    data class Change(val action: ApiChangeAction, val what: String, val details: String? = null, val fields: List<ApiChangeField> = emptyList())

    /**
     * Where the names come from that a template only states as IDs.
     *
     * @param user Returns the name of a user for an ID (judges and viewers are stated as IDs).
     * @param item Returns the name of a media item for an ID (the target of a task can be stated as an ID).
     * @param collection Returns the name of a media collection for an ID.
     */
    class Names(val user: (String) -> String? = { null }, val item: (String) -> String? = { null }, val collection: (String) -> String? = { null })

    /** A thing of a template with what it is called, for the comparison of two lists of such things. */
    private class Kind<T>(
        val one: String,
        val many: String,
        val key: (T) -> String?,
        val name: (T) -> String,
        val about: (T) -> String?,
        val differences: (T, T) -> List<String>,
        /** Everything there is to say about one of them: a label and what it is. */
        val all: (T) -> List<Pair<String, String?>>,
        /** What is different between two versions of one of them, with what it was and what it is. */
        val changed: (T, T) -> List<ApiChangeField>
    )

    /** More changes of one kind than this (e.g., teams that were added) are noted as one entry that names the first ones. */
    const val MAX_SINGLE = 8

    /**
     * Compares two versions of a template.
     *
     * @param old The template as it was.
     * @param new The template as it is to be.
     * @param userName Returns the name of a user for an ID (for judges and viewers, which are stated as IDs).
     * @param itemName Returns the name of a media item for an ID (for targets, which can be stated as IDs).
     * @param collectionName Returns the name of a media collection for an ID.
     * @return The changes; empty, if nothing is different.
     */
    fun between(
        old: ApiEvaluationTemplate,
        new: ApiEvaluationTemplate,
        userName: (String) -> String? = { null },
        itemName: (String) -> String? = { null },
        collectionName: (String) -> String? = { null }
    ): List<Change> {
        val names = Names(userName, itemName, collectionName)
        val changes = ArrayList<Change>()

        /* The template itself. */
        val own = ArrayList<String>()
        val ownFields = ArrayList<ApiChangeField>()
        if (old.name != new.name) {
            own.add("name '${old.name}' → '${new.name}'")
            ownFields.add(ApiChangeField("Name", old.name, new.name))
        }
        if ((old.description ?: "") != (new.description ?: "")) {
            own.add("description")
            ownFields.add(ApiChangeField("Description", text(old.description) ?: NONE, text(new.description) ?: NONE))
        }
        if (own.isNotEmpty()) changes.add(Change(ApiChangeAction.MODIFIED, "Template", own.joinToString("; "), ownFields))

        /* Task types and task groups are known by their names. */
        changes.addAll(compare(old.taskTypes, new.taskTypes, Kind("Task type", "task types", { it.name }, { it.name }, { null }, ::differences, ::all, ::changed)))
        changes.addAll(compare(old.taskGroups, new.taskGroups, Kind("Task group", "task groups", { it.name }, { it.name }, { "type '${it.type}'" }, ::differences, ::all, ::changed)))

        /* Tasks are known by their IDs; a task without one is new. */
        changes.addAll(
            compare(
                old.tasks, new.tasks,
                Kind<ApiTaskTemplate>(
                    "Task", "tasks", { it.id }, { it.name },
                    { "group '${it.taskGroup}', type '${it.taskType}'${it.duration?.let { d -> ", $d s" } ?: ""}" },
                    ::differences, { all(it, names) }, { a, b -> changed(a, b, names) }
                )
            )
        )
        val before = old.tasks.mapNotNull { it.id }
        val after = new.tasks.mapNotNull { it.id }
        if (before.filter { it in after } != after.filter { it in before }) {
            changes.add(
                Change(
                    ApiChangeAction.MODIFIED, "Tasks", "order changed",
                    listOf(ApiChangeField("Order of the tasks", numbered(old.tasks.map { it.name }), numbered(new.tasks.map { it.name })))
                )
            )
        }

        /* Teams and team groups, likewise. */
        changes.addAll(
            compare(
                old.teams, new.teams,
                Kind<ApiTeam>(
                    "Team", "teams", { it.id }, { it.name ?: "?" },
                    { team -> team.users.takeIf { it.isNotEmpty() }?.let { "users ${names(it, userName)}" } },
                    { a, b -> differences(a, b, userName) }, { all(it, names) }, { a, b -> changed(a, b, names) }
                )
            )
        )
        changes.addAll(
            compare(
                old.teamGroups, new.teamGroups,
                Kind<ApiTeamGroup>(
                    "Team group", "team groups", { it.id }, { it.name ?: "?" },
                    { group -> group.teams.takeIf { it.isNotEmpty() }?.let { "teams ${it.map { team -> team.name ?: "?" }.sorted().joinToString(", ")}" } },
                    ::differences, ::all, ::changed
                )
            )
        )

        /* Judges and viewers. */
        people("Judges", old.judges, new.judges, userName)?.let { changes.add(it) }
        people("Viewers", old.viewers, new.viewers, userName)?.let { changes.add(it) }
        return changes
    }

    /**
     * What there is to know about a template as a whole, for the details of an entry that says that a template was
     * created, copied, imported or deleted: its name and description, and what it consists of.
     *
     * @param deleted True for a template that was deleted: the lines say what was there before.
     */
    fun overview(template: ApiEvaluationTemplate, userName: (String) -> String? = { null }, deleted: Boolean = false): List<ApiChangeField> {
        val lines = ArrayList<Pair<String, String?>>()
        lines.add("Name" to template.name)
        lines.add("Description" to text(template.description))
        lines.add(counted("Task types", template.taskTypes.map { it.name }))
        lines.add(counted("Task groups", template.taskGroups.map { "${it.name} (${it.type})" }))
        lines.add(counted("Tasks", template.tasks.map { "${it.name} (${it.taskGroup}${it.duration?.let { d -> ", $d s" } ?: ""})" }))
        lines.add(counted("Teams", template.teams.map { team -> (team.name ?: "?") + (team.users.takeIf { it.isNotEmpty() }?.let { ": ${everyName(it, userName)}" } ?: "") }))
        lines.add(counted("Team groups", template.teamGroups.map { it.name ?: "?" }))
        lines.add(counted("Judges", template.judges.map { userName(it) ?: it }.sorted()))
        lines.add(counted("Viewers", template.viewers.map { userName(it) ?: it }.sorted()))
        return lines.mapNotNull { (name, value) ->
            if (value == null) null else if (deleted) ApiChangeField(name, before = value) else ApiChangeField(name, after = value)
        }
    }

    /**
     * Compares two lists of things that are known by a key: what is only in the second list was added, what is only in
     * the first was deleted, and what is in both and differs was modified. Something without a key is new.
     */
    private fun <T> compare(old: List<T>, new: List<T>, kind: Kind<T>): List<Change> {
        val before = old.mapNotNull { item -> kind.key(item)?.let { it to item } }.toMap()
        val kept = HashSet<String>()
        val added = ArrayList<Change>()
        val modified = ArrayList<Change>()
        for (item in new) {
            val id = kind.key(item)
            val was = if (id != null) before[id] else null
            if (id == null || was == null) {
                added.add(Change(ApiChangeAction.ADDED, "${kind.one} '${kind.name(item)}'", kind.about(item), kind.all(item).mapNotNull { (label, value) -> value?.let { ApiChangeField(label, after = it) } }))
            } else {
                kept.add(id)
                val different = kind.differences(was, item)
                if (different.isNotEmpty()) {
                    /* Known by the name it had; a new name is among what is different. */
                    modified.add(Change(ApiChangeAction.MODIFIED, "${kind.one} '${kind.name(was)}'", different.joinToString("; "), kind.changed(was, item)))
                }
            }
        }
        val deleted = before.filterKeys { it !in kept }.values.map { item ->
            Change(ApiChangeAction.DELETED, "${kind.one} '${kind.name(item)}'", null, kind.all(item).mapNotNull { (label, value) -> value?.let { ApiChangeField(label, before = it) } })
        }
        return listOf(added, modified, deleted).flatMap { summed(it, kind.one, kind.many) }
    }

    /**
     * Many changes of one kind become one entry that says how many there are and names the first ones. Its details
     * have a line for each of them, with everything about it (or everything that is different) in that line.
     */
    private fun summed(changes: List<Change>, one: String, many: String): List<Change> {
        if (changes.size <= MAX_SINGLE) return changes
        val names = changes.map { it.what.removePrefix("$one ") }
        val listed = names.take(MAX_SINGLE).joinToString(", ") + " and ${names.size - MAX_SINGLE} more"
        val fields = changes.map { change ->
            fun joined(side: (ApiChangeField) -> String?) = change.fields.mapNotNull { field -> side(field)?.let { "${field.name}: $it" } }.joinToString("\n").takeIf { it.isNotEmpty() }
            val before = joined { it.before }
            val after = joined { it.after }
            when (change.action) {
                ApiChangeAction.ADDED -> ApiChangeField(change.what, after = after ?: "added")
                ApiChangeAction.DELETED -> ApiChangeField(change.what, before = before ?: "deleted")
                else -> ApiChangeField(change.what, before ?: NONE, after ?: NONE)
            }
        }
        return listOf(Change(changes.first().action, "${changes.size} $many", listed, fields))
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

    /* ------------------------------------------------------------------ the details: everything about a thing, and what is different */

    private fun all(type: ApiTaskType): List<Pair<String, String?>> = listOf(
        "Duration" to seconds(type.duration),
        "Target option" to type.targetOption.toString(),
        "Scoring" to type.scoreOption.toString(),
        "Hint options" to every(type.hintOptions),
        "Submission options" to every(type.submissionOptions),
        "Task options" to every(type.taskOptions),
        "Configuration" to type.configuration.toSortedMap().map { "${it.key} = ${it.value}" }.joinToString("\n").takeIf { it.isNotEmpty() }
    )

    private fun changed(old: ApiTaskType, new: ApiTaskType): List<ApiChangeField> {
        val out = ArrayList<ApiChangeField>()
        if (old.duration != new.duration) out.add(ApiChangeField("Duration", seconds(old.duration), seconds(new.duration)))
        if (old.targetOption != new.targetOption) out.add(ApiChangeField("Target option", old.targetOption.toString(), new.targetOption.toString()))
        if (old.scoreOption != new.scoreOption) out.add(ApiChangeField("Scoring", old.scoreOption.toString(), new.scoreOption.toString()))
        if (old.hintOptions.toSet() != new.hintOptions.toSet()) out.add(ApiChangeField("Hint options", every(old.hintOptions) ?: NONE, every(new.hintOptions) ?: NONE))
        if (old.submissionOptions.toSet() != new.submissionOptions.toSet()) out.add(ApiChangeField("Submission options", every(old.submissionOptions) ?: NONE, every(new.submissionOptions) ?: NONE))
        if (old.taskOptions.toSet() != new.taskOptions.toSet()) out.add(ApiChangeField("Task options", every(old.taskOptions) ?: NONE, every(new.taskOptions) ?: NONE))
        for (key in (old.configuration.keys + new.configuration.keys).filter { old.configuration[it] != new.configuration[it] }.sorted()) {
            out.add(ApiChangeField("Configuration: $key", old.configuration[key], new.configuration[key]))
        }
        return out
    }

    private fun all(group: ApiTaskGroup): List<Pair<String, String?>> = listOf("Task type" to group.type)

    private fun changed(old: ApiTaskGroup, new: ApiTaskGroup): List<ApiChangeField> =
        if (old.type != new.type) listOf(ApiChangeField("Task type", old.type, new.type)) else emptyList()

    private fun all(task: ApiTaskTemplate, names: Names): List<Pair<String, String?>> {
        val out = ArrayList<Pair<String, String?>>()
        out.add("Name" to task.name)
        out.add("Task group" to task.taskGroup)
        out.add("Task type" to task.taskType)
        out.add("Duration" to seconds(task.duration))
        out.add("Media collection" to (names.collection(task.collectionId) ?: task.collectionId))
        task.targets.forEachIndexed { index, target -> out.add(numbered("Target", index, task.targets.size) to describe(target, names)) }
        task.hints.forEachIndexed { index, hint -> out.add(numbered("Hint", index, task.hints.size) to describe(hint)) }
        out.add("Comment" to text(task.comment))
        return out
    }

    /** What is different about a task. The same things are different as in its line (see [differences]); here with what they were and are. */
    private fun changed(old: ApiTaskTemplate, new: ApiTaskTemplate, names: Names): List<ApiChangeField> {
        val out = ArrayList<ApiChangeField>()
        if (old.name != new.name) out.add(ApiChangeField("Name", old.name, new.name))
        if (old.taskGroup != new.taskGroup) out.add(ApiChangeField("Task group", old.taskGroup, new.taskGroup))
        if (old.taskType != new.taskType) out.add(ApiChangeField("Task type", old.taskType, new.taskType))
        if (old.duration != new.duration) out.add(ApiChangeField("Duration", seconds(old.duration), seconds(new.duration)))
        if (old.collectionId != new.collectionId) {
            out.add(ApiChangeField("Media collection", names.collection(old.collectionId) ?: old.collectionId, names.collection(new.collectionId) ?: new.collectionId))
        }
        val targets = maxOf(old.targets.size, new.targets.size)
        for (index in 0 until targets) {
            val was = old.targets.getOrNull(index)
            val now = new.targets.getOrNull(index)
            if (was?.let { key(it) } != now?.let { key(it) }) {
                out.add(ApiChangeField(numbered("Target", index, targets), was?.let { describe(it, names) }, now?.let { describe(it, names) }))
            }
        }
        val hints = maxOf(old.hints.size, new.hints.size)
        for (index in 0 until hints) {
            val was = old.hints.getOrNull(index)
            val now = new.hints.getOrNull(index)
            if (was?.let { key(it) } != now?.let { key(it) }) {
                out.add(ApiChangeField(numbered("Hint", index, hints), was?.let { describe(it) }, now?.let { describe(it) }))
            }
        }
        if ((old.comment ?: "") != (new.comment ?: "")) out.add(ApiChangeField("Comment", text(old.comment) ?: NONE, text(new.comment) ?: NONE))
        return out
    }

    private fun all(team: ApiTeam, names: Names): List<Pair<String, String?>> = listOf(
        "Colour" to team.color,
        "Users" to team.users.takeIf { it.isNotEmpty() }?.let { everyName(it, names.user) },
        "Logo" to if (team.logoData != null) "uploaded" else null
    )

    private fun changed(old: ApiTeam, new: ApiTeam, names: Names): List<ApiChangeField> {
        val out = ArrayList<ApiChangeField>()
        if (old.name != new.name) out.add(ApiChangeField("Name", old.name ?: NONE, new.name ?: NONE))
        if (!old.color.equals(new.color, ignoreCase = true)) out.add(ApiChangeField("Colour", old.color ?: NONE, new.color ?: NONE))
        if (old.users.map { it.id ?: it.username }.toSet() != new.users.map { it.id ?: it.username }.toSet()) {
            out.add(ApiChangeField("Users", everyName(old.users, names.user) ?: NONE, everyName(new.users, names.user) ?: NONE))
        }
        /* A logo is only sent along when it is a new one; what the logos look like is not kept. */
        if (new.logoData != null && new.logoData != old.logoData) out.add(ApiChangeField("Logo", "the logo before", "a new logo"))
        return out
    }

    private fun all(group: ApiTeamGroup): List<Pair<String, String?>> = listOf(
        "Aggregation" to group.aggregation.toString(),
        "Teams" to group.teams.map { it.name ?: "?" }.sorted().joinToString(", ").takeIf { it.isNotEmpty() }
    )

    private fun changed(old: ApiTeamGroup, new: ApiTeamGroup): List<ApiChangeField> {
        val out = ArrayList<ApiChangeField>()
        if (old.name != new.name) out.add(ApiChangeField("Name", old.name ?: NONE, new.name ?: NONE))
        if (old.aggregation != new.aggregation) out.add(ApiChangeField("Aggregation", old.aggregation.toString(), new.aggregation.toString()))
        val before = old.teams.map { it.name ?: "?" }.toSet()
        val after = new.teams.map { it.name ?: "?" }.toSet()
        if (before != after) out.add(ApiChangeField("Teams", before.sorted().joinToString(", ").ifEmpty { NONE }, after.sorted().joinToString(", ").ifEmpty { NONE }))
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
        fun everyone(ids: List<String>) = ids.distinct().map { userName(it) ?: it }.sorted().joinToString(", ").ifEmpty { NONE }
        return Change(ApiChangeAction.MODIFIED, what, details.joinToString("; "), listOf(ApiChangeField(what, everyone(old), everyone(new))))
    }

    /* ------------------------------------------------------------------ how things are written */

    /** What stands for nothing where something is compared with nothing. */
    private const val NONE = "none"

    /** A text; null for none. */
    private fun text(text: String?): String? = text?.takeIf { it.isNotBlank() }

    /** "Target" if there is one of them, "Target 2" if there are several. */
    private fun numbered(label: String, index: Int, count: Int): String = if (count <= 1) label else "$label ${index + 1}"

    /** A list with its numbers, an entry per line. */
    private fun numbered(items: List<String>): String = items.mapIndexed { index, item -> "${index + 1}. $item" }.joinToString("\n").ifEmpty { NONE }

    /** All of a list (the line of an entry names only the first few); null for an empty one. */
    private fun every(items: Collection<Any>): String? = items.map { it.toString() }.sorted().joinToString(", ").takeIf { it.isNotEmpty() }

    private fun everyName(users: List<ApiUser>, userName: (String) -> String?): String? =
        users.map { user -> user.username ?: user.id?.let { userName(it) } ?: user.id ?: "?" }.sorted().joinToString(", ").takeIf { it.isNotEmpty() }

    /** A line of an overview: how many there are and which, e.g., "3: a, b, c"; null for none. */
    private fun counted(label: String, items: List<String>): Pair<String, String?> = label to items.takeIf { it.isNotEmpty() }?.let { "${it.size}: ${it.joinToString(", ")}" }

    /** What the target of a task is: the media item (by its name) and the segment, or the text, or that judges decide. */
    private fun describe(target: ApiTarget, names: Names): String {
        val item = target.item?.name ?: target.target?.let { names.item(it) ?: it }
        return when (target.type) {
            ApiTargetType.JUDGEMENT -> "Decided by judges"
            ApiTargetType.JUDGEMENT_WITH_VOTE -> "Decided by judges, with a vote of the audience"
            ApiTargetType.MEDIA_ITEM -> "Media item ${item ?: "?"}"
            ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE -> "Media item ${item ?: "?"}${target.range?.let { ", ${span(it)}" } ?: ""}"
            ApiTargetType.TEXT -> "Text “${target.target ?: ""}”"
        }
    }

    /** What a hint shows and when: the text, the video (with the segment) or the image, and from when until when. */
    private fun describe(hint: ApiHint): String {
        val what = when (hint.type) {
            ApiHintType.EMPTY -> "Nothing"
            ApiHintType.TEXT -> "Text “${hint.description ?: ""}”"
            ApiHintType.VIDEO -> (hint.item?.let { "Video ${it.name}" } ?: "External video ${hint.path?.takeIf { it.isNotEmpty() } ?: "?"}") + (hint.range?.let { ", ${span(it)}" } ?: "")
            ApiHintType.IMAGE -> hint.item?.let { "Image ${it.name}" } ?: "External image ${hint.path?.takeIf { it.isNotEmpty() } ?: "?"}"
        }
        val from = (hint.start ?: 0L).let { if (it == 0L) "from the start of the task" else "from $it s" }
        val until = hint.end?.let { "until $it s" } ?: "until the task ends"
        return "$what\nshown $from $until"
    }

    /** A segment of a video, e.g., "0:01.000 – 0:07.000". */
    private fun span(range: ApiTemporalRange): String = "${point(range.start)} – ${point(range.end)}"

    private fun point(point: ApiTemporalPoint): String = when (point.unit) {
        ApiTemporalUnit.MILLISECONDS -> point.value.toDoubleOrNull()?.let { clock(it.toLong()) } ?: point.value
        ApiTemporalUnit.SECONDS -> point.value.toDoubleOrNull()?.let { clock((it * 1000.0).toLong()) } ?: point.value
        ApiTemporalUnit.FRAME_NUMBER -> "frame ${point.value}"
        ApiTemporalUnit.TIMECODE -> point.value
    }

    /** Milliseconds as minutes, seconds and milliseconds: 0:07.000. */
    private fun clock(ms: Long): String = "%d:%02d.%03d".format(ms / 60_000L, (ms / 1000L) % 60L, ms % 1000L)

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
