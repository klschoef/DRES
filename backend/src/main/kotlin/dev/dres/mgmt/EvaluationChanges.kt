package dev.dres.mgmt

import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.system.ApiChangeField
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.data.model.run.ApiRunProperties
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.run.RunManager
import kotlinx.dnq.query.asSequence

/**
 * Says what there is to know about a change of an evaluation, for the details of its entry in the change log: which
 * task was started, stopped or switched to, which settings an evaluation has or had, which submission got which
 * verdict.
 *
 * @version 1.0.0
 */
object EvaluationChanges {

    /**
     * The lines that say which task an entry is about: its name, its place among the tasks of the evaluation, its group
     * and type, and how long it lasts.
     *
     * @param duration The duration of the task as it runs (seconds), if it is known; otherwise that of its template.
     */
    fun task(manager: RunManager, task: ApiTaskTemplate, duration: Long? = task.duration): List<ApiChangeField> {
        val out = ArrayList<ApiChangeField>()
        out.add(ApiChangeField("Task", value = task.name))
        position(manager, task)?.let { out.add(ApiChangeField("Position", value = it)) }
        out.add(ApiChangeField("Task group", value = task.taskGroup))
        out.add(ApiChangeField("Task type", value = task.taskType))
        duration?.let { out.add(ApiChangeField("Duration", value = "$it s")) }
        return out
    }

    /** A task with its place among the tasks of the evaluation, e.g., "kis-v-3 (task 3 of 12)". */
    fun named(manager: RunManager, task: ApiTaskTemplate): String = task.name + (position(manager, task)?.let { " (task $it)" } ?: "")

    private fun position(manager: RunManager, task: ApiTaskTemplate): String? {
        val tasks = manager.template.tasks
        val index = tasks.indexOfFirst { it.id == task.id }
        return if (index >= 0) "${index + 1} of ${tasks.size}" else null
    }

    /** The lines that say what an evaluation is: the template it was made from, how many tasks and teams it has. */
    fun evaluation(manager: RunManager): List<ApiChangeField> {
        val template = manager.template
        return listOf(
            ApiChangeField("Template", value = template.name),
            ApiChangeField("Tasks", value = template.tasks.size.toString()),
            ApiChangeField("Teams", value = template.teams.size.toString()),
            ApiChangeField("Users in teams", value = template.teams.sumOf { it.users.size }.toString())
        )
    }

    /** The settings of an evaluation, a line each, as they are called on the page of the evaluation. */
    fun settings(properties: ApiRunProperties): List<ApiChangeField> = SETTINGS.map { (name, read) -> ApiChangeField(name, value = read(properties)) }

    /** The settings that are different, each with what it was and what it is; empty, if none is. */
    fun settings(old: ApiRunProperties, new: ApiRunProperties): List<ApiChangeField> = SETTINGS.mapNotNull { (name, read) ->
        val before = read(old)
        val after = read(new)
        if (before != after) ApiChangeField(name, before, after) else null
    }

    private fun onOff(value: Boolean?) = if (value == false) "off" else "on"

    private val SETTINGS: List<Pair<String, (ApiRunProperties) -> String>> = listOf(
        "Participants can view" to { p -> onOff(p.participantCanView) },
        "Participants see the tasks in their own viewer" to { p -> onOff(p.participantCanSeeHints) },
        "Repeated tasks" to { p -> onOff(p.allowRepeatedTasks) },
        "Shuffled tasks" to { p -> onOff(p.shuffleTasks) },
        "Submission previews" to { p -> p.limitSubmissionPreviews.toString() },
        "Automatic rating of overlapping segments" to { p -> "${p.judgementOverlap ?: 100} %" },
        "Winner animation" to { p -> onOff(p.winnerAnimation) },
        "Logins per user" to { p -> p.loginsPerUser.let { if (it == null || it <= ApiRunProperties.UNLIMITED_LOGINS) "unlimited" else it.toString() } }
    )

    /** What a verdict is called. */
    fun verdict(status: ApiVerdictStatus?): String = when (status) {
        ApiVerdictStatus.CORRECT -> "Correct"
        ApiVerdictStatus.WRONG -> "Wrong"
        ApiVerdictStatus.UNDECIDABLE -> "Undecided"
        ApiVerdictStatus.INDETERMINATE, null -> "Waiting for a verdict"
    }

    /** What was submitted: the media item with its segment, or the text. */
    fun answer(item: String?, start: Long?, end: Long?, text: String?): String {
        val parts = ArrayList<String>()
        item?.let { parts.add(it) }
        if (start != null && end != null) parts.add("${clock(start)} – ${clock(end)}")
        text?.takeIf { it.isNotBlank() }?.let { parts.add("“$it”") }
        return parts.joinToString(" · ").ifEmpty { "nothing" }
    }

    /** What was submitted with an answer set. Requires a transaction. */
    fun answer(answerSet: DbAnswerSet): String =
        answerSet.answers.asSequence().map { answer(it.item?.name, it.start, it.end, it.text) }.toList().joinToString("; ").ifEmpty { "nothing" }

    /** Milliseconds as minutes, seconds and milliseconds: 0:07.000. */
    private fun clock(ms: Long): String = "%d:%02d.%03d".format(ms / 60_000L, (ms / 1000L) % 60L, ms % 1000L)

    /** A span of time in words, e.g., "1 min 20 s". */
    fun span(ms: Long): String {
        val seconds = maxOf(0L, ms) / 1000L
        return if (seconds < 60L) "$seconds s" else "${seconds / 60L} min ${seconds % 60L} s"
    }
}
