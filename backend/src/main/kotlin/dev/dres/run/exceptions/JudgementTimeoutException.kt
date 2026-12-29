package dev.dres.run.exceptions

/**
 * A [IllegalArgumentException] to throw whenever a [JudgementValidator] cannot judge due to a timeout.
 * In particular, this exception should be thrown to indicate the judgement
 * verdict received will not be applied, since it took too long.
 *
 * @author Loris Sauter
 * @version 1.0.0
 */
open class JudgementTimeoutException(msg: String) : IllegalArgumentException(msg)

/**
 * A [JudgementTimeoutException] for a verdict that will not be applied because an administrator has placed a
 * verdict for the submission while the judge was looking at it.
 *
 * @version 1.0.0
 */
class JudgementSupersededException(msg: String) : JudgementTimeoutException(msg)
