package dev.dres.api.rest.handler.judgement

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.judgement.ApiJudgementQueueEntry
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.run.RunManager
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.openapi.*
import io.javalin.security.RouteRole
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.query

/**
 * A [GetRestHandler] that lists the submissions that wait for a verdict: who has submitted them and which judge, if
 * any, is looking at them. With many judges working in parallel, this shows what is going on in the queue.
 *
 * This is for administrators only: judges are not meant to see whose submissions are waiting.
 *
 * @version 1.0.0
 */
class ListJudgementQueueHandler(private val store: TransientEntityStore) : AbstractJudgementHandler(), GetRestHandler<List<ApiJudgementQueueEntry>> {
    override val route = "evaluation/{evaluationId}/judge/queue"

    /** Only administrators have access. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    companion object {
        /** The maximum number of entries that are listed. */
        const val MAX_ENTRIES = 500
    }

    @OpenApi(
        summary = "Lists the submissions that wait for a verdict, with the users who have submitted them and the judge who is looking at them, if any. Entries with a judge come first. This is a method for administrators.",
        path = "/api/v2/evaluation/{evaluationId}/judge/queue",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        tags = ["Judgement"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiJudgementQueueEntry>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiJudgementQueueEntry> {
        val evaluationManager = ctx.eligibleManagerForId<RunManager>()
        checkEligibility(ctx, evaluationManager)
        val userId = ctx.userId()
        val now = System.currentTimeMillis()

        /* Entries a judge is looking at come first (longest first), then the others in the order in which they are handed out. */
        val elements = evaluationManager.judgementValidators.sortedByDescending { it.priority }
            .flatMap { validator -> validator.queued().map { validator to it } }
            .sortedWith(compareBy({ it.second.since == null }, { it.second.since ?: 0L }))
            .take(MAX_ENTRIES)

        return this.store.transactional(true) {
            val judges = HashMap<String, String>()
            elements.mapNotNull { (validator, element) ->
                val answerSets = element.answerSets.mapNotNull { id -> DbAnswerSet.query(DbAnswerSet::id eq id).firstOrNull() }
                val answer = answerSets.firstOrNull()?.answers?.firstOrNull() ?: return@mapNotNull null
                val judge = when {
                    element.since == null -> null
                    element.judge == null -> "a judge"
                    else -> judges.getOrPut(element.judge) { DbUser.query(DbUser::id eq element.judge).firstOrNull()?.username ?: "a judge" }
                }
                ApiJudgementQueueEntry(
                    validator = validator.id,
                    task = validator.taskTemplate.name,
                    item = answer.item?.name,
                    start = answer.start,
                    end = answer.end,
                    users = answerSets.map { it.submission.user.username }.distinct(),
                    teams = answerSets.map { it.submission.team.name }.distinct(),
                    waiting = now - answerSets.minOf { it.submission.timestamp },
                    judge = judge,
                    judgeFor = element.since?.let { now - it },
                    own = element.judge != null && element.judge == userId
                )
            }
        }
    }
}
