package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.judgement.ApiJudgementHistoryType
import dev.dres.api.rest.types.judgement.ApiJudgementOverviewEntry
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.run.RunExecutor
import dev.dres.utilities.extensions.evaluationId
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 * A [GetRestHandler] for the live overview of the judgement of an evaluation: all submissions that are in
 * judgement, who has submitted them, which judge is looking at them and, for a few seconds afterwards, the verdict
 * they have received.
 *
 * This is for administrators only: judges are not meant to see whose submissions they are judging.
 *
 * @version 1.0.0
 */
class JudgementOverviewHandler : AbstractEvaluationAdminHandler(), GetRestHandler<List<ApiJudgementOverviewEntry>> {
    override val route = "evaluation/admin/{evaluationId}/judge/overview"

    @OpenApi(
        summary = "Lists the submissions that are in judgement, in the order of their arrival: the user who has submitted, the judge who is looking at it, if any, and the verdict for a few seconds after it has been given. This is a method for administrators.",
        path = "/api/v2/evaluation/admin/{evaluationId}/judge/overview",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiJudgementOverviewEntry>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiJudgementOverviewEntry> {
        val evaluationId = ctx.evaluationId()
        val manager = RunExecutor.managerForId(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId is not running.", ctx)
        val now = System.currentTimeMillis()
        return manager.judgementValidators.flatMap { validator ->
            validator.overview().map { item ->
                ApiJudgementOverviewEntry(
                    answerSet = item.submission.answerSetId,
                    task = validator.taskTemplate.name,
                    user = item.submission.user,
                    team = item.submission.team,
                    item = item.submission.item,
                    start = item.submission.start,
                    end = item.submission.end,
                    text = item.submission.text?.take(200),
                    waiting = now - item.queued,
                    judge = item.judge,
                    judgeFor = item.judgeSince?.let { now - it },
                    verdict = item.verdict,
                    how = item.how?.let { ApiJudgementHistoryType.valueOf(it.name) },
                    by = item.by,
                    resolvedFor = item.resolved?.let { now - it }
                ) to item.queued
            }
        }.sortedBy { it.second }.map { it.first }
    }
}
