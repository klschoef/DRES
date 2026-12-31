package dev.dres.mgmt.admin

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.users.SessionToken
import dev.dres.api.rest.types.users.ApiLoginOutcome
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.run.RunManager
import dev.dres.run.RunManagerStatus
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import org.slf4j.LoggerFactory

/**
 * One login per user: for the users of an evaluation that is set that way (see ApiRunProperties.singleLogin, which is
 * the case unless it is switched off), the most recent login is the one that counts. When such a user logs in, the
 * sessions of the earlier logins of that user are ended; a client that was logged in before has to log in again, and
 * ends this one by doing so.
 *
 * The users of an evaluation are the members of its teams. Administrators are not affected, even if they are members
 * of a team: they run the event from several places at once. Judges and viewers are not members of teams.
 *
 * Every session that is ended this way is noted in the login log ([ApiLoginOutcome.REPLACED]), so that it can be
 * told why a client is not logged in anymore.
 *
 * @version 1.0.0
 */
object SingleLogin {

    private val LOGGER = LoggerFactory.getLogger(SingleLogin::class.java)

    /** What a client is told whose login was ended by a later login of the same user, and the same for the logs. */
    val REPLACED = "You have been logged off, because this user has logged in again elsewhere. Only the latest login of a user counts." to
        "this login was ended by a later login of the same user"

    /**
     * True, if the given user can be logged in once only at the moment: the user is no administrator and takes part
     * in an evaluation that is going on and allows one login per user.
     */
    fun appliesTo(user: ApiUser): Boolean {
        val userId = user.id ?: return false
        if (user.role == ApiRole.ADMIN) return false
        return AccessManager.getRunManagerForUser(userId).any { goingOn(it) && it.runProperties.singleLogin != false }
    }

    /**
     * To be called when a user has logged in: ends the sessions of the earlier logins of that user, if the user can be
     * logged in once only.
     *
     * @param user The user who has logged in.
     * @param session The [SessionToken] of the new login.
     * @param address The address the new login came from, for the login log.
     * @return The number of sessions that were ended.
     */
    fun afterLogin(user: ApiUser, session: SessionToken, address: String): Int = try {
        val userId = user.id
        if (userId == null || !appliesTo(user)) {
            0
        } else {
            val ended = AccessManager.endOlderSessions(userId, session, REPLACED)
            note(ended, "The user has logged in again, from $address; only the latest login of a user counts.")
            ended.size
        }
    } catch (e: Exception) {
        /* The login itself has succeeded and stays. */
        LOGGER.warn("Earlier logins of user '${user.username}' could not be ended: ${e.message}")
        0
    }

    /**
     * To be called when an evaluation begins to count for its users, or when its settings have changed: if it allows
     * one login per user, the latest session of each of its users is kept and the others are ended. Later logins are
     * handled as they arrive (see [afterLogin]).
     *
     * @param manager The [RunManager] of the evaluation.
     * @return The number of sessions that were ended.
     */
    fun enforce(manager: RunManager): Int = try {
        if (!goingOn(manager) || manager.runProperties.singleLogin == false) {
            0
        } else {
            val users = manager.template.teams.flatMap { it.users }.mapNotNullTo(HashSet()) { it.id }
            val ended = AccessManager.endAllButLatestSessions(users, REPLACED)
            note(ended, "Only the latest login of a user counts in evaluation '${manager.name}'; the user was logged in more than once.")
            ended.size
        }
    } catch (e: Exception) {
        LOGGER.warn("The logins of the users of evaluation '${manager.id}' could not be checked: ${e.message}")
        0
    }

    /** True, unless the evaluation has ended (it is still known for a moment after that). */
    private fun goingOn(manager: RunManager): Boolean = manager.status != RunManagerStatus.TERMINATED

    /** Notes the sessions that were ended in the login log and in the audit log. */
    private fun note(ended: List<Pair<SessionToken, AccessManager.Session>>, why: String) {
        for ((token, session) in ended) {
            LoginGuard.ended(session.username, session.address ?: "unknown", ApiLoginOutcome.REPLACED, session.role, session.client, note = why)
            AuditLogger.logout(session.userId, AuditLogSource.INTERNAL, token)
        }
    }
}
