package dev.dres.api.rest.types.judgement

/**
 * The answer to the verdict of a judge: that it has been taken, and what it has done to submissions other than the
 * one the judge has seen.
 *
 * @param description A message for the judge.
 * @param same The number of other submissions that have received the verdict with it: submissions of the same
 * segment and, with automatic rating by overlap, submissions in the queue whose segments overlap enough.
 * @param ignored The number of other submissions that have left the queue because a rule (a correct submission of
 * the user for the same video, or the limit of submissions per user) ignores them now.
 * @param returned The number of submissions that a rule had ignored because of the verdict that was changed, and
 * that have returned to judgement with the change. Always 0 for a first verdict.
 */
data class ApiJudgementResult(val description: String, val same: Int, val ignored: Int, val returned: Int = 0) {
    /** Always true; errors are answered with an ErrorStatus. */
    val status: Boolean = true
}
