package dev.dres.api.rest.types.judgement

import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus

/**
 * A verdict a judge has given and can still look at: what the judge has seen and how they have rated it. A verdict
 * sent for its token and validator changes it, as long as [changeable] says so.
 *
 * @param token The token of the judgement.
 * @param validator The ID of the validator of the judgement.
 * @param taskDescription The description of the task, as the judge has seen it.
 * @param answerSet What the judge has seen.
 * @param verdict The verdict of the judge.
 * @param current The status the submission has now. It differs from the verdict, if somebody else has changed it
 * since (an administrator).
 * @param time How long ago the verdict was given or changed last, in milliseconds.
 * @param others The number of other submissions that have their verdict from this judgement (the same segment, or
 * one that overlaps enough).
 * @param changeable True, if the judge can change the verdict: nobody else has changed it since.
 */
data class ApiOwnJudgement(
    val token: String,
    val validator: String,
    val taskDescription: String,
    val answerSet: ApiAnswerSet,
    val verdict: ApiVerdictStatus,
    val current: ApiVerdictStatus,
    val time: Long,
    val others: Int,
    val changeable: Boolean
)
