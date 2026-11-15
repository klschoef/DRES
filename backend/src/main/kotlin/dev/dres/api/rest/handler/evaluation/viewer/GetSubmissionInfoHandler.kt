package dev.dres.api.rest.handler.evaluation.viewer

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.isParticipant
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.template.task.options.DbTaskOption
import dev.dres.run.InteractiveRunManager
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.contains

/**
 *
 */
class GetSubmissionInfoHandler(private val store: TransientEntityStore): AbstractEvaluationViewerHandler(), GetRestHandler<List<ApiSubmission>> {
    override val route = "evaluation/{evaluationId}/submission/list"

    @OpenApi(
        summary = "Returns all submissions for the current task run, if one is either running or has just ended.",
        path = "/api/v2/evaluation/{evaluationId}/submission/list",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation"],
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true, allowEmptyValue = false)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiSubmission>::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiSubmission>  {
        val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
        val rac = ctx.runActionContext()

        if (!manager.runProperties.participantCanView && ctx.isParticipant()) {
            throw ErrorStatusException(403, "Access denied.", ctx)
        }

        val limit = manager.runProperties.limitSubmissionPreviews
        val currentTask = manager.currentTask(rac) ?: return emptyList()

        val blind = currentTask.isRunning && manager.template.taskTypes.find { it.name == currentTask.template.taskType }?.taskOptions?.contains(
            ApiTaskOption.HIDDEN_RESULTS
        ) == true

        /* With hidden results, a team still sees its own submissions. */
        val ownTeams = if (blind) ownTeamIds(ctx, manager) else emptySet()

        /* The submissions of the task are shared by all viewers; only the blinding depends on the requesting user. */
        val submissions = currentTask.getSubmissions()
        return if (limit > 0) {
            limitSubmissions(submissions, limit, blind, ownTeams)
        } else if (blind) {
            submissions.map { if (it.teamId !in ownTeams) it.blinded() else it }
        } else {
            submissions
        }
    }

    /**
     * Implements a manual limit on the provided list of [DbSubmission]s.
     *
     * TODO: Delegate to database?
     *
     * @param submissions The [List] of [ApiSubmission]s to limit.
     * @param limit The number of items to limit to.
     * @param blind If [DbSubmission] should be anonymised.
     * @param ownTeams Teams whose submissions are never anonymised (the teams of the requesting user).
     * @return Limited [List] of [DbSubmission]
     */
    private fun limitSubmissions(submissions: List<ApiSubmission>, limit: Int, blind: Boolean = false, ownTeams: Set<String> = emptySet()): List<ApiSubmission>
        = submissions.groupBy { it.teamId }.values.map {
            it.sortedBy { s -> s.timestamp }.take(limit)
        }.flatMap {
            it.map { s -> if (blind && s.teamId !in ownTeams) s.blinded() else s }
        }
}
