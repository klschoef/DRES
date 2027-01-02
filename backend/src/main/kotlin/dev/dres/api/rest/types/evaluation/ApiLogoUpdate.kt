package dev.dres.api.rest.types.evaluation

import kotlinx.serialization.Serializable

/**
 * A team of an evaluation that has another name in the evaluation template by now.
 *
 * @param from The name of the team in the evaluation.
 * @param to The name of the team in the evaluation template.
 */
@Serializable
data class ApiTeamRename(val from: String, val to: String)

/**
 * What has come of updating the logos of the teams of an evaluation from its evaluation template (see
 * [dev.dres.mgmt.TeamLogoUpdate]).
 *
 * An evaluation has its own copy of the teams of its template, made when the evaluation was created. Only the logos
 * of that copy are ever updated; how the teams of the template differ otherwise is reported, so that an
 * administrator can be warned.
 *
 * @param templateId The ID of the evaluation template the logos have been taken from.
 * @param templateName The name of that evaluation template.
 * @param updated The teams (by their names in the evaluation) that have received another logo.
 * @param unchanged The teams whose logo already was the one of the template.
 * @param withoutLogo The teams that have no logo, neither in the evaluation nor in the template.
 * @param onlyInEvaluation The teams of the evaluation that the template does not have (anymore).
 * @param onlyInTemplate The teams of the template that the evaluation does not have.
 * @param renamed The teams that have another name in the template by now. They are recognised by their members, or by a name that only differs in upper and lower case; their logos are updated like those of the other teams.
 * @param membersChanged The teams that have other members in the template by now.
 */
@Serializable
data class ApiLogoUpdate(
    val templateId: String,
    val templateName: String,
    val updated: List<String> = emptyList(),
    val unchanged: List<String> = emptyList(),
    val withoutLogo: List<String> = emptyList(),
    val onlyInEvaluation: List<String> = emptyList(),
    val onlyInTemplate: List<String> = emptyList(),
    val renamed: List<ApiTeamRename> = emptyList(),
    val membersChanged: List<String> = emptyList()
)
