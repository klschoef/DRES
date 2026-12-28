package dev.dres.run.validation

import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.AnswerSetId
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.task.options.DbSubmissionOption
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.contains
import kotlinx.dnq.query.filter

/**
 * Implements the submission option [ApiSubmissionOption.LIMIT_TOTAL_PER_MEMBER]: the maximum number of submissions
 * of a team member for a task.
 *
 * A submission counts once it has a verdict, correct or wrong. Submissions that are still waiting for a verdict
 * (judgement) and submissions that are ignored ([DbVerdictStatus.UNDECIDABLE], e.g., by the [RepeatedItemRule]) do not
 * count. The limit is therefore applied at two points in time:
 * - when a submission arrives: it is rejected, if the member has reached the limit
 *   (see dev.dres.run.filter.MaximumTotalPerTeamMemberFilter),
 * - when a verdict arrives and the member reaches the limit with it: all submissions of the member for the task that
 *   are still waiting for a verdict are no longer judged; their status is [DbVerdictStatus.UNDECIDABLE]
 *   ([dropPendingIfReached]).
 *
 * All functions that take a database entity require an ongoing transaction.
 *
 * @version 1.0.0
 */
object MemberLimitRule {

    /** The key of the limit in the configuration of a task type. */
    const val LIMIT_KEY = "LIMIT_TOTAL_PER_MEMBER.limit"

    /** The limit, if the task type has the option but no (valid) limit. */
    const val DEFAULT_LIMIT = 10

    /**
     * Returns the limit of the given [ApiTaskType], or null if the number of submissions per member is not limited.
     *
     * @param taskType The [ApiTaskType] to check. May be null, in which case there is no limit.
     */
    fun limitOf(taskType: ApiTaskType?): Int? {
        if (taskType == null || !taskType.submissionOptions.contains(ApiSubmissionOption.LIMIT_TOTAL_PER_MEMBER)) {
            return null
        }
        return parse(taskType.configuration[LIMIT_KEY])
    }

    /**
     * Returns the limit for the task the given [DbAnswerSet] belongs to, or null if the number of submissions per
     * member is not limited for that task.
     *
     * @param answerSet The [DbAnswerSet] to check.
     */
    fun limitOf(answerSet: DbAnswerSet): Int? {
        val type = answerSet.task.template.taskGroup.type
        if (!type.submission.contains(DbSubmissionOption.LIMIT_TOTAL_PER_MEMBER)) {
            return null
        }
        return parse(type.configurations.asSequence().firstOrNull { it.key == LIMIT_KEY }?.value)
    }

    /** Reads the limit the same way the submission filter does. */
    private fun parse(value: String?): Int = value?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_LIMIT

    /**
     * Returns true, if a submission with the given [DbVerdictStatus] counts towards the limit: it does, if it is
     * correct or wrong.
     */
    fun counts(status: DbVerdictStatus): Boolean
        = status == DbVerdictStatus.CORRECT || status == DbVerdictStatus.WRONG

    /**
     * Returns the number of [DbAnswerSet]s of the given team member for the given [DbTask] that count towards the
     * limit.
     *
     * @param task The [DbTask].
     * @param teamId The ID of the team of the member.
     * @param userId The ID of the member.
     */
    fun counted(task: DbTask, teamId: String, userId: String): Int
        = ofMember(task, teamId, userId).count { counts(it.status) }

    /**
     * Returns the [DbAnswerSet]s of the given team member for the given [DbTask].
     *
     * The database is only asked for the answer sets of the team, which belongs to this evaluation; the member is
     * picked from those here. Asking the database for the member as well makes it go through all submissions that
     * user has ever made, in all evaluations, with every single submission.
     *
     * @param task The [DbTask].
     * @param teamId The ID of the team of the member.
     * @param userId The ID of the member.
     */
    fun ofMember(task: DbTask, teamId: String, userId: String): Sequence<DbAnswerSet>
        = task.answerSets.filter { it.submission.team.id eq teamId }.asSequence().filter { it.submission.user.id == userId }

    /**
     * Checks, if the member who made the given [DbAnswerSet] has reached the limit for the task of that [DbAnswerSet].
     *
     * @param answerSet The [DbAnswerSet] of the member.
     * @param limit The limit.
     */
    fun reached(answerSet: DbAnswerSet, limit: Int): Boolean
        = counted(answerSet.task, answerSet.submission.team.id, answerSet.submission.user.id) >= limit

    /**
     * If the member who made the given [DbAnswerSet] has reached the limit for the task of that [DbAnswerSet], marks
     * all [DbAnswerSet]s of that member for the task that are still waiting for a verdict as
     * [DbVerdictStatus.UNDECIDABLE].
     *
     * @param answerSet A [DbAnswerSet] of the member, usually the one that has just received its verdict.
     * @param limit The limit.
     * @return The [AnswerSetId]s of the [DbAnswerSet]s that are no longer to be judged.
     */
    fun dropPendingIfReached(answerSet: DbAnswerSet, limit: Int): List<AnswerSetId> {
        val answerSetId = answerSet.id
        val teamId = answerSet.submission.team.id
        val userId = answerSet.submission.user.id
        /* The given answer set is counted separately; it may be so new that a query does not return it yet. */
        val others = ofMember(answerSet.task, teamId, userId).filter { it.id != answerSetId }.toList()
        val counted = others.count { counts(it.status) } + (if (counts(answerSet.status)) 1 else 0)
        if (counted < limit) {
            return emptyList()
        }
        val pending = others.filter { it.status == DbVerdictStatus.INDETERMINATE }
        pending.forEach { it.status = DbVerdictStatus.UNDECIDABLE }
        return pending.map { it.id }
    }
}
