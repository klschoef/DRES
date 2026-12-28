package dev.dres.run.filter

import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.run.filter.basics.AbstractSubmissionFilter
import dev.dres.run.filter.basics.SubmissionFilter
import dev.dres.run.validation.MemberLimitRule
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.singleOrNull
import kotlinx.dnq.query.size

/**
 * A [SubmissionFilter] that checks that the maximum number of submissions has not been reached for the submitting team member and task.
 *
 * A submission counts once it has a verdict, correct or wrong. Submissions that are waiting for a verdict (judgement)
 * or that are ignored (undecidable) do not count; see [MemberLimitRule], which also takes care of the submissions that
 * are still waiting for a verdict when a member reaches the limit.
 *
 * @version 1.1.0
 */
class MaximumTotalPerTeamMemberFilter(private val limit: Int = PARAMETER_KEY_LIMIT_DEFAULT) : AbstractSubmissionFilter("Maximum number of submissions ($limit) exceeded for the team member.") {
    companion object {
        /** The name for the limit parameter. */
        val PARAMETER_KEY_LIMIT = "${DbSubmissionOption.LIMIT_TOTAL_PER_MEMBER.description}.limit"

        /** The default value for the limit parameter. */
        const val PARAMETER_KEY_LIMIT_DEFAULT = 10
    }

    /**
     * Constructor using the parameters map.
     *
     * @param parameters The parameters map.
     */
    constructor(parameters: Map<String, String>) : this(parameters[PARAMETER_KEY_LIMIT]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: PARAMETER_KEY_LIMIT_DEFAULT)

    /**
     * Tests the given [ApiClientSubmission] with this [SubmissionFilter] return true, if test succeeds.
     *
     * Requires an ongoing transaction!
     *
     * @param t The [ApiClientSubmission] to check.
     * @return True on success, false otherwise.
     */
    override fun test(t: ApiClientSubmission): Boolean {
        require(t.teamId != null) { "Submission ${t.submissionId} is not associated with a team. This is a programmer's error!" }
        require(t.userId != null) { "Submission ${t.submissionId} is not associated with a user. This is a programmer's error!" }

        for (answerSet in t.answerSets) {
            require(answerSet.taskId != null) { "Answer for submission ${t.submissionId} is not associated with a task." }
            val task = DbTask.filter { it.id eq answerSet.taskId }.singleOrNull() ?: throw IllegalStateException("The specified task ${answerSet.taskId} does not exist in the database.")
            if (MemberLimitRule.counted(task, t.teamId!!, t.userId!!) >= this.limit) {
                return false
            }
        }
        return true
    }
}
