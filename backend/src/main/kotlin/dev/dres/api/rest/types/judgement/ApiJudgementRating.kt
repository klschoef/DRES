package dev.dres.api.rest.types.judgement

import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus

/**
 * A verdict an administrator places for submissions that wait for one, from the judgement overview.
 *
 * @param answerSets The IDs of the answer sets to rate.
 * @param verdict The verdict: CORRECT, WRONG or UNDECIDABLE.
 *
 * @version 1.0.0
 */
data class ApiJudgementRating(val answerSets: List<String>, val verdict: ApiVerdictStatus)
