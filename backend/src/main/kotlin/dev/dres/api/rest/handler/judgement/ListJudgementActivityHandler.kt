package dev.dres.api.rest.handler.judgement

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.judgement.ApiJudgementActivity
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.data.model.admin.DbUser
import dev.dres.run.RunManager
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.query

/**
 * A [GetRestHandler] that lists the most recent verdicts of the judges of an evaluation, so that the judgement view
 * can show what the other judges are doing.
 *
 * @version 1.0.0
 */
class ListJudgementActivityHandler(private val store: TransientEntityStore) : AbstractJudgementHandler(), GetRestHandler<List<ApiJudgementActivity>> {
    override val route = "evaluation/{evaluationId}/judge/activity"

    companion object {
        /** The maximum number of verdicts that are listed. */
        const val MAX_EVENTS = 20
    }

    @OpenApi(
        summary = "Lists the most recent verdicts of the judges of the evaluation, oldest first.",
        path = "/api/v2/evaluation/{evaluationId}/judge/activity",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        tags = ["Judgement"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiJudgementActivity>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiJudgementActivity> {
        val evaluationManager = ctx.eligibleManagerForId<RunManager>()
        checkEligibility(ctx, evaluationManager)
        val userId = ctx.userId()
        val events = evaluationManager.judgementValidators.flatMap { it.events }.sortedBy { it.id }.takeLast(MAX_EVENTS)
        if (events.isEmpty()) {
            return emptyList()
        }
        val name = this.store.transactional(true) { DbUser.query(DbUser::id eq userId).firstOrNull()?.username }
        val now = System.currentTimeMillis()
        return events.map {
            ApiJudgementActivity(it.id, now - it.timestamp, it.judge, it.users, it.verdict, it.automatic, it.revised, it.judge != null && it.judge == name)
        }
    }
}
