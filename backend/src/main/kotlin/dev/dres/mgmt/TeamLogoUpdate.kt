package dev.dres.mgmt

import dev.dres.api.rest.types.evaluation.ApiLogoUpdate
import dev.dres.api.rest.types.evaluation.ApiTeamRename
import dev.dres.data.model.run.DbEvaluation
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.team.DbTeam
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.query
import java.io.ByteArrayInputStream

/**
 * Updates the logos of the teams of an evaluation from the evaluation template the evaluation was created from.
 *
 * An evaluation works with its own copy of its template, teams and logos included, made when the evaluation is
 * created. A logo that a team hands in later is added to the template; this brings it to an evaluation that exists
 * already. Nothing but logos is changed: the teams of an evaluation, their names and their members stay as they are.
 *
 * All methods require an ongoing transaction.
 */
object TeamLogoUpdate {

    /**
     * Finds the evaluation template an evaluation was created from.
     *
     * An evaluation knows the ID of its template since it is stored with it (see [DbEvaluation.sourceTemplateId]).
     * For an older evaluation, or if the template with that ID is gone, the template is the one that was created at
     * the same time as the template of the evaluation (the copy keeps that time, and it stays when the template is
     * renamed), or else the one with the same name. Each of the two only counts if it leads to exactly one template.
     *
     * @param evaluation The [DbEvaluation].
     * @return The [DbEvaluationTemplate], or null if it cannot be told which one it is.
     */
    fun sourceOf(evaluation: DbEvaluation): DbEvaluationTemplate? {
        val templates = DbEvaluationTemplate.query(DbEvaluationTemplate::instance eq false).asSequence().toList()
        evaluation.sourceTemplateId?.let { id ->
            templates.firstOrNull { it.id == id }?.let { return it }
        }
        val copy = evaluation.template
        copy.created?.millis?.let { created ->
            templates.filter { it.created?.millis == created }.singleOrNull()?.let { return it }
        }
        return templates.filter { it.name == copy.name }.singleOrNull()
    }

    /** A team with what it is compared by. */
    private class Side(val team: DbTeam) {
        val name: String = team.name
        val members: Set<String> = team.users.asSequence().map { it.id }.toSet()
        fun logo(): ByteArray? = this.team.logo?.use { it.readBytes() }?.takeIf { it.isNotEmpty() }
    }

    /**
     * Gives the teams of the evaluation the logos their teams have in the template, where these are other logos, and
     * reports what has been done and how the teams of the template differ from those of the evaluation.
     *
     * A team of the evaluation is the team of the template with the same name. If there is none, it is the team of
     * the template with the same members, or with the same name but for upper and lower case, provided there is
     * exactly one such team that no team of the evaluation has by name (the team has been renamed in the template).
     * A team without a logo in the template keeps the logo it has in the evaluation.
     *
     * @param evaluation The [DbEvaluation] whose teams are to receive the logos.
     * @param source The [DbEvaluationTemplate] to take the logos from (see [sourceOf]).
     * @return What has come of it.
     */
    fun update(evaluation: DbEvaluation, source: DbEvaluationTemplate): ApiLogoUpdate {
        val own = evaluation.template.teams.asSequence().map { Side(it) }.toList().sortedBy { it.name.lowercase() }
        val theirs = source.teams.asSequence().map { Side(it) }.toList().sortedBy { it.name.lowercase() }

        /* The teams that have the same name on both sides. */
        val byName = theirs.associateBy { it.name }
        val pairs = ArrayList<Pair<Side, Side>>()
        val left = ArrayList<Side>()
        for (team in own) {
            val other = byName[team.name]
            if (other != null) pairs.add(team to other) else left.add(team)
        }
        val paired = pairs.map { it.second.name }.toSet()
        val added = theirs.filter { it.name !in paired }.toMutableList()

        /* The teams that have been renamed in the template. */
        val renamed = ArrayList<Pair<Side, Side>>()
        for (team in left.toList()) {
            val other = (if (team.members.isNotEmpty()) added.filter { it.members == team.members }.singleOrNull() else null)
                ?: added.filter { it.name.equals(team.name, ignoreCase = true) }.singleOrNull()
                ?: continue
            renamed.add(team to other)
            left.remove(team)
            added.remove(other)
        }

        /* The logos. */
        val updated = ArrayList<String>()
        val unchanged = ArrayList<String>()
        val without = ArrayList<String>()
        for ((team, other) in (pairs + renamed).sortedBy { it.first.name.lowercase() }) {
            val logo = other.logo()
            val current = team.logo()
            when {
                logo == null -> if (current == null) without.add(team.name) else unchanged.add(team.name)
                current != null && current.contentEquals(logo) -> unchanged.add(team.name)
                else -> {
                    team.team.logo = ByteArrayInputStream(logo)
                    updated.add(team.name)
                }
            }
        }

        return ApiLogoUpdate(
            templateId = source.id,
            templateName = source.name,
            updated = updated,
            unchanged = unchanged,
            withoutLogo = without,
            onlyInEvaluation = left.map { it.name },
            onlyInTemplate = added.map { it.name },
            renamed = renamed.map { ApiTeamRename(it.first.name, it.second.name) },
            membersChanged = pairs.filter { it.first.members != it.second.members }.map { it.first.name }
        )
    }
}
