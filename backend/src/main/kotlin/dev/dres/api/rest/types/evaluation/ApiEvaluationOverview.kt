package dev.dres.api.rest.types.evaluation

import dev.dres.run.*
import kotlinx.serialization.Serializable

@Serializable
data class ApiEvaluationOverview(
    val state: RunManagerStatus,
    val teamOverviews: List<ApiTeamTaskOverview>,
    /** Number of submitted answer sets per verdict. */
    val verdicts: ApiVerdictCounts,
    /** Number of teams and users that have submitted at least once. */
    val activity: ApiActivityCounts
) {
    companion object {
        fun of(manager: InteractiveRunManager, verdicts: ApiVerdictCounts, activity: ApiActivityCounts): ApiEvaluationOverview {
            val teamOverviews = when (manager) {
                is InteractiveSynchronousRunManager -> {
                    val overview = manager.evaluation.taskRuns.asSequence().map { ApiTaskOverview(it) }.toList()
                    manager.template.teams.asSequence().map {
                        ApiTeamTaskOverview(it.teamId, overview)
                    }.toList()
                }
                is InteractiveAsynchronousRunManager -> {
                    manager.evaluation.taskRuns.groupBy { it.teamId }.map { (teamId, tasks) ->
                        val overview = tasks.map { ApiTaskOverview(it) }
                        ApiTeamTaskOverview(teamId, overview)
                    }
                }
                else -> throw IllegalStateException("Unsupported run manager type") //should never happen
            }

            return ApiEvaluationOverview(manager.status, teamOverviews, verdicts, activity)
        }
    }
}



