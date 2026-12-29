package dev.dres.api.rest.types.judgement

/**
 * Sent by the judgement view while a judge is working on a judgement request, so that the submission stays reserved
 * for that judge.
 *
 * @param token The token of the [ApiJudgementRequest] the judge is working on.
 * @param validator The ID of the validator the [ApiJudgementRequest] came from.
 * @param extend True (the default), to start the time the judge has for the verdict anew, which the judgement view
 * does while the judge is active. False, to only ask whether the submission is still reserved for the judge.
 *
 * @version 1.1.0
 */
data class ApiJudgementKeepAlive(val token: String, val validator: String, val extend: Boolean = true)
