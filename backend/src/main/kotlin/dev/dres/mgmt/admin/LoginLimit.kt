package dev.dres.mgmt.admin

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.users.SessionToken
import dev.dres.api.rest.types.users.ApiLoginOutcome
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.UserId
import dev.dres.data.model.run.ApiRunProperties
import dev.dres.run.RunManager
import dev.dres.run.RunManagerStatus
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import org.slf4j.LoggerFactory

/**
 * The number of logins per user: an evaluation states how many logins each of its users can have at the same time
 * (see ApiRunProperties.loginsPerUser; one, unless set otherwise). The most recent logins are the ones that count:
 * when such a user logs in and has more logins than that, the sessions of the earliest ones are ended; a client that
 * was logged in before has to log in again, and ends another one by doing so.
 *
 * The users of an evaluation are the members of its teams. For a user of several evaluations that are going on, the
 * smallest of their numbers holds. Administrators are not affected, even if they are members of a team: they run the
 * event from several places at once. Judges and viewers are not members of teams.
 *
 * Every session that is ended this way is noted in the login log ([ApiLoginOutcome.REPLACED]), so that it can be
 * told why a client is not logged in anymore.
 *
 * @version 2.0.0
 */
object LoginLimit {

    private val LOGGER = LoggerFactory.getLogger(LoginLimit::class.java)

    /** "only the latest login of a user counts" / "only the latest 2 logins of a user count". */
    fun rule(limit: Int): String = if (limit == 1) "only the latest login of a user counts" else "only the latest $limit logins of a user count"

    /**
     * What a client is told whose login was ended by a later login of the same user, and the same for the logs.
     *
     * @param limit The number of logins the user can have.
     */
    fun replaced(limit: Int): Pair<String, String> =
        "You have been logged off, because this user has logged in again elsewhere. ${rule(limit).replaceFirstChar { it.uppercase() }}." to
            "this login was ended by a later login of the same user"

    /**
     * The number of logins the given [RunManager]s allow a user who takes part in all of them: the smallest of their
     * numbers, leaving out evaluations that have ended and those that allow any number.
     *
     * @return The number of logins; null, if there is no limit.
     */
    fun limitOf(managers: Collection<RunManager>): Int? = managers.mapNotNull { limitOf(it) }.minOrNull()

    /** The number of logins the given evaluation allows each of its users; null, if it has ended or allows any number. */
    fun limitOf(manager: RunManager): Int? {
        if (manager.status == RunManagerStatus.TERMINATED) return null /* It is still known for a moment after it has ended. */
        val logins = manager.runProperties.loginsPerUser ?: 1
        return if (logins <= ApiRunProperties.UNLIMITED_LOGINS) null else logins
    }

    /**
     * The number of logins the given user can have at the moment.
     *
     * @return The number of logins; null, if there is no limit: for an administrator, and for a user who takes part
     * in no evaluation that is going on and limits the logins.
     */
    fun limitFor(user: ApiUser): Int? {
        val userId = user.id ?: return null
        if (user.role == ApiRole.ADMIN) return null
        return limitOf(AccessManager.getRunManagerForUser(userId))
    }

    /**
     * To be called when a user has logged in: ends the sessions of the earliest logins of that user, if the user has
     * more logins now than they can have.
     *
     * @param user The user who has logged in.
     * @param session The [SessionToken] of the new login.
     * @param address The address the new login came from, for the login log.
     * @return The number of sessions that were ended.
     */
    fun afterLogin(user: ApiUser, session: SessionToken, address: String): Int = try {
        val userId = user.id
        val limit = limitFor(user)
        if (userId == null || limit == null) {
            0
        } else {
            val ended = AccessManager.endSessionsBeyond(mapOf(userId to limit)) { replaced(it) }
            note(ended, "The user has logged in again, from $address; ${rule(limit)}.")
            ended.size
        }
    } catch (e: Exception) {
        /* The login itself has succeeded and stays. */
        LOGGER.warn("Earlier logins of user '${user.username}' could not be ended: ${e.message}")
        0
    }

    /**
     * To be called when an evaluation begins to count for its users, or when its settings have changed: of the
     * sessions of each of its users, the latest ones are kept, as many as the user can have, and the others are
     * ended. Later logins are handled as they arrive (see [afterLogin]).
     *
     * @param manager The [RunManager] of the evaluation.
     * @return The number of sessions that were ended.
     */
    fun enforce(manager: RunManager): Int = try {
        val own = limitOf(manager)
        if (own == null) {
            0
        } else {
            /* A user may take part in another evaluation that allows fewer logins; each evaluation is asked once. */
            val limits = HashMap<String, Int?>()
            val keep = HashMap<UserId, Int>()
            manager.template.teams.flatMap { it.users }.mapNotNull { it.id }.distinct().forEach { userId ->
                val others = AccessManager.getRunManagerForUser(userId).mapNotNull { other ->
                    if (other.id == manager.id) own else limits.getOrPut(other.id) { limitOf(other) }
                }
                keep[userId] = minOf(own, others.minOrNull() ?: own)
            }
            var count = 0
            /* One number of logins at a time, so that each note says what holds for its user. */
            keep.entries.groupBy({ it.value }, { it.key }).forEach { (limit, users) ->
                val ended = AccessManager.endSessionsBeyond(users.associateWith { limit }) { replaced(it) }
                val where = if (limit == own) "evaluation '${manager.name}'" else "another evaluation the user takes part in"
                note(ended, "${rule(limit).replaceFirstChar { it.uppercase() }} in $where; the user had more logins than that.")
                count += ended.size
            }
            count
        }
    } catch (e: Exception) {
        LOGGER.warn("The logins of the users of evaluation '${manager.id}' could not be checked: ${e.message}")
        0
    }

    /** Notes the sessions that were ended in the login log and in the audit log. */
    private fun note(ended: List<Pair<SessionToken, AccessManager.Session>>, why: String) {
        for ((token, session) in ended) {
            LoginGuard.ended(session.username, session.address ?: "unknown", ApiLoginOutcome.REPLACED, session.role, session.client, note = why)
            AuditLogger.logout(session.userId, AuditLogSource.INTERNAL, token)
        }
    }
}
