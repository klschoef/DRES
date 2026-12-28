package dev.dres.api.rest.types.judgement

/**
 * The tasks of an evaluation for which a history of their judgement has been recorded.
 *
 * @param evaluationId The ID of the evaluation.
 * @param name The name of the evaluation; null if the evaluation does not exist anymore.
 * @param active True, if the evaluation is running, i.e., if there is a live overview of its judgement.
 * @param tasks The tasks with a history, in the order in which their judgement has begun.
 *
 * @version 1.0.0
 */
class ApiJudgementHistory(
    val evaluationId: String,
    val name: String?,
    val active: Boolean,
    val tasks: List<ApiJudgementHistoryTask>
)

/**
 * A task with a recorded history of its judgement.
 *
 * @param taskId The ID of the task (the run of a task template).
 * @param task The name of the task.
 * @param first The time of the first event in milliseconds.
 * @param last The time of the last event in milliseconds.
 * @param events The number of events.
 * @param submissions The number of submissions that have been in judgement.
 *
 * @version 1.0.0
 */
class ApiJudgementHistoryTask(
    val taskId: String,
    val task: String,
    val first: Long,
    val last: Long,
    val events: Int,
    val submissions: Int
)
