package dev.dres.api.rest.handler.submission

import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLog
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.data.model.run.RunActionContext
import dev.dres.run.InteractiveRunManager
import dev.dres.run.RunExecutor
import dev.dres.run.RunManager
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
 * What was submitted is left out for tasks that hide their results (task option HIDDEN_RESULTS) while they are
 * running: the answers of such a task stay hidden from administrators too until the task has ended, here as in the
 * list of the submissions of a task.
 *
 * @version 1.0.0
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

        /**
         * Returns the IDs of the tasks whose results are hidden at the moment: tasks of a type with the task option
         * HIDDEN_RESULTS that are running.
         *
         * @param managers The [RunManager]s of the evaluations that are known to the server.
         */
        fun hiddenTasks(managers: Collection<RunManager> = RunExecutor.managers()): Set<String> {
            val hidden = HashSet<String>()
            for (manager in managers) {
                if (manager !is InteractiveRunManager) continue
                try {
                    val types = manager.template.taskTypes.filter { it.taskOptions.contains(ApiTaskOption.HIDDEN_RESULTS) }.map { it.name }.toSet()
                    if (types.isEmpty()) continue
                    /* Whether a task is running is only asked for the tasks of these types, since it is looked up. */
                    for (task in manager.tasks(RunActionContext.INTERNAL)) {
                        if (task.template.taskType in types && task.isRunning) hidden.add(task.taskId)
                    }
                } catch (e: Exception) {
                    /* An evaluation that cannot be asked right now (e.g., it is just being ended). */
                }
            }
            return hidden
        }
    }

    @OpenApi(
        summary = "Returns the submission log: the most recent attempts to submit, with what became of them (taken with a verdict, or rejected with the reason). This is a method for administrators.",
        path = "/api/v2/submission/log",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Submission"],
        queryParams = [
            OpenApiParam("limit", Int::class, "The number of entries to return at most (the most recent ones that match), up to 5000. Default: 500.", required = false),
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
        return SubmissionLog.log(limit, filter, rejectedOnly, hiddenTasks())
    }
}
