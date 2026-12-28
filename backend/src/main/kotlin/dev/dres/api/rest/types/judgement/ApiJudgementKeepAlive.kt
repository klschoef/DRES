package dev.dres.api.rest.types.judgement

/**
 * Sent by the judgement view while a judge is working on a judgement request, so that the submission stays reserved
 * for that judge.
 *
 * @param token The token of the [ApiJudgementRequest] the judge is working on.
 * @param validator The ID of the validator the [ApiJudgementRequest] came from.
 *
 * @version 1.0.0
 */
data class ApiJudgementKeepAlive(val token: String, val validator: String)
