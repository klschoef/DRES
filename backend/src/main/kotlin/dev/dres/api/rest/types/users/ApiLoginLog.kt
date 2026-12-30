package dev.dres.api.rest.types.users

import kotlinx.serialization.Serializable

/**
 * How an attempt to log in has ended.
 *
 * @version 1.0.0
 */
enum class ApiLoginOutcome {
    /** The user is logged in. */
    SUCCESS,

    /** The user exists, the password was wrong. */
    WRONG_PASSWORD,

    /** There is no user with that name. */
    UNKNOWN_USER,

    /** Refused without looking at the password: there were too many failed attempts before. */
    LOCKED,

    /** Not an attempt: an administrator has lifted the lock. */
    UNLOCKED
}

/**
 * An attempt to log in, as the administrators see it in the login log. The password is never part of it.
 *
 * @param timestamp When the attempt was made (milliseconds).
 * @param username The user name that was entered (shortened if it was very long).
 * @param address The address of the computer the attempt came from, as the server sees it.
 * @param outcome How the attempt has ended.
 * @param role The role of the user, if there is a user with that name.
 * @param client What the client says it is (the header User-Agent, shortened).
 * @param repeats For [ApiLoginOutcome.LOCKED]: the number of attempts that were refused while the lock lasted; they
 * make one entry. Otherwise 1.
 * @param last For [ApiLoginOutcome.LOCKED] with several attempts: the time of the last one (milliseconds).
 * @param by For [ApiLoginOutcome.UNLOCKED]: the name of the administrator who has lifted the lock.
 *
 * @version 1.0.0
 */
@Serializable
data class ApiLoginAttempt(
    val timestamp: Long,
    val username: String,
    val address: String,
    val outcome: ApiLoginOutcome,
    val role: ApiRole? = null,
    val client: String? = null,
    val repeats: Int = 1,
    val last: Long? = null,
    val by: String? = null
)

/**
 * A user name for which logins from an address are refused at the moment.
 *
 * @param username The user name.
 * @param address The address the failed attempts came from. Logins from other addresses are not affected.
 * @param failures The number of failed attempts that have led to the lock.
 * @param since When logins were refused first (milliseconds).
 * @param until When the lock ends (milliseconds).
 *
 * @version 1.0.0
 */
@Serializable
data class ApiLoginLock(val username: String, val address: String, val failures: Int, val since: Long, val until: Long)

/**
 * The login log for the administrators.
 *
 * @param attempts The most recent attempts to log in, the latest first.
 * @param locks The locks that are in place at the moment.
 * @param total The number of attempts the server keeps; [attempts] may be fewer if a limit was requested.
 * @param maxAttempts The number of failed attempts after which logins are refused; 0 if they never are.
 * @param lockSeconds How long logins are refused then, in seconds.
 * @param now The time of the server (milliseconds), to tell how long a lock still lasts.
 *
 * @version 1.0.0
 */
@Serializable
data class ApiLoginLog(
    val attempts: List<ApiLoginAttempt>,
    val locks: List<ApiLoginLock>,
    val total: Int,
    val maxAttempts: Int,
    val lockSeconds: Int,
    val now: Long
)

/**
 * The request of an administrator to lift a lock.
 *
 * @param username The user name.
 * @param address The address the lock is for; null (or empty) to lift the locks for that user name for all addresses.
 *
 * @version 1.0.0
 */
@Serializable
data class ApiLoginUnlock(val username: String, val address: String? = null)
