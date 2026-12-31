package dev.dres.api.rest

import io.javalin.http.HandlerType
import dev.dres.api.rest.handler.users.SessionToken
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.admin.UserId
import dev.dres.run.RunManager
import dev.dres.utilities.extensions.sessionToken
import io.javalin.security.RouteRole
import io.javalin.http.Context
import io.javalin.http.Handler
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.flatMapDistinct
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.collections.HashMap
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 *
 */
object AccessManager {

    const val SESSION_COOKIE_NAME = "SESSIONID"
    const val SESSION_COOKIE_LIFETIME = 60 * 60 * 24 //a day

    val SESSION_TOKEN_CHAR_POOL : List<Char> = ('a'..'z') + ('A'..'Z') + ('0'..'9') + '-' + '_'
    const val SESSION_TOKEN_LENGTH = 32

    fun manage(handler: Handler, ctx: Context, permittedRoles: Set<RouteRole>) {
        when {
            permittedRoles.isEmpty() -> handler.handle(ctx) //fallback in case no roles are set, none are required
            permittedRoles.contains(ApiRole.ANYONE) -> handler.handle(ctx)
            rolesOfSession(ctx.sessionToken()).any { it in permittedRoles } -> handler.handle(ctx)
            else -> ctx.status(401)
        }
    }

    fun hasAccess(ctx: Context): Boolean {
        val permittedRoles = ctx.routeRoles()
        return when {
            permittedRoles.isEmpty() -> true
            permittedRoles.contains(ApiRole.ANYONE) -> true
            rolesOfSession(ctx.sessionToken()).any { it in permittedRoles } -> true
            else -> false
        }
    }

    /**
     * Checks, if a request uses the login of an administrator or judge from a page of another website.
     *
     * A browser attaches the session cookie to every request to this server, also to requests that a page of any other
     * website makes while the user has it open (the API answers such requests, so that retrieval tools that run in a
     * browser can submit). Without this check, such a page could act as the administrator who happens to be logged in
     * in the same browser: read the evaluation templates with all targets, change verdicts, create users.
     *
     * Browsers state where a request comes from (header Sec-Fetch-Site). A request from another website that relies
     * on the cookie of an administrator or judge is refused. Not affected are
     * - the pages of DRES itself (same site),
     * - requests that state the session as a parameter (whoever knows it is entitled to use it),
     * - participants and viewers, whose tools may use their login from a page of their own,
     * - following a link to this server (the other page does not get to see the answer),
     * - anything that is not a browser.
     *
     * @param ctx The [Context] of the request.
     * @return True, if the request is to be refused.
     */
    fun isCrossSiteUseOfPrivilegedSession(ctx: Context): Boolean {
        if (!"cross-site".equals(ctx.header("Sec-Fetch-Site"), ignoreCase = true)) return false
        if (ctx.queryParam("session") != null) return false
        if ("navigate".equals(ctx.header("Sec-Fetch-Mode"), ignoreCase = true) && ctx.method() == HandlerType.GET) return false
        val roles = rolesOfSession(ctx.cookie(SESSION_COOKIE_NAME))
        return roles.contains(ApiRole.ADMIN) || roles.contains(ApiRole.JUDGE)
    }

    /** An internal [ConcurrentHashMap] that maps [SessionToken]s to [ApiRole]s. */
    private val sessionRoleMap = HashMap<SessionToken, MutableSet<ApiRole>>()

    /** An internal [ConcurrentHashMap] that maps [SessionToken]s to [UserId]s. */
    private val sessionUserMap = HashMap<SessionToken, UserId>()

    /**
     * What is known about a session: who has logged in with it, when and from where. For the server only; the token of
     * a session is the key to it and is never handed out with any of this.
     *
     * @param userId The ID of the user.
     * @param username The name of the user.
     * @param role The role of the user.
     * @param address The address the login came from.
     * @param client What the client said it is (header User-Agent).
     * @param since When the user logged in (milliseconds).
     * @param order The place of the login among all logins since the server was started: a later login has a larger one.
     * @param loginId The number of the entry of the login in the login log, if it has one.
     */
    class Session(val userId: UserId, val username: String, val role: ApiRole, val address: String?, val client: String?, val since: Long, val order: Long, val loginId: Long?)

    /** An internal map of what is known about the sessions, by [SessionToken]. */
    private val sessionInfoMap = HashMap<SessionToken, Session>()

    /** The number of logins since the server was started. */
    private var logins = 0L

    /**
     * What is remembered of a session that was ended from outside (by an administrator, or by a later login of the same
     * user), so that its client can be told why it is not logged in anymore.
     *
     * @param username The name of the user whose session it was.
     * @param message What the client is told.
     * @param note The same for the logs of the administrators.
     */
    class Ended(val username: String, val message: String, val note: String)

    /** The sessions that were ended from outside, the most recent [MAX_ENDED] of them. In memory only. */
    private val endedSessions = object : LinkedHashMap<SessionToken, Ended>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SessionToken, Ended>?): Boolean = this.size > MAX_ENDED
    }

    /** The number of sessions that were ended from outside that are remembered. */
    const val MAX_ENDED = 2000

    /** Map keeping track of all [RunManager]s a specific user is eligible for. */
    private val usersToRunMap = HashMap<UserId,MutableSet<RunManager>>()

    /** A [Set] of all [SessionToken]s. */
    val currentSessions: Set<SessionToken>
        get() = this.locks.read { Collections.unmodifiableSet(this.sessionUserMap.keys) }

    /** A [ReentrantReadWriteLock] that mediates access to maps. */
    private val locks = ReentrantReadWriteLock()

    /**
     * Registers a [DbUser] for a given [SessionToken]. Usually happens upon login.
     *
     * @param sessionId The [SessionToken] to register the [DbUser] for.
     * @param user The [DbUser] to register.
     * @param address The address the login came from, if known.
     * @param client What the client said it is, if it did.
     * @param loginId The number of the entry of the login in the login log, if it has one.
     */
    fun registerUserForSession(sessionId: String, user: ApiUser, address: String? = null, client: String? = null, loginId: Long? = null) = this.locks.write {
        require(user.id != null) { "Can only register user with userId for session. This is a programmer's error!"}
        /* The roles of a session are always replaced: a session must never keep the roles of a user that was logged in before. */
        this.sessionUserMap[sessionId] = user.id
        this.endedSessions.remove(sessionId)
        this.sessionInfoMap[sessionId] = Session(user.id, user.username ?: "", user.role ?: ApiRole.VIEWER, address, client, System.currentTimeMillis(), ++this.logins, loginId)
        this.sessionRoleMap[sessionId] = mutableSetOf(*
            when(user.role) {
                ApiRole.ADMIN -> arrayOf(ApiRole.VIEWER, ApiRole.PARTICIPANT, ApiRole.JUDGE, ApiRole.ADMIN)
                ApiRole.JUDGE -> arrayOf(ApiRole.VIEWER, ApiRole.JUDGE)
                ApiRole.PARTICIPANT -> arrayOf(ApiRole.VIEWER, ApiRole.PARTICIPANT)
                ApiRole.VIEWER -> arrayOf(ApiRole.VIEWER)
                else -> throw IllegalStateException("Role held by user is unknown!")
            }
        )
    }

    /**
     * Deregisters a [DbUser] for a given [SessionToken]. Usually happens upon logout.
     *
     * @param sessionId The [SessionToken] to register the [DbUser] for.
     */
    fun deregisterUserSession(sessionId: String) = this.locks.write {
        this.sessionRoleMap.remove(sessionId)
        this.sessionInfoMap.remove(sessionId)
        this.sessionUserMap.remove(sessionId)
    }

    /**
     * Returns what is known about the session with the given [SessionToken].
     *
     * @param sessionId The [SessionToken] to query.
     * @return The [Session]; null if nobody is logged in with it (or nothing was noted when they did).
     */
    fun sessionOf(sessionId: String?): Session? = this.locks.read {
        this.sessionInfoMap[sessionId]
    }

    /** The numbers of the entries of the login log whose sessions exist, i.e., of the logins that have not ended. */
    fun activeLogins(): Set<Long> = this.locks.read {
        this.sessionInfoMap.values.mapNotNullTo(HashSet()) { it.loginId }
    }

    /**
     * Why the session with the given [SessionToken] does not exist anymore, if it was ended from outside: by an
     * administrator, or by a later login of the same user.
     *
     * @param sessionId The [SessionToken] to query.
     * @return What is remembered of the session; null, if it exists, never existed, was ended by its own client (logout)
     * or is from before the server was started.
     */
    fun whyEnded(sessionId: String?): Ended? = this.locks.read {
        if (sessionId == null) null else this.endedSessions[sessionId]
    }

    /**
     * Ends the session of the login with the given number in the login log: the client is logged off and has to log
     * in again.
     *
     * @param loginId The number of the entry of the login in the login log.
     * @param unless A [SessionToken] whose session is not ended (the one of whoever asks).
     * @param why What the client is told when it uses the session again, and the same for the logs; null for nothing.
     * @return The token and the [Session] that was ended; null, if there is no such session, or if it is the one that
     * is not to be ended.
     */
    fun endSessionOfLogin(loginId: Long, unless: SessionToken? = null, why: Pair<String, String>? = null): Pair<SessionToken, Session>? = this.locks.write {
        val found = this.sessionInfoMap.entries.firstOrNull { it.value.loginId == loginId } ?: return@write null
        if (found.key == unless) return@write null
        val ended = found.key to found.value
        this.end(found.key, why)
        ended
    }

    /**
     * Ends the sessions of a user that are older than the given one: the most recent login is the one that counts.
     * Logins that came after the given one are left alone (it is theirs to end this one).
     *
     * @param userId The ID of the user.
     * @param sessionId The [SessionToken] of the session that stays.
     * @param why What the clients are told when they use their sessions again, and the same for the logs; null for nothing.
     * @return The tokens and [Session]s that were ended.
     */
    fun endOlderSessions(userId: UserId, sessionId: SessionToken, why: Pair<String, String>? = null): List<Pair<SessionToken, Session>> = this.locks.write {
        /* The session that stays is one of that user; with any other, nothing is ended. */
        val order = this.sessionInfoMap[sessionId]?.takeIf { it.userId == userId }?.order ?: return@write emptyList()
        val older = this.sessionInfoMap.entries.filter { it.value.userId == userId && it.value.order < order }.map { it.key to it.value }
        older.forEach { this.end(it.first, why) }
        older
    }

    /**
     * Ends all sessions of the given users but the most recent one of each. Sessions of administrators are left alone.
     *
     * @param userIds The IDs of the users.
     * @param why What the clients are told when they use their sessions again, and the same for the logs; null for nothing.
     * @return The tokens and [Session]s that were ended.
     */
    fun endAllButLatestSessions(userIds: Set<UserId>, why: Pair<String, String>? = null): List<Pair<SessionToken, Session>> = this.locks.write {
        val ended = ArrayList<Pair<SessionToken, Session>>()
        this.sessionInfoMap.entries.filter { it.value.userId in userIds && it.value.role != ApiRole.ADMIN }.groupBy { it.value.userId }.values.forEach { sessions ->
            val latest = sessions.maxOf { it.value.order }
            sessions.filter { it.value.order < latest }.forEach { ended.add(it.key to it.value) }
        }
        ended.forEach { this.end(it.first, why) }
        ended
    }

    /** Removes a session and remembers why (what the client is told, and the same for the logs). The caller holds the lock. */
    private fun end(sessionId: SessionToken, why: Pair<String, String>?) {
        this.sessionRoleMap.remove(sessionId)
        val session = this.sessionInfoMap.remove(sessionId)
        this.sessionUserMap.remove(sessionId)
        if (why != null) {
            this.endedSessions[sessionId] = Ended(session?.username ?: "", why.first, why.second)
        }
    }

    /**
     * Queries and returns the [UserId] for the given [SessionToken].
     *
     * @param sessionId The [SessionToken] to query.
     * @return [UserId] or null if no [DbUser] is logged in.
     */
    fun userIdForSession(sessionId: String?): UserId? = this.locks.read {
        this.sessionUserMap[sessionId]
    }



    /**
     * Queries and returns the [ApiRole]s for the given [SessionToken].
     *
     * @param sessionId The [SessionToken] to query.
     * @return Set of [ApiRole] or empty set if no user is logged in.
     */
    fun rolesOfSession(sessionId: String?): Set<ApiRole> = this.locks.read {
        this.sessionRoleMap[sessionId] ?: emptySet()
    }


    /**
     * Registers a [RunManager] for quick lookup of user ID to eligible [RunManager].
     *
     * @param runManager The [RunManager] to register.
     */
    fun registerRunManager(runManager: RunManager) = this.locks.write {
        runManager.template.teams.flatMap { it.users }.forEach {
            if (this.usersToRunMap.containsKey(it.id)) {
                this.usersToRunMap[it.id]?.add(runManager)
            } else {
                this.usersToRunMap[it.id!!] = mutableSetOf(runManager)
            }
        }
    }

    /**
     * Registers a [RunManager] for quick lookup of user ID to eligible [RunManager].
     *
     * @param runManager The [RunManager] to deregister.
     */
    fun deregisterRunManager(runManager: RunManager) = this.locks.write {
        /* Remove the RunManager. */
        val idsToDrop = mutableSetOf<UserId>()
        for ((k,v) in this.usersToRunMap) {
            if (v.contains(runManager)) {
                v.remove(runManager)
                if (v.isEmpty()) {
                    idsToDrop.add(k)
                }
            }
        }

        /* Cleanup the map. */
        idsToDrop.forEach { this.usersToRunMap.remove(it) }
    }

    /**
     * Returns all registered [RunManager]s for the given [userId].
     *
     * @param userId The [UserId] of the [DbUser] to return [RunManager]s for.
     */
    fun getRunManagerForUser(userId: UserId): Set<RunManager> = this.locks.read {
        return this.usersToRunMap[userId] ?: emptySet()
    }
}
