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
    UNLOCKED,
    /** Not an attempt: an administrator has ended the session of a login, i.e., has logged that client off. */
    LOGGED_OFF,
    /**
     * Not an attempt: the session of a login was ended because the same user has logged in again, and the evaluation
     * the user takes part in limits the number of logins per user (see ApiRunProperties.loginsPerUser).
     */
    REPLACED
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
 * @param by For [ApiLoginOutcome.UNLOCKED] and [ApiLoginOutcome.LOGGED_OFF]: the name of the administrator who has
 * lifted the lock or logged the client off.
 * @param id The number of the entry; later entries have larger numbers. Entries from before there were numbers get
 * one when the log is read (below the first number there is).
 * @param note For [ApiLoginOutcome.REPLACED]: what has ended the session.
 * @param active For [ApiLoginOutcome.SUCCESS]: true, if the session of this login still exists, i.e., the client is
 * logged in. Stated when the log is handed out; it is not part of what is kept.
 * @param own True, if this is the login of whoever asks for the log.
 *
 * @version 1.1.0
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
    val by: String? = null,
    val id: Long? = null,
    val note: String? = null,
    val active: Boolean = false,
    val own: Boolean = false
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
 * @param attempts The attempts to log in that match the request, the latest first: the most recent ones or, if the
 * request asks for entries before a certain one, the most recent ones before that.
 * @param locks The locks that are in place at the moment.
 * @param total The number of attempts the server keeps.
 * @param maxAttempts The number of failed attempts after which logins are refused; 0 if they never are.
 * @param lockSeconds How long logins are refused then, in seconds.
 * @param now The time of the server (milliseconds), to tell how long a lock still lasts.
 * @param sessions The number of sessions there are at the moment, i.e., of clients that are logged in.
 * @param matching The number of entries the server keeps that match the request; [attempts] may be fewer because of
 * the limit of the request.
 * @param newer The number of matching entries that are more recent than [attempts]: 0, unless the request asks for
 * entries before a certain one.
 *
 * @version 1.2.0
 */
@Serializable
data class ApiLoginLog(
    val attempts: List<ApiLoginAttempt>,
    val locks: List<ApiLoginLock>,
    val total: Int,
    val maxAttempts: Int,
    val lockSeconds: Int,
    val now: Long,
    val sessions: Int = 0,
    val matching: Int,
    val newer: Int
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

/**
 * The request of an administrator to log a client off: to end the session of a login.
 *
 * @param id The number of the entry of the login in the login log (see [ApiLoginAttempt.id]).
 *
 * @version 1.0.0
 */
@Serializable
data class ApiLoginLogoff(val id: Long)
