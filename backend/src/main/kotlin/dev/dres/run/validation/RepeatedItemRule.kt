package dev.dres.run.validation

import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.submissions.AnswerSetId
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.task.options.DbTaskOption
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.contains
import kotlinx.dnq.query.filter

/**
 * Implements the task option [ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER]:
 *
 * Once a team member has a correct submission for a media item (e.g., a video), all later submissions of that member
 * for the same media item in the same task are ignored. They are stored, but they are not validated (and thus not
 * sent to a judge) and their status is [DbVerdictStatus.UNDECIDABLE], which no scorer counts.
 *
 * The rule is applied at two points in time:
 * - when a submission arrives and the member already has a correct submission for the item ([hasCorrect]),
 * - when a verdict arrives later (judgement) and submissions the member made afterwards for the same item are still
 *   waiting for a verdict ([ignoreLaterPending]).
 *
 * All functions require an ongoing transaction.
 *
 * @version 1.0.0
 */
object RepeatedItemRule {

    /**
     * Returns true, if the rule is active for the given [ApiTaskType].
     *
     * @param taskType The [ApiTaskType] to check. May be null, in which case the rule is not active.
     */
    fun appliesTo(taskType: ApiTaskType?): Boolean
        = taskType?.taskOptions?.contains(ApiTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER) == true

    /**
     * Checks, if the member who made the given [DbAnswerSet] already has a correct [DbAnswerSet] for one of its
     * media items in the same task.
     *
     * @param answerSet The (new) [DbAnswerSet] to check.
     * @return True, if there is a correct [DbAnswerSet] of the same member for the same media item.
     */
    fun hasCorrect(answerSet: DbAnswerSet): Boolean {
        val items = itemIds(answerSet)
        if (items.isEmpty()) return false
        val answerSetId = answerSet.id
        val teamId = answerSet.submission.team.id
        val userId = answerSet.submission.user.id
        return answerSet.task.answerSets.filter {
            (it.status eq DbVerdictStatus.CORRECT) and (it.submission.team.id eq teamId) and (it.submission.user.id eq userId)
        }.asSequence().any { other ->
            other.id != answerSetId && itemIds(other).any { it in items }
        }
    }

    /**
     * Marks all [DbAnswerSet]s as [DbVerdictStatus.UNDECIDABLE] that the member who made the given, correct
     * [DbAnswerSet] submitted afterwards for the same media item and that are still waiting for a verdict.
     *
     * @param correct The [DbAnswerSet] that has become correct.
     * @return The [AnswerSetId]s of the [DbAnswerSet]s that are now ignored.
     */
    fun ignoreLaterPending(correct: DbAnswerSet): List<AnswerSetId> {
        val items = itemIds(correct)
        if (items.isEmpty()) return emptyList()
        val answerSetId = correct.id
        val teamId = correct.submission.team.id
        val userId = correct.submission.user.id
        val timestamp = correct.submission.timestamp
        val later = correct.task.answerSets.filter {
            (it.status eq DbVerdictStatus.INDETERMINATE) and (it.submission.team.id eq teamId) and (it.submission.user.id eq userId)
        }.asSequence().filter { other ->
            other.id != answerSetId && other.status == DbVerdictStatus.INDETERMINATE
                && other.submission.timestamp > timestamp && itemIds(other).any { it in items }
        }.toList()
        later.forEach { it.status = DbVerdictStatus.UNDECIDABLE }
        return later.map { it.id }
    }

    /**
     * Checks, if the given [DbAnswerSet] has been ignored by this rule, i.e., the rule is active for its task, it is
     * [DbVerdictStatus.UNDECIDABLE] and its member has a correct [DbAnswerSet] for the same media item.
     *
     * @param answerSet The [DbAnswerSet] to check.
     * @return True, if the [DbAnswerSet] has been ignored by this rule.
     */
    fun isIgnored(answerSet: DbAnswerSet): Boolean
        = answerSet.status == DbVerdictStatus.UNDECIDABLE
            && answerSet.task.template.taskGroup.type.options.contains(DbTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER)
            && hasCorrect(answerSet)

    /** Returns the IDs of the media items the given [DbAnswerSet] refers to. */
    private fun itemIds(answerSet: DbAnswerSet): Set<String>
        = answerSet.answers.asSequence().mapNotNull { it.item?.id }.toSet()
}
