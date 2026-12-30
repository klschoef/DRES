package dev.dres.run.validation.interfaces

import com.fasterxml.jackson.annotation.JsonIgnore
import dev.dres.data.model.submissions.AnswerSetId
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.data.model.submissions.*

/**
 * A [AnswerSetValidator] that bases validation on human (manual) verdicts.
 *
 * This kind of [AnswerSetValidator]  is inherently asynchronous.
 *
 * @author Luca Rossetto
 * @author Ralph Gasser
 * @version 2.0.0
 */
interface JudgementValidator {
    /** unique id to identify the [JudgementValidator]*/
    val id: String

    /** The number of [DbSubmission]s that are currently pending a judgement. */
    val pending: Int

    /** The number of [DbSubmission]s which have not yet been presented to a judge */
    val open: Int

    /** Returns true, if this [JudgementValidator] has open [DbSubmission]s. */
    val hasOpen: Boolean
        get() = this.open > 0

    /** The template of the task this validator belongs to */
    val taskTemplate: ApiTaskTemplate

    /** The priority of this [JudgementValidator], higher priorities are represent by a higher number and consumers are expected to respect this */
    val priority: Int
        get() = 0
    /**
     * Retrieves and returns the next element that requires a verdict from this [JudgementValidator]'s internal queue.
     *
     * If such an element exists, then the [ApiAnswerSet] is returned alongside a unique token, that can be used to update the [ApiAnswerSet]'s [DbVerdictStatus].
     *
     * @return Optional [Pair] containing a string token and the [ApiAnswerSet] that should be judged.
     */
    fun next(): Pair<String, ApiAnswerSet>?

    /**
     * Places a verdict for the [Submission] identified by the given token.
     *
     * @param token The token used to identify the [Submission].
     * @param verdict The [DbVerdictStatus] assigned by the judge.
     */
    fun judge(token: String, verdict: ApiVerdictStatus)

    /**
     * Places a verdict for the element identified by the given token on behalf of the given judge.
     *
     * @param token The token used to identify the element.
     * @param verdict The verdict of the judge.
     * @param judge The ID of the user who has judged; null if unknown.
     */
    fun judge(token: String, verdict: ApiVerdictStatus, judge: String?) = this.judge(token, verdict)

    /**
     * Places a verdict as [judge] does, and tells what the verdict has done to submissions other than the one the
     * judge has seen.
     *
     * @param token The token used to identify the element.
     * @param verdict The verdict of the judge.
     * @param judge The ID of the user who has judged; null if unknown.
     * @return What the verdict has done to other submissions.
     */
    fun judgeWithOutcome(token: String, verdict: ApiVerdictStatus, judge: String?): JudgementOutcome {
        this.judge(token, verdict, judge)
        return JudgementOutcome.NONE
    }

    /**
     * Places the verdict of an administrator for a single answer set of the task of this [JudgementValidator], whether
     * it has a verdict already or still waits for one.
     *
     * The verdict stands as it is given (no rule turns it into something else). What follows from it is the same as
     * with a verdict of a judge: the rules are applied for the new verdict, and they are undone where the earlier
     * verdict was their reason (submissions of the same member that a rule has ignored return to judgement).
     *
     * @param answerSetId The ID of the answer set.
     * @param verdict The verdict of the administrator.
     * @param by The ID of the administrator; null if unknown.
     * @return What the verdict has done to other submissions; null, if this [JudgementValidator] does not take
     * care of overrides (the caller then sets the verdict itself).
     */
    fun overrideVerdict(answerSetId: AnswerSetId, verdict: ApiVerdictStatus, by: String?): JudgementOutcome? = null

    /**
     * The judgements of the given judge that can still be changed, most recent first.
     *
     * @param judge The ID of the judge.
     */
    fun judgedBy(judge: String): List<OwnJudgement> = emptyList()

    /** True, if the given token belongs to a judgement that has been made: a verdict with it changes that judgement. */
    fun isJudged(token: String): Boolean = false

    /**
     * Retrieves the next element to judge for the given judge; see [next].
     *
     * @param judge The ID of the user who is going to judge the element; null if unknown.
     */
    fun next(judge: String?): Pair<String, ApiAnswerSet>? = this.next()

    /**
     * Returns the submissions that are in judgement, in the order of their arrival: those that wait for a verdict
     * and, for a short time afterwards, those that have received one.
     */
    fun overview(): List<JudgementOverviewItem> = emptyList()

    /**
     * Takes note of an answer set that a rule has ignored when it was submitted, so that it never came to
     * judgement: the [overview] and the history of the judgement show it as ignored. Requires an ongoing transaction.
     *
     * @param answerSet The [DbAnswerSet] that has been ignored.
     */
    fun ignored(answerSet: DbAnswerSet) {}

    /**
     * The most recent verdicts of this [JudgementValidator], oldest first.
     *
     * Not part of what the audit log writes about a [JudgementValidator] with every judgement.
     */
    @get:JsonIgnore
    val events: List<JudgementEvent>
        get() = emptyList()

    /**
     * Rates the waiting elements that overlap sufficiently with an element that has a verdict already, if that kind
     * of automatic rating is switched on. Called when the setting changes.
     *
     * @return The number of submissions that have received a verdict.
     */
    fun rateOverlapping(): Int = 0

    /**
     * Signals that the judge who holds the given token is still working on the element, so that it is not handed
     * to another judge for another period.
     *
     * @param token The token used to identify the element.
     * @return True, if the element is still reserved for the holder of the token. False, if the token is unknown,
     * e.g., because the reservation has timed out and the element is back in the queue.
     */
    fun keepAlive(token: String): Boolean = this.keepAlive(token, true)

    /**
     * As [keepAlive], with the choice of only asking whether the element is still reserved.
     *
     * @param token The token used to identify the element.
     * @param extend True, to start the time the judge has for the verdict anew. False, to only ask.
     * @return True, if the element is still reserved for the holder of the token.
     */
    fun keepAlive(token: String, extend: Boolean): Boolean = false

    /**
     * Tells whether the element that was handed out with the given token has been taken from its judge because
     * an administrator has placed a verdict for it (see [judgeDirectly]).
     *
     * @param token The token used to identify the element.
     */
    fun superseded(token: String): Boolean = false

    /**
     * Places a verdict for answer sets that wait for one, without them having been handed out: this is how an
     * administrator rates submissions in the judgement overview.
     *
     * The verdict counts like the verdict of a judge. It is a verdict for the segment: the other answer sets of the
     * same segment receive it as well, later submissions of the segment take it over, and with automatic rating by
     * overlap so do segments that overlap enough. A segment a judge is looking at is taken from that judge.
     *
     * @param answerSets The IDs of the answer sets to rate. Those that do not wait for a verdict (anymore) are left alone.
     * @param verdict The verdict.
     * @param judge The ID of the user who places the verdict, if known.
     * @return What has been done.
     */
    fun judgeDirectly(answerSets: Collection<AnswerSetId>, verdict: ApiVerdictStatus, judge: String?): DirectJudgement = DirectJudgement(0, 0, emptyList(), emptyList())
}

/**
 * What the verdict of a judge has done to submissions other than the one the judge has seen; see
 * [JudgementValidator.judgeWithOutcome].
 *
 * @param same The number of other submissions that have received the verdict with it: submissions of the same
 * segment and, with automatic rating by overlap, submissions in the queue whose segments overlap enough.
 * @param ignored The number of other submissions that have left the queue without a verdict of a judge, because a
 * rule (repeated items, number of submissions per member) ignores them now. They are undecidable.
 * @param returned The number of submissions that a rule had ignored because of the verdict that was changed, and
 * that have returned to judgement with the change: they wait for a judge again, or have the verdict that is known
 * for their segment.
 */
data class JudgementOutcome(val same: Int, val ignored: Int, val returned: Int = 0) {
    companion object {
        /** Nothing has happened to other submissions. */
        val NONE = JudgementOutcome(0, 0, 0)
    }
}

/**
 * A judgement of a judge that can still be changed; see [JudgementValidator.judgedBy].
 *
 * @param token The token of the judgement: a verdict with it changes the judgement.
 * @param answerSet What the judge has seen.
 * @param verdict The verdict of the judge.
 * @param current The status the answer set has now; it differs from the verdict, if it was changed since (e.g., by an
 * administrator).
 * @param time When the verdict was given or changed last (milliseconds).
 * @param others The number of other answer sets that have the verdict from this judgement.
 */
data class OwnJudgement(val token: String, val answerSet: ApiAnswerSet, val verdict: ApiVerdictStatus, val current: ApiVerdictStatus, val time: Long, val others: Int)

/**
 * The outcome of [JudgementValidator.judgeDirectly].
 *
 * @param decided The number of the given answer sets that have been waiting for a verdict and are decided now.
 * @param ignored How many of these have not received the verdict, because a rule (repeated items, number of
 * submissions per member) has ignored them on the way.
 * @param tokens The tokens of the judgements that have been made, one per segment.
 * @param elements The answer sets the judgements were made for, one per segment (in the order of [tokens]).
 */
data class DirectJudgement(val decided: Int, val ignored: Int, val tokens: List<String>, val elements: List<AnswerSetId>)

/** What can happen to a submission in judgement; see [JudgementRecord]. */
enum class JudgementRecordType {
    /** The submission has joined the judgement queue. */
    QUEUED,

    /** A judge has been handed the submission. */
    TAKEN,

    /** The judge has not given a verdict in time: the submission is back in the queue. */
    RETURNED,

    /** A judge has given a verdict. */
    VERDICT,

    /** The submission has received a verdict without a judge: the verdict for its segment (or one that overlaps enough) was known. */
    AUTOMATIC,

    /** A rule has taken the submission out of judgement (number of submissions per member, repeated item). */
    IGNORED,

    /** A judge has changed an earlier verdict. */
    REVISED,

    /** The submission has left judgement without a verdict from it (e.g., it has failed or an administrator has set its verdict). */
    REMOVED
}

/**
 * A submission in judgement.
 *
 * @param answerSetId The ID of the answer set.
 * @param user The name of the user who has submitted it.
 * @param team The name of the team of that user.
 * @param item The name of the submitted media item, if any.
 * @param start Start of the submitted segment in milliseconds, if any.
 * @param end End of the submitted segment in milliseconds, if any.
 * @param text The submitted text, if any.
 * @param submitted The time of the submission in milliseconds.
 */
data class JudgedSubmission(val answerSetId: String, val user: String, val team: String, val item: String?, val start: Long?, val end: Long?, val text: String?, val submitted: Long)

/**
 * Something that has happened to submissions in judgement. The records of a task, in their order, tell the whole
 * story of its judgement; they are kept so that it can be replayed.
 *
 * @param type What has happened.
 * @param timestamp When it has happened (milliseconds).
 * @param answerSets The IDs of the answer sets it has happened to.
 * @param submission The submission, for [JudgementRecordType.QUEUED].
 * @param judge The name of the judge, if a judge was involved.
 * @param verdict The verdict, if there is one.
 */
data class JudgementRecord(
    val type: JudgementRecordType,
    val timestamp: Long,
    val answerSets: List<String>,
    val submission: JudgedSubmission? = null,
    val judge: String? = null,
    val verdict: ApiVerdictStatus? = null
)

/**
 * A submission in judgement as the overview shows it.
 *
 * @param submission The submission.
 * @param queued The time (in milliseconds) at which it has joined the queue.
 * @param judge The name of the judge who is looking at it; null if it waits for a judge.
 * @param judgeSince The time (in milliseconds) since which that judge has had it.
 * @param verdict The verdict, once there is one.
 * @param how How the verdict came about: [JudgementRecordType.VERDICT], [JudgementRecordType.AUTOMATIC], [JudgementRecordType.IGNORED] or [JudgementRecordType.REVISED].
 * @param by The name of the judge who has given the verdict, if it was a judge.
 * @param resolved The time (in milliseconds) of the verdict.
 */
data class JudgementOverviewItem(
    val submission: JudgedSubmission,
    val queued: Long,
    val judge: String?,
    val judgeSince: Long?,
    val verdict: ApiVerdictStatus?,
    val how: JudgementRecordType?,
    val by: String?,
    val resolved: Long?
)

/**
 * A verdict that has been given.
 *
 * @param id A number that increases from one verdict to the next.
 * @param timestamp The time of the verdict in milliseconds.
 * @param judge The name of the judge; null if unknown.
 * @param verdict The verdict.
 * @param users The names of the users whose submissions the judge has rated.
 * @param automatic The number of further submissions that have received the verdict automatically, because they overlap with the rated one.
 * @param revised True, if the judge has changed an earlier verdict.
 */
data class JudgementEvent(val id: Long, val timestamp: Long, val judge: String?, val verdict: ApiVerdictStatus, val users: List<String>, val automatic: Int, val revised: Boolean)
