package dev.dres.api.rest.types.judgement

import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus

/**
 * A verdict that a judge has given, for the activity display in the judgement view.
 *
 * @param id A number that increases from one verdict to the next.
 * @param age The time in milliseconds since the verdict.
 * @param judge The name of the judge; null if unknown.
 * @param users The names of the users whose submissions the judge has rated.
 * @param verdict The verdict.
 * @param automatic The number of further submissions that have received the verdict automatically, because they overlap with the rated one.
 * @param revised True, if the judge has changed an earlier verdict.
 * @param own True, if the user who asks is that judge.
 *
 * @version 1.0.0
 */
class ApiJudgementActivity(
    val id: Long,
    val age: Long,
    val judge: String?,
    val users: List<String>,
    val verdict: ApiVerdictStatus,
    val automatic: Int,
    val revised: Boolean,
    val own: Boolean
)
