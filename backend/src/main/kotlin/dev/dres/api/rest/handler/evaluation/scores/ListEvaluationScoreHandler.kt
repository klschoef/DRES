package dev.dres.api.rest.handler.scores

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.api.rest.handler.evaluation.scores.AbstractScoreHandler
import dev.dres.api.rest.types.evaluation.scores.ApiScoreOverview
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.run.RunManager
import dev.dres.run.score.scoreboard.ScoreOverview
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore


/**
 * Generates and lists all [ScoreOverview]s for the provided [Evaluation].
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
class ListEvaluationScoreHandler : AbstractScoreHandler(), GetRestHandler<List<ApiScoreOverview>> {

    override val route = "score/evaluation/{evaluationId}"

    @OpenApi(
            summary = "Returns the score overviews of a specific evaluation run.",
            path = "/api/v2/score/evaluation/{evaluationId}",
            operationId = OpenApiOperation.AUTO_GENERATE,
            tags = ["Evaluation Scores"],
            pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
            queryParams = [
                OpenApiParam("scope", String::class, "The scores to return: 'user' (default) for the score of every team on its own, 'team' for the score of the group of teams a team belongs to (same name, apart from a trailing number).", required = false)
            ],
            responses = [
                OpenApiResponse("200", [OpenApiContent(Array<ApiScoreOverview>::class)]),
                OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
                OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
            ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiScoreOverview> {
        val manager = ctx.eligibleManagerForId<RunManager>()
        val team = this.teamScope(ctx)
        return manager.scoreboards.map { if (team) it.teamOverview().toApi() else it.overview().toApi() }
    }
}
