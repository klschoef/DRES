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
 * @param details More about the change, e.g., what of a task was modified. Targets and hints of tasks are only named,
 * never written out.
 *
 * @version 1.0.0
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
    val details: String? = null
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
