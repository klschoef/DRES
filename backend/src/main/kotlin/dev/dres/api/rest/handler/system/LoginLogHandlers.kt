package dev.dres.api.rest.handler.system

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.api.rest.types.users.ApiLoginLog
import dev.dres.api.rest.types.users.ApiLoginLogoff
import dev.dres.api.rest.types.users.ApiLoginOutcome
import dev.dres.api.rest.types.users.ApiLoginUnlock
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.mgmt.admin.LoginGuard
import dev.dres.mgmt.admin.UserManager
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import dev.dres.utilities.extensions.sessionToken
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.openapi.*
import io.javalin.security.RouteRole

/**
 * Returns the login log: the most recent attempts to log in (successful or not), where they came from, and the user
 * names for which logins are refused at the moment because of too many failed attempts (see [LoginGuard]). The
 * logins whose sessions still exist are marked, so that it can be seen which clients are logged in. For
 * administrators only.
 *
 * The log keeps many more entries than one answer hands out. The filter looks at all of them, and the entries beyond
 * the most recent ones are reached a page at a time (parameter `before`).
 *
 * @version 1.1.0
 */
class ListLoginLogHandler : GetRestHandler<ApiLoginLog>, AccessManagedRestHandler {

    override val route = "login/log"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** The login log is for administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    companion object {
        /** The number of attempts that are returned, if the request does not say how many. */
        const val DEFAULT_LIMIT = 500

        /** The longest text a request can filter by. */
        const val MAX_FILTER = 100
    }

    @OpenApi(
        summary = "Returns the login log: the most recent attempts to log in and the locks that are in place after too many failed attempts. This is a method for administrators.",
        path = "/api/v2/login/log",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["User"],
        queryParams = [
            OpenApiParam("limit", Int::class, "The number of attempts to return at most (the most recent ones that match), up to 5000. Default: 500.", required = false),
            OpenApiParam("active", Boolean::class, "If true, only the logins whose sessions still exist are returned, i.e., the clients that are logged in.", required = false),
            OpenApiParam("filter", String::class, "Only entries that contain this text are returned: in the user name, the address, the role, the outcome, the client, or the note. Upper and lower case do not matter.", required = false),
            OpenApiParam("failed", Boolean::class, "If true, only attempts that did not get in are returned (wrong password, unknown user, refused).", required = false),
            OpenApiParam("before", Long::class, "Only entries with a smaller number (id) than this are returned, i.e., entries from before that one. With the number of the last entry of an answer, this returns the entries that follow it.", required = false)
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
        val activeOnly = ctx.queryParam("active")?.lowercase() == "true"
        val failedOnly = ctx.queryParam("failed")?.lowercase() == "true"
        val filter = ctx.queryParam("filter")?.take(MAX_FILTER)
        val before = ctx.queryParam("before")?.toLongOrNull()
        /* Which logins have not ended, and which one is the login of whoever asks. The sessions themselves are never part of the answer. */
        return LoginGuard.log(
            limit,
            active = AccessManager.activeLogins(),
            own = AccessManager.sessionOf(ctx.sessionToken())?.loginId,
            activeOnly = activeOnly,
            sessions = AccessManager.currentSessions.size,
            filter = filter,
            failedOnly = failedOnly,
            before = before
        )
    }
}

/**
 * Logs a client off: ends the session of a login, which is named by the number of its entry in the login log (see
 * [LoginGuard]). The client has to log in again. For administrators only.
 *
 * @version 1.0.0
 */
class LogoffLoginHandler : PostRestHandler<SuccessStatus>, AccessManagedRestHandler {

    override val route = "login/logoff"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** Clients are logged off by administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    @OpenApi(
        summary = "Logs a client off: ends the session of the login with the given number in the login log, so that the client has to log in again. This is a method for administrators.",
        path = "/api/v2/login/logoff",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["User"],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiLoginLogoff::class)]),
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.POST]
    )
    override fun doPost(ctx: Context): SuccessStatus {
        val request = try {
            ctx.bodyAsClass(ApiLoginLogoff::class.java)
        } catch (e: Exception) {
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error!", ctx)
        }
        if (request.id <= 0) {
            throw ErrorStatusException(400, "Invalid parameters: the number of the login is missing.", ctx)
        }
        val own = ctx.sessionToken()
        if (AccessManager.sessionOf(own)?.loginId == request.id) {
            throw ErrorStatusException(400, "This is your own login. Use 'Logout' to end it.", ctx)
        }
        val by = AccessManager.sessionOf(own)?.username?.takeIf { it.isNotBlank() } ?: try {
            UserManager.get(id = ctx.userId())?.username
        } catch (e: Exception) {
            null
        }
        val why = "You have been logged off by an administrator. You need to log in again." to
            "this login was ended by an administrator${by?.let { " ('$it')" } ?: ""}"
        val (token, session) = AccessManager.endSessionOfLogin(request.id, own, why)
            ?: throw ErrorStatusException(404, "This client is not logged in anymore.", ctx)
        LoginGuard.ended(session.username, session.address ?: "unknown", ApiLoginOutcome.LOGGED_OFF, session.role, session.client, by = by)
        AuditLogger.logout(session.userId, AuditLogSource.REST, token)
        return SuccessStatus("'${session.username}' was logged off${session.address?.let { " ($it)" } ?: ""}.")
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
