package dev.dres.api.rest.handler.evaluation.viewer

import dev.dres.data.model.run.TaskSubmissions
import dev.dres.data.model.run.AbstractInteractiveTask
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.*
import dev.dres.api.rest.handler.evaluation.client.AbstractEvaluationClientHandler
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.InteractiveRunManager
import dev.dres.run.RunExecutor
import dev.dres.run.RunManager
import dev.dres.utilities.extensions.isJudge
import dev.dres.utilities.extensions.isParticipant
import dev.dres.utilities.extensions.isViewer
import dev.dres.utilities.extensions.userId
import io.javalin.http.Context
import io.javalin.security.RouteRole
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.flatMapDistinct
import kotlinx.dnq.query.isEmpty
import kotlinx.dnq.query.isNotEmpty

/**
 * A [RestHandler] that provides basic functionality to query the state of [Evaluation]s. This is part of the internal DRES API.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
abstract class AbstractEvaluationViewerHandler: RestHandler, AccessManagedRestHandler {
    /** By default [AbstractEvaluationViewerHandler] can only be used by [ApiRole.VIEWER]. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.VIEWER)

    /** All [AbstractEvaluationClientHandler]s are part of the v1 API. */
    override val apiVersion = RestApi.LATEST_API_VERSION

    /**
     * Checks, if the task with the given template is over: it has been run, and every run of it has ended. A task that
     * is being run again is not over, even though an earlier run of it has ended.
     *
     * @param taskTemplateId The ID of the task template.
     * @param rac The [RunActionContext] of the request.
     * @return True, if the task is over.
     */
    protected fun InteractiveRunManager.isTaskOver(taskTemplateId: String, rac: RunActionContext): Boolean {
        val runs = this.tasks(rac).filter { it.taskTemplateId == taskTemplateId }
        return runs.isNotEmpty() && runs.all { it.status == ApiTaskStatus.ENDED }
    }

    /**
     * Returns the [RunManager] associated with the current [Context].
     *
     * @param ctx The request [Context]
     * @return [RunManager] or null
     */
    fun getEvaluationManager(ctx: Context, evaluationId: EvaluationId): InteractiveRunManager? {
        val run = RunExecutor.managerForId(evaluationId) ?: return null
        if (run !is InteractiveRunManager) return null
        if (ctx.isParticipant() && run.template.teams.flatMap { it.users }.none { it.id == ctx.userId() }) return null
        return run
    }

    /**
     * Returns the [RunManager] associated with the current [Context].
     *
     * @param ctx The request [Context]
     * @return [RunManager] or null
     */
    fun getRelevantManagers(ctx: Context): List<InteractiveRunManager> {
        val managers = RunExecutor.managers().filterIsInstance(InteractiveRunManager::class.java)
        return when {
            ctx.isParticipant() -> managers.filter { m ->
                m.template.teams.flatMap { it.users }.any { it.id == ctx.userId() }
            }
            ctx.isJudge() -> managers.filter { m -> m.template.judges.any { u -> u == ctx.userId() } }
            ctx.isViewer() -> managers.filter { m -> m.template.viewers.any{u -> u == ctx.userId()}}
            else -> managers
        }
    }

    /**
     * Returns the submissions of the given task as the user of the current session may see them.
     *
     * While a task runs, what was submitted is only for some to see:
     * - A participant gets the submissions of other teams without what was submitted (the media item and segment, or
     *   the text): only who has submitted when, and the verdict. Otherwise a participant could read the correct
     *   answers of the others from this list and submit them as their own.
     * - If the results of the task are hidden (task option HIDDEN_RESULTS), this goes for everybody.
     * A team always sees its own submissions. Once the task has ended, everybody sees everything.
     *
     * @param ctx The [Context] of the request.
     * @param manager The [InteractiveRunManager] of the evaluation.
     * @param task The task.
     * @return [List] of [ApiSubmission]s in the order of submission.
     */
    protected fun visibleSubmissions(ctx: Context, manager: InteractiveRunManager, task: AbstractInteractiveTask): List<ApiSubmission> {
        if (!this.othersHidden(ctx, manager, task)) return task.getSubmissions()
        return task.submissions.listFor(ownTeamIds(ctx, manager))
    }

    /**
     * Returns the JSON of [visibleSubmissions], as a response with that list has it. It is kept with the submissions
     * of the task, so that it does not have to be written for every single request (see TaskSubmissions.json).
     */
    protected fun visibleSubmissionsJson(ctx: Context, manager: InteractiveRunManager, task: AbstractInteractiveTask): ByteArray {
        if (!this.othersHidden(ctx, manager, task)) return task.submissions.json()
        return task.submissions.jsonFor(ownTeamIds(ctx, manager))
    }

    /**
     * Returns what the user of the current session may see of the submissions of the given task (see
     * [visibleSubmissions]) and has not received yet.
     *
     * @param since What the viewer has received last (see TaskSubmissions.changes); null for everything.
     */
    protected fun visibleSubmissionChanges(ctx: Context, manager: InteractiveRunManager, task: AbstractInteractiveTask, since: String?): TaskSubmissions.Changes
        = task.submissions.changes(since, if (this.othersHidden(ctx, manager, task)) ownTeamIds(ctx, manager) else null)

    /** True, if the user of the current session must not get to know what other teams have submitted for the given task (see [visibleSubmissions]). */
    private fun othersHidden(ctx: Context, manager: InteractiveRunManager, task: AbstractInteractiveTask): Boolean {
        if (!task.isRunning) return false
        if (ctx.isParticipant()) return true
        return manager.template.taskTypes.find { it.name == task.template.taskType }?.taskOptions?.contains(ApiTaskOption.HIDDEN_RESULTS) == true
    }

    /**
     * Returns the IDs of the teams in the given evaluation that the user of the current session is a member of.
     *
     * Used to show a team its own submissions while results are hidden from everybody else
     * (task option HIDDEN_RESULTS). Admins, judges and viewers are usually not members of a team.
     */
    protected fun ownTeamIds(ctx: Context, manager: InteractiveRunManager): Set<TeamId> {
        val userId = try {
            ctx.userId()
        } catch (e: Exception) {
            return emptySet()
        }
        return manager.template.teams.filter { team -> team.users.any { it.id == userId } }.mapNotNull { it.id }.toSet()
    }
}
