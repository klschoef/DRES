package dev.dres.api.rest.handler.submission

import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLog
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.run.audit.SubmissionLog
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.openapi.*
import io.javalin.security.RouteRole

/**
 * Returns the submission log: the most recent attempts to submit, whether the submission was taken (and with what
 * verdict) or rejected (and why), by whom, for which evaluation and task, and from where (see [SubmissionLog]). For
 * administrators only.
 *
 * Nothing is left out: what was submitted is part of every entry, also for tasks that hide their results (task option
 * HIDDEN_RESULTS) and are still running. The log is for administrators only, and they are the ones who have to see
 * what arrives. (The list of the submissions of a task in the admin view and the video map still hide such
 * submissions until the task has ended.)
 *
 * The log keeps many more entries than one answer hands out. The filter looks at all of them, and the entries beyond
 * the most recent ones are reached a page at a time (parameter `before`).
 *
 * @version 1.1.0
 */
class ListSubmissionLogHandler : GetRestHandler<ApiSubmissionLog>, AccessManagedRestHandler {

    override val route = "submission/log"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** The submission log is for administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    companion object {
        /** The number of entries that are returned, if the request does not say how many. */
        const val DEFAULT_LIMIT = 500

        /** The longest text a request can filter by. */
        const val MAX_FILTER = 100
    }

    @OpenApi(
        summary = "Returns the submission log: the most recent attempts to submit, with what became of them (taken with a verdict, or rejected with the reason). This is a method for administrators.",
        path = "/api/v2/submission/log",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Submission"],
        queryParams = [
            OpenApiParam("limit", Int::class, "The number of entries to return at most (the most recent ones that match), up to 5000. Default: 500.", required = false),
            OpenApiParam("before", Long::class, "Only entries with a smaller number (id) than this are returned, i.e., entries from before that one. With the number of the last entry of an answer, this returns the entries that follow it.", required = false),
            OpenApiParam("filter", String::class, "Only entries that contain this text are returned: in the names of user, team, evaluation and task, the address, the result, the reason, what was submitted, or the client. Upper and lower case do not matter.", required = false),
            OpenApiParam("rejected", Boolean::class, "If true, only attempts that were rejected are returned.", required = false)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiSubmissionLog::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiSubmissionLog {
        /* Who has submitted what from where is nothing a browser or anything in between should keep. */
        ctx.header(Header.CACHE_CONTROL, "no-store")
        val limit = ctx.queryParam("limit")?.toIntOrNull() ?: DEFAULT_LIMIT
        val filter = ctx.queryParam("filter")?.take(MAX_FILTER)
        val rejectedOnly = ctx.queryParam("rejected")?.lowercase() == "true"
        val before = ctx.queryParam("before")?.toLongOrNull()
        return SubmissionLog.log(limit, filter, rejectedOnly, before)
    }
}
