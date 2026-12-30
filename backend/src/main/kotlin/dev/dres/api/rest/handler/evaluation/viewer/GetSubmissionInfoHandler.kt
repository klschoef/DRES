package dev.dres.api.rest.handler.evaluation.viewer

import dev.dres.utilities.extensions.errorResponse
import dev.dres.data.model.run.AbstractInteractiveTask
import io.javalin.http.ContentType
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.isParticipant
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.template.task.options.DbTaskOption
import dev.dres.run.InteractiveRunManager
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.contains

/**
 *
 */
class GetSubmissionInfoHandler(private val store: TransientEntityStore): AbstractEvaluationViewerHandler(), GetRestHandler<List<ApiSubmission>> {
    override val route = "evaluation/{evaluationId}/submission/list"

    companion object {
        /** Query parameter with which a viewer states what it has received last (the value of [TOKEN_HEADER] of that answer). */
        const val SINCE_PARAMETER = "since"

        /** Header of the answer: what the viewer states with its next request. */
        const val TOKEN_HEADER = "X-Submissions-Token"

        /** Header of the answer: "true", if the answer holds all submissions; "false", if it only holds those that were added or changed since what the viewer has stated. */
        const val COMPLETE_HEADER = "X-Submissions-Complete"
    }

    @OpenApi(
        summary = "Returns all submissions for the current task run, if one is either running or has just ended.",
        path = "/api/v2/evaluation/{evaluationId}/submission/list",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation"],
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true, allowEmptyValue = false)
        ],
        queryParams = [
            OpenApiParam("since", String::class, "What the client has received last: the value of the header X-Submissions-Token of that response. The response then only holds the submissions that were added or changed since (header X-Submissions-Complete: false), if it can build on that state.", required = false, allowEmptyValue = true)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiSubmission>::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiSubmission>  {
        val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
        val rac = ctx.runActionContext()

        if (!manager.runProperties.participantCanView && ctx.isParticipant()) {
            throw ErrorStatusException(403, "Access denied.", ctx)
        }

        val limit = manager.runProperties.limitSubmissionPreviews
        val currentTask = manager.currentTask(rac) ?: return emptyList()
        return this.submissionsOf(ctx, manager, currentTask, limit)
    }

    /**
     * Answers the request. All viewers ask for this list every other second, so its JSON is taken from what is kept
     * with the submissions of the task wherever possible, instead of writing it anew for every request.
     */
    override fun get(ctx: Context) {
        try {
            val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
            if (!manager.runProperties.participantCanView && ctx.isParticipant()) {
                throw ErrorStatusException(403, "Access denied.", ctx)
            }
            val currentTask = manager.currentTask(ctx.runActionContext())
            /* What is listed changes all the time and depends on who asks: nobody keeps a copy of the answer. */
            ctx.header(Header.CACHE_CONTROL, "no-store")
            if (currentTask != null && manager.runProperties.limitSubmissionPreviews <= 0) {
                /*
                 * A viewer that states what it has received last only gets what has been added or changed since. The
                 * headers tell what to state with the next request, and whether the answer replaces what the viewer
                 * has or adds to it.
                 */
                val changes = this.visibleSubmissionChanges(ctx, manager, currentTask, ctx.queryParam(SINCE_PARAMETER))
                ctx.header(TOKEN_HEADER, changes.token)
                ctx.header(COMPLETE_HEADER, changes.complete.toString())
                ctx.contentType(ContentType.APPLICATION_JSON)
                ctx.result(changes.json)
            } else {
                ctx.json(this.doGet(ctx))
            }
        } catch (e: ErrorStatusException) {
            ctx.errorResponse(e)
        } catch (e: Exception) {
            ctx.errorResponse(500, e.message ?: "")
        }
    }

    /** The submissions of the given task as the user of the request may see them, limited per team if the evaluation says so. */
    private fun submissionsOf(ctx: Context, manager: InteractiveRunManager, currentTask: AbstractInteractiveTask, limit: Int): List<ApiSubmission> {

        /* The submissions of the task are shared by all viewers; what somebody gets to see of them depends on who asks. */
        val submissions = this.visibleSubmissions(ctx, manager, currentTask)
        return if (limit > 0) {
            limitSubmissions(submissions, limit)
        } else {
            submissions
        }
    }

    /**
     * Implements a manual limit on the provided list of [DbSubmission]s.
     *
     * TODO: Delegate to database?
     *
     * @param submissions The [List] of [ApiSubmission]s to limit.
     * @param limit The number of items to limit to.
     * @return Limited [List] of [DbSubmission]
     */
    private fun limitSubmissions(submissions: List<ApiSubmission>, limit: Int): List<ApiSubmission>
        = submissions.groupBy { it.teamId }.values.flatMap {
            it.sortedBy { s -> s.timestamp }.take(limit)
        }
}
