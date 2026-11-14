package dev.dres.api.rest.handler.users

import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.DbUser
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore

/**
 * An [AbstractUserHandler] to show [DbUser] details.
 *
 * @author Loris Sauter
 * @version 2.0.0
 */
class UserDetailsHandler() : AbstractUserHandler(), GetRestHandler<ApiUser>, AccessManagedRestHandler {
    override val route = "user/{userId}"

    /** [UserDetailsHandler] requires a login; only [ApiRole.ADMIN] can look up users other than themselves. */
    override val permittedRoles = setOf(ApiRole.VIEWER, ApiRole.PARTICIPANT, ApiRole.JUDGE, ApiRole.ADMIN)

    @OpenApi(
        summary = "Gets details of the user with the given id.",
        path = "/api/v2/user/{userId}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [
            OpenApiParam("userId", String::class, "User's UID", required = true)
        ],
        tags = ["User"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiUser::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)], description = "If the caller is not allowed to view the user."),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)], description = "If the user could not be found."),
            OpenApiResponse("500", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiUser {
        val user = userFromContext(ctx)
        val caller = userFromSession(ctx)
        if (caller.role != ApiRole.ADMIN && caller.id != user.id) {
            throw ErrorStatusException(403, "You do not have permissions to view user (${user.id}).", ctx)
        }
        return user
    }


}
