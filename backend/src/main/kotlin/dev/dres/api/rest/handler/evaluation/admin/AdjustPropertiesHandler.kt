package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.mgmt.EvaluationChanges
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.run.audit.ChangeLog
import dev.dres.api.rest.handler.PatchRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.data.model.run.DbEvaluation
import dev.dres.data.model.run.ApiRunProperties
import dev.dres.utilities.extensions.evaluationId
import io.javalin.http.BadRequestResponse
import io.javalin.http.Context
import io.javalin.http.bodyAsClass
import io.javalin.openapi.*

/**
 * A [PatchRestHandler] handler to adjust an ongoing [DbEvaluation]'s [ApiRunProperties].
 *
 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 2.0.0
 */
class AdjustPropertiesHandler : AbstractEvaluationAdminHandler(), PatchRestHandler<SuccessStatus> {
    override val route = "evaluation/admin/{evaluationId}/properties"

    @OpenApi(
        summary = "Changes the properties of an evaluation.",
        path = "/api/v2/evaluation/admin/{evaluationId}/properties",
        methods = [HttpMethod.PATCH],
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID", required = true, allowEmptyValue = false),
        ],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiRunProperties::class)]),
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPatch(ctx: Context): SuccessStatus {
        val properties = try {
            ctx.bodyAsClass<ApiRunProperties>()
        } catch (e: Exception) {
            /* Whatever cannot be read as settings (e.g., a text where a number belongs) is a request that is not right. */
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error!", ctx)
        }
        if (!ApiRunProperties.validLogins(properties.loginsPerUser)) {
            throw ErrorStatusException(400, "Invalid number of logins per user: ${properties.loginsPerUser}. It is 1 to ${ApiRunProperties.MAX_LOGINS_PER_USER}, or ${ApiRunProperties.UNLIMITED_LOGINS} for any number.", ctx)
        }
        val evaluationId = ctx.evaluationId()
        val evaluationManager =
            getManager(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId not found", ctx)

        val before = evaluationManager.runProperties
        evaluationManager.updateProperties(properties)
        describe(before, evaluationManager.runProperties)?.let {
            ChangeLog.evaluation(ChangeLog.userOf(ctx), ApiChangeAction.MODIFIED, evaluationManager.id, evaluationManager.name, "Settings", it, fields = EvaluationChanges.settings(before, evaluationManager.runProperties))
        }
        return SuccessStatus("Properties updated successfully!")

    }

    companion object {
        /**
         * Says which settings of an evaluation are different, for the change log.
         *
         * @return The differences; null, if there are none.
         */
        fun describe(old: ApiRunProperties, new: ApiRunProperties): String? {
            fun onOff(value: Boolean?) = if (value == false) "off" else "on"
            fun logins(value: Int?) = if (value == null || value <= ApiRunProperties.UNLIMITED_LOGINS) "unlimited" else value.toString()
            val out = ArrayList<String>()
            if (old.participantCanView != new.participantCanView) out.add("participants can view: ${onOff(old.participantCanView)} → ${onOff(new.participantCanView)}")
            if (old.participantCanSeeHints != new.participantCanSeeHints) out.add("participants see the tasks in their own viewer: ${onOff(old.participantCanSeeHints)} → ${onOff(new.participantCanSeeHints)}")
            if (old.allowRepeatedTasks != new.allowRepeatedTasks) out.add("repeated tasks: ${onOff(old.allowRepeatedTasks)} → ${onOff(new.allowRepeatedTasks)}")
            if (old.shuffleTasks != new.shuffleTasks) out.add("shuffled tasks: ${onOff(old.shuffleTasks)} → ${onOff(new.shuffleTasks)}")
            if (old.limitSubmissionPreviews != new.limitSubmissionPreviews) out.add("submission previews: ${old.limitSubmissionPreviews} → ${new.limitSubmissionPreviews}")
            if (old.judgementOverlap != new.judgementOverlap) out.add("automatic rating of overlapping segments: ${old.judgementOverlap ?: 100} % → ${new.judgementOverlap ?: 100} %")
            if (old.winnerAnimation != new.winnerAnimation) out.add("winner animation: ${onOff(old.winnerAnimation)} → ${onOff(new.winnerAnimation)}")
            if (old.loginsPerUser != new.loginsPerUser) out.add("logins per user: ${logins(old.loginsPerUser)} → ${logins(new.loginsPerUser)}")
            return out.takeIf { it.isNotEmpty() }?.joinToString("; ")
        }
    }
}

