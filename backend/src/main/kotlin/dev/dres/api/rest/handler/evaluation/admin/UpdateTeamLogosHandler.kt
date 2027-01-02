package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.evaluation.ApiLogoUpdate
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.data.model.run.DbEvaluation
import dev.dres.mgmt.TeamLogoUpdate
import dev.dres.run.audit.ChangeLog
import dev.dres.utilities.extensions.evaluationId
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.query

/**
 * A [PostRestHandler] that updates the logos of the teams of an evaluation from the evaluation template the
 * evaluation was created from (see [TeamLogoUpdate]): for a logo that a team has handed in after the evaluation was
 * created. Nothing but logos is changed; the answer also says how the teams of the template differ from those of
 * the evaluation.
 */
class UpdateTeamLogosHandler(private val store: TransientEntityStore) : AbstractEvaluationAdminHandler(), PostRestHandler<ApiLogoUpdate> {
    override val route = "evaluation/admin/{evaluationId}/logos"

    @OpenApi(
        summary = "Updates the logos of the teams of an evaluation from its evaluation template, and reports which teams have received another logo and how the teams of the template differ from those of the evaluation.",
        path = "/api/v2/evaluation/admin/{evaluationId}/logos",
        methods = [HttpMethod.POST],
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID", required = true, allowEmptyValue = false),
        ],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiLogoUpdate::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): ApiLogoUpdate {
        val evaluationId = ctx.evaluationId()
        val manager = getManager(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId not found", ctx)

        val result = this.store.transactional {
            val evaluation = DbEvaluation.query(DbEvaluation::id eq evaluationId).firstOrNull()
                ?: throw ErrorStatusException(404, "Evaluation $evaluationId not found", ctx)
            val source = TeamLogoUpdate.sourceOf(evaluation) ?: throw ErrorStatusException(
                404,
                "The evaluation template of '${evaluation.name}' could not be found: it has been deleted, or there is more than one template it could be. No logo has been changed.",
                ctx
            )
            TeamLogoUpdate.update(evaluation, source)
        }

        if (result.updated.isNotEmpty()) {
            ChangeLog.evaluation(
                ChangeLog.userOf(ctx), ApiChangeAction.MODIFIED, manager.id, manager.name, "Team logos",
                "updated from template '${result.templateName}' for ${result.updated.size} team(s): ${result.updated.joinToString(", ")}",
                fields = ChangeLog.fields {
                    fact("Evaluation template", result.templateName)
                    fact("Teams with a new logo", result.updated.joinToString(", "))
                    fact("Teams of the evaluation that the template does not have", result.onlyInEvaluation.joinToString(", "))
                    fact("Teams of the template that the evaluation does not have", result.onlyInTemplate.joinToString(", "))
                    fact("Teams with another name in the template", result.renamed.joinToString(", ") { "${it.from} → ${it.to}" })
                    fact("Teams with other members in the template", result.membersChanged.joinToString(", "))
                }
            )
        }
        return result
    }
}
