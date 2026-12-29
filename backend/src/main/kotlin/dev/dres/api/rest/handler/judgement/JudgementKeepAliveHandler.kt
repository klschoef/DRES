package dev.dres.api.rest.handler.judgement

import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.judgement.ApiJudgementKeepAlive
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.run.RunManager
import dev.dres.utilities.extensions.eligibleManagerForId
import io.javalin.http.BadRequestResponse
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 * A [PostRestHandler] with which the judgement view signals that a judge is still working on a judgement request.
 *
 * A request that has been handed to a judge is reserved for that judge for a limited time and then goes back to the
 * queue. Without this signal, a judge who needs longer for a submission, e.g., to watch a long segment, would lose
 * it and the verdict would be refused.
 *
 * @version 1.0.0
 */
class JudgementKeepAliveHandler : AbstractJudgementHandler(), PostRestHandler<SuccessStatus> {
    override val route = "evaluation/{evaluationId}/judge/alive"

    @OpenApi(
        summary = "Endpoint to signal that a judge is still working on a previously detached judgement request, which extends the time until the request times out.",
        path = "/api/v2/evaluation/{evaluationId}/judge/alive", methods = [HttpMethod.POST],
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiJudgementKeepAlive::class)]),
        tags = ["Judgement"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("408", [OpenApiContent(ErrorStatus::class)], "On timeout: the judgement request is no longer reserved"),
            OpenApiResponse("409", [OpenApiContent(ErrorStatus::class)], "An administrator has rated the submission in the meantime"),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): SuccessStatus {
        val keepAlive = try {
            ctx.bodyAsClass(ApiJudgementKeepAlive::class.java)
        } catch (e: BadRequestResponse) {
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error!", ctx)
        }

        val evaluationManager = ctx.eligibleManagerForId<RunManager>()
        checkEligibility(ctx, evaluationManager)
        val validator = evaluationManager.judgementValidators.find { it.id == keepAlive.validator }
            ?: throw ErrorStatusException(404, "No matching task found for validator ${keepAlive.validator}.", ctx)
        if (!validator.keepAlive(keepAlive.token, keepAlive.extend)) {
            if (validator.superseded(keepAlive.token)) {
                throw ErrorStatusException(409, "An administrator has rated this submission in the meantime.", ctx)
            }
            throw ErrorStatusException(408, "The judgement request is no longer reserved; it has gone back to the queue.", ctx)
        }
        return SuccessStatus("Judgement request is still reserved.")
    }
}
