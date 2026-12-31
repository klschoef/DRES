package dev.dres.api.rest.handler.system

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.handler.RestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.users.ApiLoginOutcome
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.Password
import dev.dres.mgmt.admin.LoginGuard
import dev.dres.mgmt.admin.SingleLogin
import dev.dres.mgmt.admin.UserManager
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import dev.dres.utilities.extensions.createSessionToken
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.serialization.Serializable

/**
 * A [PostRestHandler] that handles user-requests to login.
 *
 * @version 1.0.0
 * @author Luca Rossetto
 */
class LoginHandler() : RestHandler, PostRestHandler<ApiUser> {

    override val route = "login"
    override val apiVersion = RestApi.LATEST_API_VERSION

    @Serializable
    data class LoginRequest(var username: String, var password: String)

    @OpenApi(
        summary = "Sets roles for session based on user account and returns a session cookie. After too many failed attempts, logins with that user name from that address are refused for a while (429).",
        path = "/api/v2/login",
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.POST],
        tags = ["User"],
        requestBody = OpenApiRequestBody([OpenApiContent(LoginRequest::class)]),
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiUser::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("429", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): ApiUser {

        /* Whatever cannot be read as a request to log in is an error of the caller (and not one of the server, which would be reported with all details in the log each time). */
        val loginRequest = try {
            ctx.bodyAsClass(LoginRequest::class.java)
        } catch (e: Exception) {
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error.", ctx)
        }

        val username = loginRequest.username.trim()
        val address = (ctx.req().remoteAddr ?: "unknown").removeSurrounding("[", "]")
        val client = ctx.header(Header.USER_AGENT)

        /* Attempts with the same user name from the same address are checked one after the other, so that each of them sees the failed ones before it. */
        val (user, loginId) = LoginGuard.oneAtATime(username, address) {

            /* After too many failed attempts, nothing is checked until the lock is over (see LoginGuard). */
            val locked = LoginGuard.lockedFor(username, address)
            if (locked > 0L) {
                LoginGuard.record(username, address, ApiLoginOutcome.LOCKED, client) { UserManager.get(username = username)?.role }
                ctx.header(Header.RETRY_AFTER, ((locked + 999L) / 1000L).toString())
                throw ErrorStatusException(
                    429,
                    "Too many failed login attempts. Logins as this user from your address are refused for another ${duration(locked)}.",
                    ctx,
                    true /* Not written to the general log for every attempt; the login log has it. */
                )
            }

            /* Validate login request. A password that is too short to be one cannot be right. */
            val match = try {
                UserManager.getMatchingApiUser(username, Password.Plain(loginRequest.password))
            } catch (e: IllegalArgumentException) {
                null
            }
            if (match == null) {
                val existing = UserManager.get(username = username)
                val failure = LoginGuard.failed(username, address)
                LoginGuard.record(username, address, if (existing != null) ApiLoginOutcome.WRONG_PASSWORD else ApiLoginOutcome.UNKNOWN_USER, client) { existing?.role }
                val left = failure.attemptsLeft
                val message = when {
                    failure.lockedFor > 0L -> "Invalid credentials. Too many failed attempts: logins as this user from your address are refused for ${duration(failure.lockedFor)}."
                    left != null && left <= 2 -> "Invalid credentials. Please try again! ($left more ${if (left == 1) "attempt" else "attempts"} before logins are refused for ${duration(LoginGuard.lockMs)}.)"
                    else -> "Invalid credentials. Please try again!"
                }
                /* The answer keeps this message (see RestApi). */
                ctx.attribute(RestApi.OWN_ERROR_MESSAGE, true)
                throw ErrorStatusException(401, message, ctx)
            }

            LoginGuard.succeeded(username, address)
            match to LoginGuard.record(username, address, ApiLoginOutcome.SUCCESS, client) { match.role }
        }

        val sessionToken = ctx.createSessionToken()

        /* The session knows the entry of its login in the login log, so that an administrator can log this client off from there. */
        AccessManager.registerUserForSession(sessionToken, user, address, client, loginId)
        AuditLogger.login(loginRequest.username, AuditLogSource.REST, sessionToken)

        /* One login per user: for the users of an evaluation that is set that way, this login ends the earlier ones of the user. */
        SingleLogin.afterLogin(user, sessionToken, address)

        //explicitly set cookie on login
        ctx.cookie(AccessManager.SESSION_COOKIE_NAME, sessionToken, AccessManager.SESSION_COOKIE_LIFETIME)

        user.sessionId = sessionToken
        return user

    }

    /** A time span in words, for a message to the user. */
    private fun duration(milliseconds: Long): String {
        val seconds = (milliseconds + 999L) / 1000L
        return when {
            seconds < 60L -> "$seconds s"
            seconds % 60L == 0L -> "${seconds / 60L} min"
            else -> "${seconds / 60L} min ${seconds % 60L} s"
        }
    }

}
