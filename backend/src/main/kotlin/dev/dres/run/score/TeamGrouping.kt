package dev.dres.run.score

import dev.dres.data.model.template.team.TeamId

/**
 * Groups the teams of an evaluation by their name.
 *
 * In an evaluation in which every user takes part as a team of their own, the teams of the users that belong together
 * are named after their common team, followed by a number (e.g., "divexplore01" and "divexplore02" belong to
 * "divexplore"). The teams of such a group are scored individually (user score) and together (team score).
 *
 * @version 1.0.0
 */
object TeamGrouping {

    /**
     * Returns the name of the group the team with the given name belongs to, i.e., the name without its trailing number.
     *
     * @param teamName The name of the team, e.g., "divexplore01".
     * @return The name of the group, e.g., "divexplore". A name that consists of a number only is returned as it is.
     */
    fun groupName(teamName: String): String {
        val name = teamName.trim()
        val group = name.trimEnd { it.isDigit() }.trimEnd(' ', '-', '_', '.')
        return if (group.isEmpty()) name else group
    }

    /**
     * Maps every team to the representative of its group, which is the first team of the group in the given list.
     * The names of the groups are compared regardless of upper and lower case.
     *
     * @param teams The [TeamId]s and names of the teams of an evaluation.
     * @return Map of [TeamId] to the [TeamId] of the representative of its group.
     */
    fun representatives(teams: List<Pair<TeamId, String>>): Map<TeamId, TeamId> {
        val first = HashMap<String, TeamId>()
        return teams.associate { (teamId, name) ->
            teamId to first.getOrPut(groupName(name).lowercase()) { teamId }
        }
    }
}
