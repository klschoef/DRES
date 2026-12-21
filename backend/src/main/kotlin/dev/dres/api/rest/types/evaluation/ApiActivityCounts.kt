package dev.dres.api.rest.types.evaluation

import kotlinx.serialization.Serializable

/**
 * How many of the teams and users of an evaluation have been active, i.e., have submitted at least once.
 *
 * Teams are counted as for the team scores (see dev.dres.run.score.TeamGrouping): teams whose names only differ in a
 * number at the end (e.g., "divexplore01" and "divexplore02") count as one team.
 *
 * @param activeTeams Number of teams with at least one submission.
 * @param teams Number of teams of the evaluation.
 * @param activeUsers Number of users with at least one submission.
 * @param users Number of users that are a member of a team of the evaluation.
 */
@Serializable
data class ApiActivityCounts(val activeTeams: Int, val teams: Int, val activeUsers: Int, val users: Int)
