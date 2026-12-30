package dev.dres.api.rest.handler.judgement

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.judgement.ApiOwnJudgement
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.run.RunManager
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 * A [GetRestHandler] that lists the verdicts the judge who asks has given for the task the evaluation is at, most
 * recent first: what the judge has seen and how they have rated it. With the token of an entry the judge can change
 * the verdict (see [PostJudgementHandler]).
 *
 * A judge sees their own verdicts only. Like a request for judgement, an entry does not say whose submission it is.
 *
 * @version 1.0.0
 */
class ListOwnJudgementsHandler : AbstractJudgementHandler(), GetRestHandler<List<ApiOwnJudgement>> {
    override val route = "evaluation/{evaluationId}/judge/own"

    @OpenApi(
        summary = "Lists the verdicts the judge has given for the task the evaluation is at and can still change, most recent first.",
        path = "/api/v2/evaluation/{evaluationId}/judge/own",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        tags = ["Judgement"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiOwnJudgement>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiOwnJudgement> {
        val evaluationManager = ctx.eligibleManagerForId<RunManager>()
        checkEligibility(ctx, evaluationManager)
        return list(evaluationManager.changeableJudgementValidators, ctx.userId(), System.currentTimeMillis())
    }

    companion object {
        /**
         * The verdicts of the given judge in the given validators, most recent first.
         *
         * @param validators The validators whose verdicts can be changed.
         * @param judge The ID of the judge.
         * @param now The current time in milliseconds.
         */
        internal fun list(validators: List<JudgementValidator>, judge: String, now: Long): List<ApiOwnJudgement> = validators.flatMap { validator ->
            val description = validator.taskTemplate.textualDescription()
            validator.judgedBy(judge).map { validator.id to (description to it) }
        }.sortedByDescending { it.second.second.time }.map { (validatorId, entry) ->
            val (description, own) = entry
            ApiOwnJudgement(own.token, validatorId, description, own.answerSet, own.verdict, own.current, (now - own.time).coerceAtLeast(0L), own.others, own.current == own.verdict)
        }
    }
}
