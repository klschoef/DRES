package dev.dres.api.rest.types.judgement

/**
 * An entry in the overview of the submissions that wait for a verdict.
 *
 * Submissions of the same segment are judged together and form one entry.
 *
 * @param validator The ID of the validator the entry belongs to.
 * @param task The name of the task.
 * @param item The name of the submitted media item; null for a textual submission.
 * @param start Start of the submitted segment in milliseconds, if any.
 * @param end End of the submitted segment in milliseconds, if any.
 * @param users The names of the users who have submitted it.
 * @param teams The names of their teams.
 * @param waiting The time in milliseconds since the (first) submission.
 * @param judge The name of the judge who is looking at the entry; null if it waits for a judge.
 * @param judgeFor The time in milliseconds for which that judge has had the entry.
 * @param own True, if the user who asks is the judge who is looking at the entry.
 *
 * @version 1.0.0
 */
class ApiJudgementQueueEntry(
    val validator: String,
    val task: String,
    val item: String?,
    val start: Long?,
    val end: Long?,
    val users: List<String>,
    val teams: List<String>,
    val waiting: Long,
    val judge: String?,
    val judgeFor: Long?,
    val own: Boolean
)
