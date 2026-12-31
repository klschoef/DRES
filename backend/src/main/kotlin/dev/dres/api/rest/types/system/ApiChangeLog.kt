package dev.dres.api.rest.types.system

import kotlinx.serialization.Serializable

/** What a change was made to: an evaluation template, or an evaluation (a run). */
@Serializable
enum class ApiChangeKind { TEMPLATE, EVALUATION }

/**
 * What was done, in one word: something was created (a template, an evaluation), added to a template (a task, a
 * team), modified or deleted; an evaluation or a task was started or stopped; the evaluation was moved to another
 * task.
 */
@Serializable
enum class ApiChangeAction { CREATED, ADDED, MODIFIED, DELETED, STARTED, STOPPED, SWITCHED }

/**
 * An entry of the change log for the administrators: who has changed what, and when.
 *
 * @param id The number of the entry; later entries have larger numbers.
 * @param timestamp When the change was made (milliseconds).
 * @param kind Whether the change was made to an evaluation template or to an evaluation.
 * @param action What was done.
 * @param user The name of the user who made the change; missing for what the server did by itself (a task that
 * ended because its time was over).
 * @param targetId The ID of the template or evaluation.
 * @param target The name of the template or evaluation.
 * @param what What the change was made to, e.g., "Task 'kis-v-3'" or "Evaluation".
 * @param details More about the change in a line, e.g., what of a task was modified. Targets and hints of tasks are
 * only named here, never written out (the line is part of the list; see [ApiChangeDetails] for what they were and are).
 * @param detailed True, if the server has kept what was changed in detail (see [ApiChangeDetails]); entries from
 * before it did have nothing beyond this line.
 *
 * @version 1.1.0
 */
@Serializable
data class ApiChange(
    val id: Long,
    val timestamp: Long,
    val kind: ApiChangeKind,
    val action: ApiChangeAction,
    val user: String? = null,
    val targetId: String? = null,
    val target: String? = null,
    val what: String,
    val details: String? = null,
    val detailed: Boolean = false
)

/**
 * One line of the details of a change: something that was changed, with what it was before and what it is after, or
 * something there is to know about the change.
 *
 * @param name What the line is about, e.g., "Duration" or "Target".
 * @param before What it was before the change; missing for something that was not there (it was added).
 * @param after What it is after the change; missing for something that is not there anymore (it was deleted).
 * @param value For a line that says something about the change rather than what was changed (e.g., which task was
 * started): what it says. Such a line has neither [before] nor [after].
 *
 * @version 1.0.0
 */
@Serializable
data class ApiChangeField(
    val name: String,
    val before: String? = null,
    val after: String? = null,
    val value: String? = null
)

/**
 * A change with its details, for an administrator to look at.
 *
 * @param change The entry of the change log.
 * @param fields What was changed, line by line; empty, if the server has kept nothing beyond the entry.
 *
 * @version 1.0.0
 */
@Serializable
data class ApiChangeDetails(
    val change: ApiChange,
    val fields: List<ApiChangeField>
)

/**
 * The change log for the administrators.
 *
 * @param changes The most recent changes that match the request, the latest first.
 * @param matching The number of entries the server keeps that match the request; [changes] may be fewer because of
 * the limit of the request.
 * @param total The number of entries the server keeps.
 * @param now The time of the server (milliseconds).
 *
 * @version 1.0.0
 */
@Serializable
data class ApiChangeLog(
    val changes: List<ApiChange>,
    val matching: Int,
    val total: Int,
    val now: Long
)
