package dev.dres.api.rest.types.evaluation

import dev.dres.api.rest.types.collection.ApiMediaMapInfo
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import kotlinx.serialization.Serializable

/**
 * A submitted media item and where it is on the map of its collection.
 *
 * @param id Identifies the entry (the ID of the answer set).
 * @param timestamp When the submission was made (milliseconds since 1970).
 * @param teamId The ID of the team.
 * @param teamName The name of the team.
 * @param memberName The name of the user who has submitted.
 * @param itemName The name of the submitted media item.
 * @param index The index of the cell of the item on the map; null if there is no map or the item is not on it.
 * @param colorIndex The index of the cell of the item on the map arranged by colour; null if the map does not exist
 * in that arrangement or the item is not on it.
 * @param start Start of the submitted segment in milliseconds, if any.
 * @param end End of the submitted segment in milliseconds, if any.
 * @param status The verdict.
 */
@Serializable
data class ApiEvaluationMapSubmission(
    val id: String,
    val timestamp: Long,
    val teamId: String,
    val teamName: String,
    val memberName: String,
    val itemName: String,
    val index: Int?,
    val colorIndex: Int?,
    val start: Long?,
    val end: Long?,
    val status: ApiVerdictStatus
)

/**
 * What a viewer needs to show the submissions of the current task of an evaluation on the map of the media
 * collection of that task.
 *
 * @param collectionId The media collection of the task that is selected.
 * @param collectionName The name of that collection.
 * @param map The map of that collection; null if none has been generated.
 * @param generating True while the map of that collection is being generated.
 * @param taskTemplateId The ID of the task template that is selected.
 * @param taskName The name of the task template that is selected.
 * @param taskId The ID of the task run the submissions belong to; null if the selected task has not been started.
 * @param taskStatus The status of that task run.
 * @param hidden True while the task is running and its type hides the results until the task has ended (task
 * option HIDDEN_RESULTS); the submissions are then not listed, only counted.
 * @param submissionCount The number of submissions of that task run.
 * @param withheld The number of submitted media items that are not listed because the task is running and their
 * place on the map would show where the target is: all of them if [hidden]; otherwise, if the task has a fixed
 * target (a media item or a segment of one), those that are not wrong. They are listed when the task has ended.
 * @param submissions The submitted media items of that task run that are listed, in the order of their arrival.
 */
@Serializable
data class ApiEvaluationMap(
    val evaluationId: String,
    val collectionId: String,
    val collectionName: String?,
    val map: ApiMediaMapInfo?,
    val generating: Boolean,
    val taskTemplateId: String,
    val taskName: String,
    val taskId: String?,
    val taskStatus: ApiTaskStatus,
    val hidden: Boolean,
    val submissionCount: Int,
    val withheld: Int,
    val submissions: List<ApiEvaluationMapSubmission>
)
