package dev.dres.api.rest.handler.system

import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.system.ApiChangeDetails
import dev.dres.api.rest.types.system.ApiChangeKind
import dev.dres.api.rest.types.system.ApiChangeLog
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.run.audit.ChangeLog
import io.javalin.http.Context
import io.javalin.openapi.*
import io.javalin.security.RouteRole

/**
 * Returns the change log: who has changed which evaluation template (tasks, teams and so on that were added, modified
 * or deleted) and who has done what with which evaluation (created, started, stopped, tasks started and stopped), each
 * with its time (see [ChangeLog]). For administrators only.
 *
 * @version 1.0.0
 */
class ListChangeLogHandler : GetRestHandler<ApiChangeLog>, AccessManagedRestHandler {

    override val route = "change/log"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** The change log is for administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    companion object {
        /** The number of entries that are returned unless the request says otherwise. */
        const val DEFAULT_LIMIT = 500

        /** A filter is shortened to this many characters. */
        const val MAX_FILTER = 100
    }

    @OpenApi(
        summary = "Returns the change log: the most recent changes of evaluation templates and of evaluations, with who made them and when. This is a method for administrators.",
        path = "/api/v2/change/log",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation Administrator"],
        queryParams = [
            OpenApiParam("limit", Int::class, "The number of entries to return at most (the most recent ones that match), up to 5000. Default: 500.", required = false),
            OpenApiParam("filter", String::class, "Only entries that contain this text (user, name of the template or evaluation, what was changed, details).", required = false),
            OpenApiParam("kind", String::class, "TEMPLATE for changes of evaluation templates only, EVALUATION for changes of evaluations only.", required = false)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiChangeLog::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiChangeLog {
        val limit = ctx.queryParam("limit")?.toIntOrNull() ?: DEFAULT_LIMIT
        val filter = ctx.queryParam("filter")?.take(MAX_FILTER)
        val kind = ctx.queryParam("kind")?.uppercase()?.let { name -> ApiChangeKind.entries.find { it.name == name } }
        return ChangeLog.log(limit, filter, kind)
    }
}

/**
 * Returns an entry of the change log with its details: what was changed, line by line, with what it was before and
 * what it is after (see [ChangeLog.details]). The details of a changed task say what its target and its hints were
 * and are; like the change log itself, they are for administrators only.
 *
 * @version 1.0.0
 */
class ViewChangeLogEntryHandler : GetRestHandler<ApiChangeDetails>, AccessManagedRestHandler {

    override val route = "change/log/{id}"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** The change log is for administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    @OpenApi(
        summary = "Returns an entry of the change log with its details: what was changed, with what it was before and what it is after. This is a method for administrators.",
        path = "/api/v2/change/log/{id}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("id", Long::class, "The number of the entry of the change log.", required = true)],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiChangeDetails::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiChangeDetails {
        val id = ctx.pathParamMap()["id"]?.toLongOrNull() ?: throw ErrorStatusException(400, "The number of the entry is missing.", ctx)
        return ChangeLog.details(id) ?: throw ErrorStatusException(404, "The change log has no entry $id (anymore).", ctx)
    }
}
