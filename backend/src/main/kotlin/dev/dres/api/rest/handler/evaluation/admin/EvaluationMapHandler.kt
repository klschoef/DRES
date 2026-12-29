package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.evaluation.ApiEvaluationMap
import dev.dres.api.rest.types.evaluation.ApiEvaluationMapSubmission
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.template.tasks.options.ApiTargetOption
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
 * Unlike the list of submissions for viewers, this one is not shortened to a number of submissions per team.
 *
 * The map is made to be shown to a room in which the participants sit, and where a correct submission is on the
 * map can tell them which video to look for. While a task is running, the list therefore leaves out
 * - everything, if the type of the task hides the results (task option HIDDEN_RESULTS), like the list of
 *   submissions does, and
 * - everything but the wrong submissions, if the task has a fixed target (a media item or a segment of one, as in
 *   known-item search): the place of a correct submission is the place of the target.
 *
 * What is left out is counted, and listed when the task has ended. Tasks whose submissions are judged (as in ad-hoc
 * search) have no such target; their submissions are listed as they arrive.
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
                                colorIndex = map?.colorIndexOf(item.mediaItemId),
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

        /**
         * Of the given entries of a running task, those that may be shown to the room: all of them, unless the task
         * has a fixed target ([ApiTargetOption.SINGLE_MEDIA_ITEM] or [ApiTargetOption.SINGLE_MEDIA_SEGMENT]). Of
         * such a task, only the wrong submissions are shown - also not those without a verdict, which would have
         * to disappear again if the verdict turned out to be "correct".
         */
        fun shownWhileRunning(entries: List<ApiEvaluationMapSubmission>, target: ApiTargetOption?): List<ApiEvaluationMapSubmission> = when (target) {
            ApiTargetOption.SINGLE_MEDIA_ITEM, ApiTargetOption.SINGLE_MEDIA_SEGMENT -> entries.filter { it.status == ApiVerdictStatus.WRONG }
            else -> entries
        }
    }

    @OpenApi(
        summary = "Returns the map of the media collection of the current task of a synchronous evaluation and the media items that have been submitted for that task with their positions on the map. While the task is running, submissions that would show where its target is are counted but not listed: all of them if the type of the task hides the results, and all but the wrong ones if the task has a fixed target. This is a method for administrators.",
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
        val type = task?.let { current -> manager.template.taskTypes.find { it.name == current.template.taskType } }
        val running = task != null && task.isRunning
        val hidden = running && type?.taskOptions?.contains(ApiTaskOption.HIDDEN_RESULTS) == true
        val submissions = task?.getSubmissions() ?: emptyList()
        val map = MediaMapManager.map(template.collectionId)
        val entries = entries(submissions, map)
        val listed = when {
            hidden -> emptyList()
            running -> shownWhileRunning(entries, type?.targetOption)
            else -> entries
        }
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
            withheld = entries.size - listed.size,
            submissions = listed
        )
    }
}
