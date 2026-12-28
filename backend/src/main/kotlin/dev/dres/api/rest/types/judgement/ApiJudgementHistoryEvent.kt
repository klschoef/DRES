package dev.dres.api.rest.types.judgement

import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import kotlinx.serialization.Serializable

/** What can happen to a submission in judgement; see [ApiJudgementHistoryEvent]. */
@Serializable
enum class ApiJudgementHistoryType {
    /** The submission has joined the judgement queue. */
    QUEUED,

    /** A judge has been handed the submission. */
    TAKEN,

    /** The judge has not given a verdict in time: the submission is back in the queue. */
    RETURNED,

    /** A judge has given a verdict. */
    VERDICT,

    /** The submission has received a verdict without a judge, because the verdict for its segment (or one that overlaps enough) was known. */
    AUTOMATIC,

    /** A rule has taken the submission out of judgement (number of submissions per member, repeated item). */
    IGNORED,

    /** A judge has changed an earlier verdict. */
    REVISED,

    /** The submission has left judgement without a verdict from it. */
    REMOVED
}

/**
 * Something that has happened to submissions in the judgement of a task. The events of a task, in their order, are
 * the history of its judgement: they are stored (one per line) and can be replayed.
 *
 * @param sequence A number that increases from one event to the next.
 * @param timestamp When it has happened (milliseconds).
 * @param type What has happened.
 * @param answerSets The IDs of the answer sets it has happened to.
 * @param task The name of the task; stated with [ApiJudgementHistoryType.QUEUED].
 * @param user The name of the user who has submitted; with [ApiJudgementHistoryType.QUEUED].
 * @param team The name of the team of that user; with [ApiJudgementHistoryType.QUEUED].
 * @param item The name of the submitted media item, if any; with [ApiJudgementHistoryType.QUEUED].
 * @param start Start of the submitted segment in milliseconds, if any; with [ApiJudgementHistoryType.QUEUED].
 * @param end End of the submitted segment in milliseconds, if any; with [ApiJudgementHistoryType.QUEUED].
 * @param text The submitted text, if any; with [ApiJudgementHistoryType.QUEUED].
 * @param submitted The time of the submission in milliseconds; with [ApiJudgementHistoryType.QUEUED].
 * @param judge The name of the judge, if a judge was involved.
 * @param verdict The verdict, if there is one.
 *
 * @version 1.0.0
 */
@Serializable
data class ApiJudgementHistoryEvent(
    val sequence: Long,
    val timestamp: Long,
    val type: ApiJudgementHistoryType,
    val answerSets: List<String>,
    val task: String? = null,
    val user: String? = null,
    val team: String? = null,
    val item: String? = null,
    val start: Long? = null,
    val end: Long? = null,
    val text: String? = null,
    val submitted: Long? = null,
    val judge: String? = null,
    val verdict: ApiVerdictStatus? = null
)
