package dev.dres.api.rest.types.evaluation.submission

import kotlinx.serialization.Serializable

/**
 * What was submitted, for an administrator to look at: the answers with their media items (so that the segment can
 * be played, the picture shown or the text read, as in the judge view), and what goes with it.
 *
 * @param evaluationId The ID of the evaluation.
 * @param evaluation The name of the evaluation.
 * @param taskId The ID of the task (run) the submission belongs to.
 * @param task The name of the task.
 * @param taskDescription The description of the task, as judges see it.
 * @param user The name of the user who has submitted.
 * @param team The name of the team of that user.
 * @param timestamp When the submission arrived (milliseconds).
 * @param answerSet What was submitted. For an attempt that was rejected, it is put together from what the client has
 * sent; its ID is empty then.
 * @param verdict The verdict the submission has by now; missing for an attempt that was rejected.
 * @param waiting True, if the submission is in judgement and still waits for its verdict.
 * @param note A remark, e.g., that the attempt was rejected and why.
 *
 * @version 1.0.0
 */
@Serializable
data class ApiSubmissionView(
    val evaluationId: String,
    val evaluation: String? = null,
    val taskId: String? = null,
    val task: String? = null,
    val taskDescription: String? = null,
    val user: String? = null,
    val team: String? = null,
    val timestamp: Long? = null,
    val answerSet: ApiAnswerSet,
    val verdict: ApiVerdictStatus? = null,
    val waiting: Boolean = false,
    val note: String? = null
)
