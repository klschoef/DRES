package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.run.audit.ChangeLog
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.judgement.ApiJudgementRating
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.run.RunExecutor
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import dev.dres.utilities.extensions.evaluationId
import dev.dres.utilities.extensions.sessionToken
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 * A [PostRestHandler] with which an administrator rates submissions that wait for a verdict: the selected
 * submissions of the judgement overview receive the given verdict.
 *
 * The verdict counts like the verdict of a judge (see [dev.dres.run.validation.interfaces.JudgementValidator.judgeDirectly]):
 * it is a verdict for the segment, so the other submissions of the same segment receive it as well. A submission a
 * judge is looking at is taken from that judge.
 *
 * @version 1.0.0
 */
class JudgementRatingHandler : AbstractEvaluationAdminHandler(), PostRestHandler<SuccessStatus> {
    override val route = "evaluation/admin/{evaluationId}/judge/verdict"

    companion object {
        /** The number of answer sets that can be rated with one request. */
        private const val MAX_ANSWER_SETS = 10_000

        /**
         * Says in a sentence what has become of the selected submissions.
         *
         * @param verdict The verdict.
         * @param selected The number of submissions that were selected.
         * @param rated How many of them have received the verdict.
         * @param ignored How many of them a rule has ignored instead.
         */
        fun describe(verdict: ApiVerdictStatus, selected: Int, rated: Int, ignored: Int): String {
            val word = when (verdict) {
                ApiVerdictStatus.CORRECT -> "correct"
                ApiVerdictStatus.WRONG -> "wrong"
                else -> "undecided"
            }
            val parts = mutableListOf("$rated ${if (rated == selected) "" else "of $selected selected "}submission${if ((if (rated == selected) rated else selected) == 1) "" else "s"} rated as $word")
            if (ignored > 0) {
                parts.add("$ignored ignored by a rule (limit of submissions per user, or a correct submission for the same video)")
            }
            val others = selected - rated - ignored
            if (others > 0) {
                parts.add("$others not waiting for a verdict anymore")
            }
            return parts.joinToString("; ") + "."
        }
    }

    @OpenApi(
        summary = "Places a verdict for submissions that wait for one in the judgement of an evaluation. The verdict counts like the verdict of a judge: other submissions of the same segments receive it as well. This is a method for administrators.",
        path = "/api/v2/evaluation/admin/{evaluationId}/judge/verdict",
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.POST],
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiJudgementRating::class)]),
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): SuccessStatus {
        val evaluationId = ctx.evaluationId()
        val rating = try {
            ctx.bodyAsClass(ApiJudgementRating::class.java)
        } catch (e: Exception) {
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error!", ctx)
        }
        if (rating.verdict == ApiVerdictStatus.INDETERMINATE) {
            throw ErrorStatusException(400, "A submission cannot be rated as INDETERMINATE.", ctx)
        }
        /* The list comes from the request as it is: it may hold anything, also nothing at all. */
        @Suppress("UNCHECKED_CAST")
        val selected = (rating.answerSets as List<String?>).filterNotNull().toSet()
        if (selected.isEmpty() || selected.size > MAX_ANSWER_SETS) {
            throw ErrorStatusException(400, "Between 1 and $MAX_ANSWER_SETS submissions can be rated at a time.", ctx)
        }
        val manager = RunExecutor.managerForId(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId is not running.", ctx)

        var decided = 0
        var ignored = 0
        for (validator in manager.judgementValidators) {
            val result = validator.judgeDirectly(selected, rating.verdict, ctx.userId())
            decided += result.decided
            ignored += result.ignored
            result.tokens.forEach { AuditLogger.judgement(manager.id, validator, it, rating.verdict, AuditLogSource.REST, ctx.sessionToken()) }
        }
        if (decided > 0) {
            ChangeLog.evaluation(ChangeLog.userOf(ctx), ApiChangeAction.MODIFIED, manager.id, manager.name, "Verdict", "$decided submission(s) in judgement rated as ${rating.verdict.name} from the judgement overview")
        }
        return SuccessStatus(describe(rating.verdict, selected.size, decided - ignored, ignored))
    }
}
