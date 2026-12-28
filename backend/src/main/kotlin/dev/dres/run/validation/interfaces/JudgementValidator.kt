package dev.dres.run.validation.interfaces

import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.data.model.submissions.*
import dev.dres.run.validation.judged.ItemRange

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
     * Retrieves the next element to judge for the given judge; see [next].
     *
     * @param judge The ID of the user who is going to judge the element; null if unknown.
     */
    fun next(judge: String?): Pair<String, ApiAnswerSet>? = this.next()

    /**
     * Returns the elements that wait for a verdict: first those a judge is looking at, then the others in the
     * order in which they are handed out.
     */
    fun queued(): List<QueuedJudgement> = emptyList()

    /** The most recent verdicts of this [JudgementValidator], oldest first. */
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
    fun keepAlive(token: String): Boolean = false
}

/**
 * An element that waits for a verdict.
 *
 * @param range The [ItemRange] to judge.
 * @param answerSets The IDs of the answer sets that will receive the verdict (submissions of the same range).
 * @param judge The ID of the user who is looking at the element; null if the element waits for a judge.
 * @param since The time (in milliseconds) since which that judge has had the element.
 */
data class QueuedJudgement(val range: ItemRange, val answerSets: List<String>, val judge: String?, val since: Long?)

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
