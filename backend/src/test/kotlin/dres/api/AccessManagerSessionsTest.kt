package dres.api

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for what the [AccessManager] knows about sessions and how sessions are ended from outside: by an
 * administrator (log off) and by a later login of the same user (one login per user).
 */
class AccessManagerSessionsTest {

    private val aurora = ApiUser("user-aurora1", "aurora1", ApiRole.PARTICIPANT)
    private val borealis = ApiUser("user-borealis2", "borealis2", ApiRole.PARTICIPANT)
    private val admin = ApiUser("user-admin", "admin", ApiRole.ADMIN)
    private val used = ArrayList<String>()

    /** Logs a user in; the token is made up for the test. */
    private fun login(user: ApiUser, token: String, address: String = "192.0.2.10", loginId: Long? = null): String {
        AccessManager.registerUserForSession(token, user, address, "client of $token", loginId)
        this.used.add(token)
        return token
    }

    private fun loggedIn(token: String) = AccessManager.userIdForSession(token) != null

    @AfterEach
    fun logout() {
        this.used.forEach { AccessManager.deregisterUserSession(it) }
        this.used.clear()
    }

    @Test
    @DisplayName("a session knows who has logged in with it, from where, and which entry of the login log it belongs to")
    fun whatIsKnown() {
        val before = System.currentTimeMillis()
        login(aurora, "token-a", "198.51.100.7", 41L)
        val session = AccessManager.sessionOf("token-a")!!
        assertEquals("user-aurora1", session.userId)
        assertEquals("aurora1", session.username)
        assertEquals(ApiRole.PARTICIPANT, session.role)
        assertEquals("198.51.100.7", session.address)
        assertEquals("client of token-a", session.client)
        assertEquals(41L, session.loginId)
        assertTrue(session.since >= before)
        assertEquals(setOf(ApiRole.VIEWER, ApiRole.PARTICIPANT), AccessManager.rolesOfSession("token-a"))
        assertTrue(41L in AccessManager.activeLogins())

        assertNull(AccessManager.sessionOf("token-unknown"))
        assertNull(AccessManager.sessionOf(null))

        /* A login without the details (as before there were any) is a session all the same. */
        AccessManager.registerUserForSession("token-plain", borealis)
        this.used.add("token-plain")
        assertTrue(loggedIn("token-plain"))
        assertNull(AccessManager.sessionOf("token-plain")!!.loginId)
        assertNull(AccessManager.sessionOf("token-plain")!!.address)

        /* Logged out: nothing is left of the session. */
        AccessManager.deregisterUserSession("token-a")
        assertNull(AccessManager.sessionOf("token-a"))
        assertFalse(41L in AccessManager.activeLogins())
        assertFalse(loggedIn("token-a"))
        assertTrue(AccessManager.rolesOfSession("token-a").isEmpty())
    }

    @Test
    @DisplayName("an administrator logs a client off by the entry of its login; not their own, and not one that is gone")
    fun logOff() {
        login(aurora, "token-a1", loginId = 51L)
        login(aurora, "token-a2", "198.51.100.7", 52L)
        login(admin, "token-admin", loginId = 53L)

        val ended = AccessManager.endSessionOfLogin(52L, "token-admin")
        assertNotNull(ended)
        assertEquals("token-a2", ended!!.first)
        assertEquals("aurora1", ended.second.username)
        assertEquals("198.51.100.7", ended.second.address)
        assertFalse(loggedIn("token-a2"))
        assertTrue(AccessManager.rolesOfSession("token-a2").isEmpty())
        assertNull(AccessManager.sessionOf("token-a2"))
        /* The other login of the same user is not affected. */
        assertTrue(loggedIn("token-a1"))
        assertEquals(setOf(51L, 53L), AccessManager.activeLogins().intersect(setOf(51L, 52L, 53L)))

        /* Once more: there is no such session anymore. An entry nobody has logged in with: neither. */
        assertNull(AccessManager.endSessionOfLogin(52L, "token-admin"))
        assertNull(AccessManager.endSessionOfLogin(999_999L, "token-admin"))
        /* Their own session is not ended. */
        assertNull(AccessManager.endSessionOfLogin(53L, "token-admin"))
        assertTrue(loggedIn("token-admin"))
        /* Without naming a session that is to stay, any session is ended. */
        assertEquals("token-admin", AccessManager.endSessionOfLogin(53L)!!.first)
        assertFalse(loggedIn("token-admin"))
    }

    @Test
    @DisplayName("one login per user: of the logins of a user, the latest one stays; other users are not affected")
    fun latestLoginStays() {
        login(aurora, "token-a1", loginId = 61L)
        login(borealis, "token-b1", loginId = 62L)
        login(aurora, "token-a2", "198.51.100.7", 63L)

        /* The second login ends the first one. */
        var ended = AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 1))
        assertEquals(listOf("token-a1"), ended.map { it.first })
        assertEquals(listOf(61L), ended.map { it.second.loginId })
        assertFalse(loggedIn("token-a1"))
        assertTrue(loggedIn("token-a2"))
        assertTrue(loggedIn("token-b1"))

        /* Three more logins, and the rule is applied once: the last one stays, the earliest is named first. */
        login(aurora, "token-a3", "203.0.113.5", 64L)
        login(aurora, "token-a4", "203.0.113.5", 65L)
        login(aurora, "token-a5", "203.0.113.5", 66L)
        ended = AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 1))
        assertEquals(listOf("token-a2", "token-a3", "token-a4"), ended.map { it.first })
        assertTrue(loggedIn("token-a5"))
        assertTrue(AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 1)).isEmpty())

        /* Nobody is named, or somebody who is not logged in: nothing is ended. */
        assertTrue(AccessManager.endSessionsBeyond(emptyMap()).isEmpty())
        assertTrue(AccessManager.endSessionsBeyond(mapOf("user-nobody" to 1)).isEmpty())
        assertTrue(loggedIn("token-b1"))
        assertTrue(loggedIn("token-a5"))
    }

    @Test
    @DisplayName("a number of logins per user: the latest logins stay, as many as the user can have")
    fun latestLoginsStay() {
        (1..6).forEach { login(aurora, "token-a$it", loginId = 80L + it) }
        (1..3).forEach { login(borealis, "token-b$it") }
        val told = ArrayList<Int>()

        /* Four logins for one user, two for the other: the earliest two and the earliest one are ended. */
        var ended = AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 4, "user-borealis2" to 2)) { told.add(it); "told $it" to "noted $it" }
        assertEquals(listOf("token-a1", "token-a2", "token-b1"), ended.map { it.first }.sorted())
        assertEquals((1..6).map { it > 2 }, (1..6).map { loggedIn("token-a$it") })
        assertEquals(listOf(false, true, true), (1..3).map { loggedIn("token-b$it") })
        /* Each client is told what holds for its user. */
        assertEquals(setOf(4, 2), told.toSet())
        assertEquals("told 4", AccessManager.whyEnded("token-a1")!!.message)
        assertEquals("noted 2", AccessManager.whyEnded("token-b1")!!.note)
        assertNull(AccessManager.whyEnded("token-a3"))

        /* As many logins as there are, or more: nothing to end. */
        assertTrue(AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 4, "user-borealis2" to 3)).isEmpty())
        assertTrue(AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 99)).isEmpty())

        /* The number goes down: the earliest of those that are left go. */
        ended = AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 2))
        assertEquals(listOf("token-a3", "token-a4"), ended.map { it.first })
        assertEquals(listOf("token-a5", "token-a6"), (1..6).map { "token-a$it" }.filter { loggedIn(it) })

        /* A new login with two allowed: the earlier of the two that were left goes. */
        login(aurora, "token-a7")
        assertEquals(listOf("token-a5"), AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 2)).map { it.first })
        assertEquals(listOf("token-a6", "token-a7"), (1..7).map { "token-a$it" }.filter { loggedIn(it) })

        /* A number below one is taken as one: a user is never left without the login just made. */
        assertEquals(listOf("token-a6"), AccessManager.endSessionsBeyond(mapOf("user-aurora1" to 0)).map { it.first })
        assertTrue(loggedIn("token-a7"))
    }

    @Test
    @DisplayName("the logins of several users at once: the latest of each stay; administrators and other users are left alone")
    fun latestLoginOfEachUserStays() {
        login(aurora, "token-a1")
        login(borealis, "token-b1")
        login(admin, "token-admin1")
        login(aurora, "token-a2")
        login(admin, "token-admin2")
        login(aurora, "token-a3")
        login(borealis, "token-b2")
        val other = ApiUser("user-comet1", "comet1", ApiRole.PARTICIPANT)
        login(other, "token-c1")
        login(other, "token-c2")

        val ended = AccessManager.endSessionsBeyond(listOf("user-aurora1", "user-borealis2", "user-admin", "user-nobody").associateWith { 1 })
        assertEquals(setOf("token-a1", "token-a2", "token-b1"), ended.map { it.first }.toSet())
        assertTrue(loggedIn("token-a3"))
        assertTrue(loggedIn("token-b2"))
        /* Administrators can be logged in from several places, even if they are named. */
        assertTrue(loggedIn("token-admin1"))
        assertTrue(loggedIn("token-admin2"))
        /* Users that are not named keep all their logins. */
        assertTrue(loggedIn("token-c1"))
        assertTrue(loggedIn("token-c2"))

        /* Once more: nothing is left to end. */
        assertTrue(AccessManager.endSessionsBeyond(listOf("user-aurora1", "user-borealis2").associateWith { 1 }).isEmpty())
    }

    @Test
    @DisplayName("a session that was ended from outside is remembered, so that its client can be told why; a logout is not")
    fun whyASessionHasEnded() {
        val off = "You have been logged off by an administrator." to "ended by an administrator"
        val again = "You have been logged off, because this user has logged in again elsewhere." to "ended by a later login"
        login(aurora, "token-a1", loginId = 71L)
        login(aurora, "token-a2", loginId = 72L)
        login(borealis, "token-b1", loginId = 73L)
        login(borealis, "token-b2", loginId = 74L)
        login(borealis, "token-b3", loginId = 75L)
        login(admin, "token-admin", loginId = 76L)
        assertNull(AccessManager.whyEnded("token-a1"))
        assertNull(AccessManager.whyEnded(null))
        assertNull(AccessManager.whyEnded("token-never"))

        AccessManager.endSessionOfLogin(71L, "token-admin", off)
        assertEquals("aurora1", AccessManager.whyEnded("token-a1")!!.username)
        assertEquals(off.first, AccessManager.whyEnded("token-a1")!!.message)
        assertEquals(off.second, AccessManager.whyEnded("token-a1")!!.note)

        AccessManager.endSessionsBeyond(mapOf("user-borealis2" to 2)) { again }
        assertEquals(again.first, AccessManager.whyEnded("token-b1")!!.message)
        assertEquals("borealis2", AccessManager.whyEnded("token-b1")!!.username)
        AccessManager.endSessionsBeyond(mapOf("user-borealis2" to 1)) { again }
        assertEquals(again.second, AccessManager.whyEnded("token-b2")!!.note)
        /* The sessions that stay are not among them. */
        assertNull(AccessManager.whyEnded("token-b3"))
        assertNull(AccessManager.whyEnded("token-a2"))

        /* Ended without a reason, or by the client itself (logout): nothing is remembered. */
        AccessManager.endSessionOfLogin(72L)
        assertFalse(loggedIn("token-a2"))
        assertNull(AccessManager.whyEnded("token-a2"))
        AccessManager.deregisterUserSession("token-b3")
        assertNull(AccessManager.whyEnded("token-b3"))

        /* Only so many are remembered: the oldest are forgotten. */
        for (i in 0 until AccessManager.MAX_ENDED + 5) {
            login(aurora, "token-many-$i", loginId = 1000L + i)
            AccessManager.endSessionOfLogin(1000L + i, null, off)
        }
        assertNull(AccessManager.whyEnded("token-a1"))
        assertNull(AccessManager.whyEnded("token-many-4"))
        assertEquals(off.first, AccessManager.whyEnded("token-many-5")!!.message)
        assertEquals(off.first, AccessManager.whyEnded("token-many-${AccessManager.MAX_ENDED + 4}")!!.message)
    }

    @Test
    @DisplayName("logins of the same user at the same moment: exactly as many stay as the user can have")
    fun loginsAtTheSameMoment() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            for (round in 0 until 60) {
                val limit = 1 + round % 3
                val tokens = (0 until 8).map { "token-r$round-$it" }
                val start = java.util.concurrent.CountDownLatch(1)
                val done = tokens.map { token ->
                    pool.submit {
                        start.await()
                        login(aurora, token)
                        AccessManager.endSessionsBeyond(mapOf("user-aurora1" to limit))
                    }
                }
                start.countDown()
                done.forEach { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
                assertEquals(limit, tokens.count { loggedIn(it) }, "round $round")
                tokens.forEach { AccessManager.deregisterUserSession(it) }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
