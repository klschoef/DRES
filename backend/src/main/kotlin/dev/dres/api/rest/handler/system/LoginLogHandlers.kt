package dev.dres.api.rest.handler.system

import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.api.rest.types.users.ApiLoginLog
import dev.dres.api.rest.types.users.ApiLoginUnlock
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.mgmt.admin.LoginGuard
import dev.dres.mgmt.admin.UserManager
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.openapi.*
import io.javalin.security.RouteRole

/**
 * Returns the login log: the most recent attempts to log in (successful or not), where they came from, and the user
 * names for which logins are refused at the moment because of too many failed attempts (see [LoginGuard]). For
 * administrators only.
 *
 * @version 1.0.0
 */
class ListLoginLogHandler : GetRestHandler<ApiLoginLog>, AccessManagedRestHandler {

    override val route = "login/log"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** The login log is for administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    companion object {
        /** The number of attempts that are returned, if the request does not say how many. */
        const val DEFAULT_LIMIT = 500
    }

    @OpenApi(
        summary = "Returns the login log: the most recent attempts to log in and the locks that are in place after too many failed attempts. This is a method for administrators.",
        path = "/api/v2/login/log",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["User"],
        queryParams = [
            OpenApiParam("limit", Int::class, "The number of attempts to return at most (the most recent ones). Default: 500.", required = false)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiLoginLog::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiLoginLog {
        /* Who has tried to log in as whom is nothing a browser or anything in between should keep. */
        ctx.header(Header.CACHE_CONTROL, "no-store")
        val limit = ctx.queryParam("limit")?.toIntOrNull() ?: DEFAULT_LIMIT
        return LoginGuard.log(limit)
    }
}

/**
 * Lifts the lock for a user name after too many failed attempts to log in (see [LoginGuard]). For administrators only.
 *
 * @version 1.0.0
 */
class UnlockLoginHandler : PostRestHandler<SuccessStatus>, AccessManagedRestHandler {

    override val route = "login/unlock"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** Locks are lifted by administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    @OpenApi(
        summary = "Lifts the lock that is in place for a user name after too many failed attempts to log in, for one address or for all. This is a method for administrators.",
        path = "/api/v2/login/unlock",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["User"],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiLoginUnlock::class)]),
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.POST]
    )
    override fun doPost(ctx: Context): SuccessStatus {
        val request = try {
            ctx.bodyAsClass(ApiLoginUnlock::class.java)
        } catch (e: Exception) {
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error!", ctx)
        }
        if (request.username.isBlank()) {
            throw ErrorStatusException(400, "The user name is missing.", ctx)
        }
        val by = try {
            UserManager.get(id = ctx.userId())?.username
        } catch (e: Exception) {
            null
        }
        val lifted = LoginGuard.unlock(request.username, request.address, by)
        return SuccessStatus(
            when (lifted) {
                0 -> "Logins as '${request.username.trim()}' were not refused; failed attempts so far do not count anymore."
                1 -> "Logins as '${request.username.trim()}' are possible again."
                else -> "Logins as '${request.username.trim()}' are possible again ($lifted locks lifted)."
            }
        )
    }
}
