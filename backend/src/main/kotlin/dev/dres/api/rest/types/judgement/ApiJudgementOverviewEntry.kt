package dev.dres.api.rest.types.judgement

import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus

/**
 * A submission in the overview of the judgement of an evaluation: one that waits for a verdict or that has just
 * received one.
 *
 * @param answerSet The ID of the answer set.
 * @param task The name of the task.
 * @param user The name of the user who has submitted it.
 * @param team The name of the team of that user.
 * @param item The name of the submitted media item, if any.
 * @param start Start of the submitted segment in milliseconds, if any.
 * @param end End of the submitted segment in milliseconds, if any.
 * @param text The submitted text, if any.
 * @param waiting The time in milliseconds for which it has been in judgement.
 * @param judge The name of the judge who is looking at it; null if it waits for a judge or has its verdict.
 * @param judgeFor The time in milliseconds for which that judge has had it.
 * @param verdict The verdict, once there is one.
 * @param how How the verdict came about: VERDICT (a judge), AUTOMATIC, IGNORED (by a rule) or REVISED (a judge has changed it).
 * @param by The name of the judge who has given the verdict, if it was a judge.
 * @param resolvedFor The time in milliseconds since the verdict.
 *
 * @version 1.0.0
 */
class ApiJudgementOverviewEntry(
    val answerSet: String,
    val task: String,
    val user: String,
    val team: String,
    val item: String?,
    val start: Long?,
    val end: Long?,
    val text: String?,
    val waiting: Long,
    val judge: String?,
    val judgeFor: Long?,
    val verdict: ApiVerdictStatus?,
    val how: ApiJudgementHistoryType?,
    val by: String?,
    val resolvedFor: Long?
)
