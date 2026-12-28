package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.judgement.ApiJudgementHistory
import dev.dres.api.rest.types.judgement.ApiJudgementHistoryEvent
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.data.model.run.DbEvaluation
import dev.dres.run.RunExecutor
import dev.dres.run.audit.JudgementHistory
import dev.dres.utilities.extensions.evaluationId
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.query

/**
 * A [GetRestHandler] that lists the tasks of an evaluation for which the history of their judgement has been
 * recorded. It also works for evaluations that have ended. This is for administrators only.
 *
 * @version 1.0.0
 */
class JudgementHistoryHandler(private val store: TransientEntityStore) : AbstractEvaluationAdminHandler(), GetRestHandler<ApiJudgementHistory> {
    override val route = "evaluation/admin/{evaluationId}/judge/history"

    @OpenApi(
        summary = "Lists the tasks of an evaluation for which the history of their judgement has been recorded, also for an evaluation that has ended. This is a method for administrators.",
        path = "/api/v2/evaluation/admin/{evaluationId}/judge/history",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiJudgementHistory::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiJudgementHistory {
        val evaluationId = ctx.evaluationId()
        val name = this.store.transactional(true) { DbEvaluation.query(DbEvaluation::id eq evaluationId).firstOrNull()?.name }
        return ApiJudgementHistory(evaluationId, name, RunExecutor.managerForId(evaluationId) != null, JudgementHistory.tasks(evaluationId))
    }
}

/**
 * A [GetRestHandler] that returns the history of the judgement of a task: everything that has happened to its
 * submissions in judgement, in order. It also works for evaluations that have ended. This is for administrators only.
 *
 * @version 1.0.0
 */
class JudgementHistoryEventsHandler : AbstractEvaluationAdminHandler(), GetRestHandler<List<ApiJudgementHistoryEvent>> {
    override val route = "evaluation/admin/{evaluationId}/judge/history/{taskId}"

    @OpenApi(
        summary = "Returns the history of the judgement of a task: what has happened to which submission, in order. This is a method for administrators.",
        path = "/api/v2/evaluation/admin/{evaluationId}/judge/history/{taskId}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true),
            OpenApiParam("taskId", String::class, "The task ID.", required = true)
        ],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiJudgementHistoryEvent>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiJudgementHistoryEvent> {
        val taskId = ctx.pathParamMap()["taskId"] ?: throw ErrorStatusException(400, "Parameter 'taskId' is missing!'", ctx)
        return JudgementHistory.events(ctx.evaluationId(), taskId)
    }
}
