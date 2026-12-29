package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.evaluation.ApiEvaluationMap
import dev.dres.api.rest.types.evaluation.ApiEvaluationMapSubmission
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.mgmt.map.MediaMap
import dev.dres.mgmt.map.MediaMapManager
import dev.dres.run.InteractiveSynchronousRunManager
import dev.dres.run.RunExecutor
import dev.dres.utilities.extensions.evaluationId
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.query

/**
 * Returns the map of the media collection of the current task of an evaluation together with the media items that
 * have been submitted for that task and their positions on the map. It is for administrators.
 *
 * Unlike the list of submissions for viewers, this one is not shortened to a number of submissions per team. Like
 * that list, it does not say what has been submitted while a task is running whose type hides the results (task
 * option HIDDEN_RESULTS): the map is made to be shown to a room in which the participants sit, and where a correct
 * submission is on the map tells them which video to look for.
 */
class EvaluationMapHandler(private val store: TransientEntityStore) : AbstractEvaluationAdminHandler(), GetRestHandler<ApiEvaluationMap> {
    override val route = "evaluation/admin/{evaluationId}/map"

    companion object {
        /** Lists the submitted media items of the given submissions with their positions on the given map. */
        fun entries(submissions: List<ApiSubmission>, map: MediaMap?): List<ApiEvaluationMapSubmission> {
            val entries = ArrayList<ApiEvaluationMapSubmission>(submissions.size)
            for (submission in submissions.sortedBy { it.timestamp }) {
                for (set in submission.answers) {
                    var number = 0
                    for (answer in set.answers) {
                        val item = answer.item ?: continue
                        entries.add(
                            ApiEvaluationMapSubmission(
                                id = if (number == 0) set.id else "${set.id}-$number",
                                timestamp = submission.timestamp,
                                teamId = submission.teamId,
                                teamName = submission.teamName,
                                memberName = submission.memberName,
                                itemName = item.name,
                                index = map?.indexOf(item.mediaItemId),
                                start = answer.start,
                                end = answer.end,
                                status = set.status
                            )
                        )
                        number++
                    }
                }
            }
            return entries
        }
    }

    @OpenApi(
        summary = "Returns the map of the media collection of the current task of a synchronous evaluation and the media items that have been submitted for that task with their positions on the map. While a task is running whose type hides the results, the submissions are only counted. This is a method for administrators.",
        path = "/api/v2/evaluation/admin/{evaluationId}/map",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiEvaluationMap::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiEvaluationMap {
        val evaluationId = ctx.evaluationId()
        val manager = RunExecutor.managerForId(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId is not running.", ctx)
        if (manager !is InteractiveSynchronousRunManager) {
            throw ErrorStatusException(400, "The map of submissions is available for synchronous evaluations only.", ctx)
        }
        val rac = ctx.runActionContext()
        val template = try {
            manager.currentTaskTemplate(rac)
        } catch (e: IllegalStateException) {
            throw ErrorStatusException(400, "Evaluation $evaluationId has no current task.", ctx)
        }
        val task = manager.currentTask(rac)
        val hidden = task != null && task.isRunning
                && manager.template.taskTypes.find { it.name == task.template.taskType }?.taskOptions?.contains(ApiTaskOption.HIDDEN_RESULTS) == true
        val submissions = task?.getSubmissions() ?: emptyList()
        val map = MediaMapManager.map(template.collectionId)
        val collectionName = this.store.transactional(true) {
            DbMediaCollection.query(DbMediaCollection::id eq template.collectionId).firstOrNull()?.name
        }
        return ApiEvaluationMap(
            evaluationId = evaluationId,
            collectionId = template.collectionId,
            collectionName = collectionName,
            map = map?.toApi(),
            generating = MediaMapManager.isGenerating(template.collectionId),
            taskTemplateId = template.id ?: "",
            taskName = template.name,
            taskId = task?.taskId,
            taskStatus = task?.status ?: ApiTaskStatus.NO_TASK,
            hidden = hidden,
            submissionCount = submissions.size,
            submissions = if (hidden) emptyList() else entries(submissions, map)
        )
    }
}
