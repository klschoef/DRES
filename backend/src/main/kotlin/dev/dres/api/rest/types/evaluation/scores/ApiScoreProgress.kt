package dev.dres.api.rest.types.evaluation.scores

import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.TaskId
import dev.dres.data.model.template.team.TeamId

/**
 * How the scores of a task developed in the course of the task, for its best users or teams. This is what the
 * viewers show as the winner animation: at the end of a task and, on request, for a task that is still running (the
 * scores as they stand at that moment).
 *
 * @param evaluationId The ID of the evaluation.
 * @param taskId The ID of the task (run).
 * @param taskName The name of the task.
 * @param taskGroup The name of the task group of the task.
 * @param enabled False, if the evaluation is set not to show the winner animation; nothing is listed then.
 * @param team True, if the entries are teams (users whose names only differ in their trailing number, scored
 * together); false, if they are the users, i.e., the teams of the evaluation as they are.
 * @param duration The time the task ran for, in milliseconds; for a task that is still running, the time it has
 * been running for.
 * @param pending The number of submissions of the task that have no verdict yet. While there are any, the scores of
 * the task are not final.
 * @param scored The number of users or teams with a score above zero in the task.
 * @param series The best users or teams of the task, the best first; only those with a score above zero.
 * @param running True, if the task was still running when this was compiled: the scores are those of that moment
 * and not the result of the task.
 *
 * @version 1.1.0
 */
data class ApiScoreProgress(
    val evaluationId: EvaluationId,
    val taskId: TaskId,
    val taskName: String,
    val taskGroup: String,
    val enabled: Boolean,
    val team: Boolean,
    val duration: Long,
    val pending: Int,
    val scored: Int,
    val series: List<ApiScoreProgressSeries>,
    val running: Boolean = false
)

/**
 * How the score of a user or team developed in the course of a task.
 *
 * @param teamId The ID of the team of the evaluation; for a team of several users, that of its first user. Colour
 * and logo are those of this team.
 * @param name The name to display: that of the team of the evaluation or, for a team of several users, the name the
 * users have in common.
 * @param rank The rank in the task; users or teams with the same score share a rank.
 * @param score The score in the task.
 * @param steps The changes in the course of the task, in the order of time. Before the first of them, there was no
 * submission and the score was zero.
 */
data class ApiScoreProgressSeries(
    val teamId: TeamId,
    val name: String,
    val rank: Int,
    val score: Double,
    val steps: List<ApiScoreProgressStep>
)

/**
 * What a user or team had from a moment of a task on.
 *
 * @param time The moment, in milliseconds since the start of the task.
 * @param score The score.
 * @param correct The number of correct submissions so far.
 * @param wrong The number of wrong submissions so far.
 */
data class ApiScoreProgressStep(val time: Long, val score: Double, val correct: Int, val wrong: Int)
