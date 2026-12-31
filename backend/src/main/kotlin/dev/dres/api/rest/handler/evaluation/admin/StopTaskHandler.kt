package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.mgmt.EvaluationChanges
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.run.audit.ChangeLog
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.data.model.run.DbEvaluation
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import dev.dres.utilities.extensions.evaluationId
import dev.dres.utilities.extensions.sessionToken
import io.javalin.http.Context
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore

/**
 * [PostRestHandler] to abort the current task within an [DbEvaluation].

 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 2.0.0
 */
class StopTaskHandler : AbstractEvaluationAdminHandler(),
    PostRestHandler<SuccessStatus> {
    override val route: String = "evaluation/admin/{evaluationId}/task/abort"

    @OpenApi(
        summary = "Aborts the currently running task run. This is a method for admins.",
        path = "/api/v2/evaluation/admin/{evaluationId}/task/abort",
        methods = [HttpMethod.POST],
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam(
            "evaluationId",
            String::class,
            "The evaluation ID.",
            required = true,
            allowEmptyValue = false
        )],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): SuccessStatus {
        val evaluationId = ctx.evaluationId()
        val evaluationManager =
            getManager(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId not found", ctx)

        val rac = ctx.runActionContext()
        return try {
            val task = evaluationManager.currentTaskTemplate(rac)
            /* For the change log: how long the task has run by now. */
            val elapsed = try { evaluationManager.timeElapsed(rac) } catch (e: Exception) { null }
            evaluationManager.abortTask(rac)
            AuditLogger.taskEnd(evaluationManager.id, task.id!!, AuditLogSource.REST, ctx.sessionToken())
            ChangeLog.evaluation(ChangeLog.userOf(ctx), ApiChangeAction.STOPPED, evaluationManager.id, evaluationManager.name, "Task '${task.name}'", "aborted", fields = ChangeLog.fields {
                val run = evaluationManager.currentTask(rac)
                all(EvaluationChanges.task(evaluationManager, task, run?.duration))
                fact("How it ended", "Aborted by an administrator")
                /* A task that is aborted while it is being prepared (the countdown) has not run at all. */
                if (elapsed != null) fact("It ran for", if (elapsed >= 0L) EvaluationChanges.span(elapsed) else "0 s (aborted before its time began)")
                fact("Submissions", run?.getSubmissions()?.size)
            })
            SuccessStatus("Task '${evaluationManager.currentTaskTemplate(rac).name}' for evaluation $evaluationId was successfully aborted.")
        } catch (e: IllegalStateException) {
            throw ErrorStatusException(
                400,
                "Task '${evaluationManager.currentTaskTemplate(rac).name}' for evaluation $evaluationId could not be aborted because run is in the wrong state (state = ${evaluationManager.status}).",
                ctx
            )
        } catch (e: IllegalAccessError) {
            throw ErrorStatusException(403, e.message!!, ctx)
        }

    }
}
