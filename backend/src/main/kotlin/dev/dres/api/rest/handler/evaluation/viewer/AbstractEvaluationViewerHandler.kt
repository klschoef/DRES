package dev.dres.api.rest.handler.evaluation.viewer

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
