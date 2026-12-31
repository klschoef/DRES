package dres.mgmt

import dev.dres.api.rest.types.users.ApiLoginOutcome
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.mgmt.admin.LoginGuard
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * Tests for [LoginGuard]: refusing logins after too many failed attempts, and the log of all attempts.
 */
class LoginGuardTest {

    private val t0 = 1_800_000_000_000L
    private val home = "192.0.2.10"
    private val elsewhere = "198.51.100.7"

    @BeforeEach
    fun configure() {
        LoginGuard.reset()
        LoginGuard.configure(3, 10, null)
    }

    @AfterEach
    fun reset() {
        LoginGuard.reset()
    }

    @Test
    @DisplayName("after the limit of failed attempts, logins are refused for the lock time; then the count starts anew")
    fun lockAfterTooManyFailures() {
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0))
        val first = LoginGuard.failed("aurora1", home, t0)
        assertEquals(2, first.attemptsLeft); assertEquals(0L, first.lockedFor)
        val second = LoginGuard.failed("aurora1", home, t0 + 1000)
        assertEquals(1, second.attemptsLeft); assertEquals(0L, second.lockedFor)
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 1500))
        val third = LoginGuard.failed("aurora1", home, t0 + 2000)
        assertEquals(0, third.attemptsLeft); assertEquals(10_000L, third.lockedFor)

        assertEquals(10_000L, LoginGuard.lockedFor("aurora1", home, t0 + 2000))
        assertEquals(1L, LoginGuard.lockedFor("aurora1", home, t0 + 11_999))
        assertEquals(listOf("aurora1"), LoginGuard.locks(t0 + 5000).map { it.username })
        assertEquals(3, LoginGuard.locks(t0 + 5000).single().failures)
        assertEquals(t0 + 12_000, LoginGuard.locks(t0 + 5000).single().until)

        /* The lock is over: three more attempts are possible. */
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 12_000))
        assertTrue(LoginGuard.locks(t0 + 12_000).isEmpty())
        assertEquals(2, LoginGuard.failed("aurora1", home, t0 + 12_500).attemptsLeft)
        assertEquals(1, LoginGuard.failed("aurora1", home, t0 + 13_000).attemptsLeft)
        assertEquals(10_000L, LoginGuard.failed("aurora1", home, t0 + 13_500).lockedFor)
    }

    @Test
    @DisplayName("attempts that are made while logins are refused do not make the lock last longer")
    fun attemptsDuringALockDoNotExtendIt() {
        repeat(3) { LoginGuard.failed("aurora1", home, t0) }
        for (later in listOf(1000L, 5000L, 9000L)) {
            assertEquals(10_000L - later, LoginGuard.lockedFor("aurora1", home, t0 + later))
            LoginGuard.record("aurora1", home, ApiLoginOutcome.LOCKED, null, t0 + later)
        }
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 10_000))
    }

    @Test
    @DisplayName("a successful login clears the count")
    fun successClearsTheCount() {
        LoginGuard.failed("aurora1", home, t0)
        LoginGuard.failed("aurora1", home, t0 + 100)
        LoginGuard.succeeded("aurora1", home)
        assertEquals(2, LoginGuard.failed("aurora1", home, t0 + 200).attemptsLeft)
        assertEquals(1, LoginGuard.failed("aurora1", home, t0 + 300).attemptsLeft)
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 400))
    }

    @Test
    @DisplayName("failed attempts that lie further back than the lock time are forgotten")
    fun oldFailuresAreForgotten() {
        LoginGuard.failed("aurora1", home, t0)
        LoginGuard.failed("aurora1", home, t0 + 1000)
        /* More than ten seconds later, the count starts anew. */
        assertEquals(2, LoginGuard.failed("aurora1", home, t0 + 11_001).attemptsLeft)
        assertEquals(1, LoginGuard.failed("aurora1", home, t0 + 20_000).attemptsLeft)
        assertEquals(0, LoginGuard.failed("aurora1", home, t0 + 29_000).attemptsLeft)
        assertTrue(LoginGuard.lockedFor("aurora1", home, t0 + 29_000) > 0L)
    }

    @Test
    @DisplayName("nobody can keep somebody else from logging in: other addresses and other user names are not affected")
    fun otherAddressesAndNamesAreNotAffected() {
        repeat(5) { LoginGuard.failed("aurora1", elsewhere, t0 + it) }
        assertTrue(LoginGuard.lockedFor("aurora1", elsewhere, t0 + 10) > 0L)
        /* The real user, from another address, logs in as always, and still has all attempts. */
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 10))
        assertEquals(2, LoginGuard.failed("aurora1", home, t0 + 20).attemptsLeft)
        /* Another user name from the address of the failed attempts is not refused either. */
        assertEquals(0L, LoginGuard.lockedFor("admin", elsewhere, t0 + 10))
        assertEquals(2, LoginGuard.failed("admin", elsewhere, t0 + 20).attemptsLeft)
        /* A successful login from one address does not clear what another address has done. */
        LoginGuard.succeeded("aurora1", home)
        assertTrue(LoginGuard.lockedFor("aurora1", elsewhere, t0 + 30) > 0L)
    }

    @Test
    @DisplayName("a user name counts however it is written: case and blanks around it do not matter")
    fun userNamesAreNormalised() {
        LoginGuard.failed("Aurora1", home, t0)
        LoginGuard.failed(" aurora1 ", home, t0 + 1)
        assertEquals(10_000L, LoginGuard.failed("AURORA1", home, t0 + 2).lockedFor)
        assertTrue(LoginGuard.lockedFor("aurora1", home, t0 + 3) > 0L)
        assertEquals("aurora1", LoginGuard.locks(t0 + 3).single().username)
    }

    @Test
    @DisplayName("addresses of the newer kind are counted by their network")
    fun networks() {
        assertEquals("192.0.2.10", LoginGuard.network("192.0.2.10"))
        assertEquals("2001:db8:1:2::/64", LoginGuard.network("2001:db8:1:2:aaaa:bbbb:cccc:1"))
        assertEquals(LoginGuard.network("2001:db8:1:2::1"), LoginGuard.network("2001:0db8:0001:0002:ffff:ffff:ffff:ffff"))
        assertFalse(LoginGuard.network("2001:db8:1:2::1") == LoginGuard.network("2001:db8:1:3::1"))
        assertEquals("0:0:0:0::/64", LoginGuard.network("0:0:0:0:0:0:0:1"))
        assertEquals("fe80:0:0:0::/64", LoginGuard.network("fe80::1%eth0"))
        /* An old address written the new way is the old address. */
        assertEquals("10.1.2.3", LoginGuard.network("::ffff:10.1.2.3"))
        /* Anything that is not written as an address is taken as it is (and nothing is looked up). */
        assertEquals("not-an-address:1", LoginGuard.network("not-an-address:1"))
        assertEquals("unknown", LoginGuard.network("unknown"))
        /* An address in brackets, as it is written in a URL, and a network that is one already. */
        assertEquals("2001:db8:1:2::/64", LoginGuard.network("[2001:db8:1:2::1]"))
        assertEquals("2001:db8:1:2::/64", LoginGuard.network("2001:db8:1:2::/64"))

        /* Changing to another address of the same network does not help. */
        LoginGuard.failed("aurora1", "2001:db8:1:2::1", t0)
        LoginGuard.failed("aurora1", "2001:db8:1:2::2", t0 + 1)
        LoginGuard.failed("aurora1", "2001:db8:1:2:9999::3", t0 + 2)
        assertTrue(LoginGuard.lockedFor("aurora1", "2001:db8:1:2:1234::4", t0 + 3) > 0L)
        assertEquals(0L, LoginGuard.lockedFor("aurora1", "2001:db8:1:77::4", t0 + 3))

        /* The lock says what it is for, and is lifted by that, or by any address of the network. */
        assertEquals("2001:db8:1:2::/64", LoginGuard.locks(t0 + 3).single().address)
        assertEquals(0, LoginGuard.unlock("aurora1", "2001:db8:1:77::1", "admin", t0 + 4))
        assertEquals(1, LoginGuard.unlock("aurora1", "2001:db8:1:2::/64", "admin", t0 + 4))
        repeat(3) { LoginGuard.failed("aurora1", "2001:db8:1:2::1", t0 + 5) }
        assertEquals(1, LoginGuard.unlock("aurora1", "2001:db8:1:2:ffff::9", "admin", t0 + 6))
        assertEquals(0L, LoginGuard.lockedFor("aurora1", "2001:db8:1:2::1", t0 + 7))
    }

    @Test
    @DisplayName("attempts that arrive at the same moment are checked one after the other: no more passwords are looked at than the limit allows")
    fun oneAtATime() {
        val threads = 40
        val checked = java.util.concurrent.atomic.AtomicInteger()
        val refused = java.util.concurrent.atomic.AtomicInteger()
        val others = java.util.concurrent.atomic.AtomicInteger()
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads + 4)
        try {
            val tasks = (0 until threads).map {
                pool.submit {
                    start.await()
                    LoginGuard.oneAtATime("Admin", home) {
                        if (LoginGuard.lockedFor("admin", home) > 0L) {
                            refused.incrementAndGet()
                        } else {
                            checked.incrementAndGet()
                            Thread.sleep(3) /* Looking at a password takes its time. */
                            LoginGuard.failed("admin", home)
                        }
                    }
                }
            } + (0 until 4).map { i ->
                /* Others log in meanwhile. */
                pool.submit {
                    start.await()
                    LoginGuard.oneAtATime("aurora$i", home) {
                        assertEquals(0L, LoginGuard.lockedFor("aurora$i", home))
                        LoginGuard.succeeded("aurora$i", home)
                        others.incrementAndGet()
                    }
                }
            }
            start.countDown()
            tasks.forEach { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(3, checked.get(), "the limit is three failed attempts")
        assertEquals(threads - 3, refused.get())
        assertEquals(4, others.get())
        /* What the check returns is what the caller gets, and what it throws as well. */
        assertEquals("done", LoginGuard.oneAtATime("aurora1", home) { "done" })
        val thrown = try {
            LoginGuard.oneAtATime<String>("aurora1", home) { throw IllegalStateException("refused") }
        } catch (e: IllegalStateException) {
            e.message
        }
        assertEquals("refused", thrown)
        assertEquals("still works", LoginGuard.oneAtATime("aurora1", home) { "still works" })
    }

    @Test
    @DisplayName("with a limit of 0, logins are never refused")
    fun switchedOff() {
        LoginGuard.configure(0, 10, null)
        repeat(50) {
            val failure = LoginGuard.failed("aurora1", home, t0 + it)
            assertNull(failure.attemptsLeft); assertEquals(0L, failure.lockedFor)
        }
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 100))
        assertEquals(0, LoginGuard.log(10, t0).maxAttempts)
    }

    @Test
    @DisplayName("an administrator lifts a lock, for one address or for all")
    fun unlock() {
        repeat(3) { LoginGuard.failed("aurora1", home, t0) }
        repeat(3) { LoginGuard.failed("aurora1", elsewhere, t0) }
        repeat(3) { LoginGuard.failed("borealis1", home, t0) }
        LoginGuard.failed("comet1", home, t0)
        assertEquals(3, LoginGuard.locks(t0 + 1).size)

        assertEquals(1, LoginGuard.unlock(" Aurora1", home, "admin", t0 + 100))
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 101))
        assertEquals(2, LoginGuard.failed("aurora1", home, t0 + 102).attemptsLeft)
        assertTrue(LoginGuard.lockedFor("aurora1", elsewhere, t0 + 101) > 0L)
        assertTrue(LoginGuard.lockedFor("borealis1", home, t0 + 101) > 0L)

        /* Without an address: everything for that user name. A lock that has been lifted is not lifted twice. */
        assertEquals(1, LoginGuard.unlock("aurora1", null, "admin", t0 + 200))
        assertEquals(0, LoginGuard.unlock("aurora1", "", "admin", t0 + 300))
        assertEquals(0L, LoginGuard.lockedFor("aurora1", elsewhere, t0 + 301))
        /* Failed attempts that had not led to a lock yet do not count anymore either. */
        assertEquals(0, LoginGuard.unlock("comet1", null, "admin", t0 + 300))
        assertEquals(2, LoginGuard.failed("comet1", home, t0 + 301).attemptsLeft)

        val unlocked = LoginGuard.log(100, t0 + 400).attempts.filter { it.outcome == ApiLoginOutcome.UNLOCKED }
        assertEquals(listOf("aurora1" to elsewhere, "aurora1" to home), unlocked.map { it.username to it.address })
        assertTrue(unlocked.all { it.by == "admin" })

        assertEquals(1, LoginGuard.unlockAll("console", t0 + 500))
        assertTrue(LoginGuard.locks(t0 + 501).isEmpty())
    }

    @Test
    @DisplayName("the log lists the attempts, the latest first; what is refused while a lock lasts makes one entry")
    fun log() {
        LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, "Mozilla/5.0", t0) { ApiRole.PARTICIPANT }
        LoginGuard.record("nobody", elsewhere, ApiLoginOutcome.UNKNOWN_USER, null, t0 + 1)
        repeat(3) {
            LoginGuard.failed("admin", elsewhere, t0 + 10 + it)
            LoginGuard.record("admin", elsewhere, ApiLoginOutcome.WRONG_PASSWORD, "curl/8.5", t0 + 10 + it) { ApiRole.ADMIN }
        }
        /* A program that keeps trying. */
        repeat(40) { LoginGuard.record("admin", elsewhere, ApiLoginOutcome.LOCKED, "curl/8.5", t0 + 100 + it * 10) { ApiRole.ADMIN } }

        val log = LoginGuard.log(100, t0 + 1000)
        assertEquals(6, log.attempts.size); assertEquals(6, log.total)
        assertEquals(3, log.maxAttempts); assertEquals(10, log.lockSeconds); assertEquals(t0 + 1000, log.now)
        assertEquals(listOf(ApiLoginOutcome.LOCKED, ApiLoginOutcome.WRONG_PASSWORD, ApiLoginOutcome.WRONG_PASSWORD, ApiLoginOutcome.WRONG_PASSWORD, ApiLoginOutcome.UNKNOWN_USER, ApiLoginOutcome.SUCCESS), log.attempts.map { it.outcome })
        val refused = log.attempts.first()
        assertEquals(40, refused.repeats); assertEquals(t0 + 100, refused.timestamp); assertEquals(t0 + 490, refused.last)
        assertEquals(ApiRole.ADMIN, refused.role); assertEquals("curl/8.5", refused.client)
        assertNull(log.attempts[4].role); assertNull(log.attempts[4].client)
        assertEquals(ApiRole.PARTICIPANT, log.attempts[5].role)
        assertEquals("admin", log.locks.single().username)

        /* Only as many as asked for. */
        assertEquals(listOf(ApiLoginOutcome.LOCKED, ApiLoginOutcome.WRONG_PASSWORD), LoginGuard.log(2, t0 + 1000).attempts.map { it.outcome })
        assertEquals(6, LoginGuard.log(2, t0 + 1000).total)
        assertTrue(LoginGuard.log(0, t0 + 1000).attempts.isEmpty())
        assertEquals(6, LoginGuard.log(-5, t0 + 1000).total)

        /* The next lock makes an entry of its own. */
        assertEquals(0L, LoginGuard.lockedFor("admin", elsewhere, t0 + 20_000))
        repeat(3) { LoginGuard.failed("admin", elsewhere, t0 + 20_000 + it) }
        repeat(2) { LoginGuard.record("admin", elsewhere, ApiLoginOutcome.LOCKED, null, t0 + 20_100 + it) }
        val again = LoginGuard.log(100, t0 + 21_000).attempts
        assertEquals(7, again.size)
        assertEquals(2, again.first().repeats)
        assertEquals(40, again[1].repeats)
    }

    @Test
    @DisplayName("every entry has a number of its own; the logins that have not ended are marked, and the one of whoever asks")
    fun numbersAndActiveLogins() {
        val first = LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, "tool/1.0", t0) { ApiRole.PARTICIPANT }
        val failed = LoginGuard.record("aurora1", home, ApiLoginOutcome.WRONG_PASSWORD, "tool/1.0", t0 + 1000) { ApiRole.PARTICIPANT }
        val second = LoginGuard.record("aurora1", elsewhere, ApiLoginOutcome.SUCCESS, "Mozilla/5.0", t0 + 2000) { ApiRole.PARTICIPANT }
        val admin = LoginGuard.record("admin", home, ApiLoginOutcome.SUCCESS, null, t0 + 3000) { ApiRole.ADMIN }
        assertEquals(listOf(1L, 2L, 3L, 4L), listOf(first, failed, second, admin))

        /* Nothing is marked unless it is said which logins have not ended. */
        var log = LoginGuard.log(now = t0 + 5000)
        assertEquals(listOf(4L, 3L, 2L, 1L), log.attempts.map { it.id })
        assertTrue(log.attempts.none { it.active || it.own })
        assertEquals(0, log.sessions)

        log = LoginGuard.log(now = t0 + 5000, active = setOf(second!!, admin!!, failed!!, 99L), own = admin, sessions = 2)
        assertEquals(listOf(true, true, false, false), log.attempts.map { it.active })
        assertEquals(listOf(true, false, false, false), log.attempts.map { it.own })
        assertEquals(2, log.sessions)
        /* An entry that is no login is never marked, whatever is said. */
        assertEquals(ApiLoginOutcome.WRONG_PASSWORD, log.attempts[2].outcome)

        /* Only the logins that have not ended; the limit counts among them. */
        log = LoginGuard.log(now = t0 + 5000, active = setOf(first!!, second, admin), own = admin, activeOnly = true)
        assertEquals(listOf(4L, 3L, 1L), log.attempts.map { it.id })
        assertTrue(log.attempts.all { it.active })
        assertEquals(4, log.total)
        log = LoginGuard.log(limit = 2, now = t0 + 5000, active = setOf(first, second, admin), activeOnly = true)
        assertEquals(listOf(4L, 3L), log.attempts.map { it.id })
        assertTrue(LoginGuard.log(now = t0 + 5000, activeOnly = true).attempts.isEmpty())

        /* What is marked is not part of what is kept. */
        assertTrue(LoginGuard.log(now = t0 + 5000).attempts.none { it.active || it.own })
    }

    @Test
    @DisplayName("a session that is ended by an administrator or by a later login of the user is noted; it is no attempt and no failure")
    fun endedSessions() {
        LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, "tool/1.0", t0) { ApiRole.PARTICIPANT }
        val off = LoginGuard.ended("aurora1", home, ApiLoginOutcome.LOGGED_OFF, ApiRole.PARTICIPANT, "tool/1.0", by = "admin", now = t0 + 1000)
        val replaced = LoginGuard.ended("borealis2", elsewhere, ApiLoginOutcome.REPLACED, ApiRole.PARTICIPANT, null, note = "The user has logged in again, from $home; only the latest login of a user counts.", now = t0 + 2000)
        assertEquals(listOf(2L, 3L), listOf(off, replaced))

        val log = LoginGuard.log(now = t0 + 3000)
        val (second, first) = log.attempts
        assertEquals(ApiLoginOutcome.LOGGED_OFF, first.outcome)
        assertEquals("aurora1", first.username)
        assertEquals(home, first.address)
        assertEquals(ApiRole.PARTICIPANT, first.role)
        assertEquals("tool/1.0", first.client)
        assertEquals("admin", first.by)
        assertNull(first.note)
        assertEquals(t0 + 1000, first.timestamp)
        assertEquals(ApiLoginOutcome.REPLACED, second.outcome)
        assertEquals("borealis2", second.username)
        assertEquals(elsewhere, second.address)
        assertEquals("The user has logged in again, from $home; only the latest login of a user counts.", second.note)
        assertNull(second.by)

        /* Neither counts towards a lock, nor is one of them marked as a login that has not ended. */
        assertEquals(0L, LoginGuard.lockedFor("aurora1", home, t0 + 3000))
        assertTrue(LoginGuard.locks(t0 + 3000).isEmpty())
        assertTrue(LoginGuard.log(now = t0 + 3000, active = setOf(off!!, replaced!!)).attempts.take(2).none { it.active })

        /* Only these two outcomes are ways a session ends; texts are shortened like everything else. */
        var refused = false
        try {
            LoginGuard.ended("aurora1", home, ApiLoginOutcome.SUCCESS, null, null)
        } catch (e: IllegalArgumentException) {
            refused = true
        }
        assertTrue(refused)
        LoginGuard.ended("u".repeat(500), home, ApiLoginOutcome.REPLACED, null, "c".repeat(500), by = "b".repeat(500), note = "n".repeat(500) + "\n", now = t0 + 4000)
        val long = LoginGuard.log(now = t0 + 5000).attempts.first()
        assertEquals(64, long.username.length)
        assertEquals(64, long.by!!.length)
        assertEquals(160, long.client!!.length)
        assertEquals(200, long.note!!.length)
        assertFalse(long.note!!.contains('\n'))
    }

    @Test
    @DisplayName("after a restart, entries get the numbers that follow, and entries from before there were numbers are read as well")
    fun numbersAcrossARestart() {
        val folder = Files.createTempDirectory("dres-login-log")
        try {
            /* A file as an earlier version wrote it: entries without numbers. */
            Files.writeString(
                folder.resolve("logins.jsonl"),
                "{\"timestamp\":${t0 - 5000},\"username\":\"old1\",\"address\":\"$home\",\"outcome\":\"SUCCESS\",\"role\":\"PARTICIPANT\"}\n" +
                    "{\"timestamp\":${t0 - 4000},\"username\":\"old2\",\"address\":\"$home\",\"outcome\":\"WRONG_PASSWORD\"}\n"
            )
            LoginGuard.configure(5, 300, folder)
            /* Entries without numbers get the ones below the first number there is, so that the log can be handed out a page at a time. */
            assertEquals(listOf<Long?>(0L, -1L), LoginGuard.log().attempts.map { it.id })
            assertEquals(1L, LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, null, t0) { ApiRole.PARTICIPANT })
            assertEquals(2L, LoginGuard.ended("aurora1", home, ApiLoginOutcome.REPLACED, ApiRole.PARTICIPANT, null, note = "why", now = t0 + 10))
            assertEquals(3L, LoginGuard.record("aurora1", elsewhere, ApiLoginOutcome.SUCCESS, null, t0 + 20) { ApiRole.PARTICIPANT })
            val before = LoginGuard.log(now = t0)

            LoginGuard.close()
            val text = Files.readString(folder.resolve("logins.jsonl"))
            /* Which login has not ended, and whose it is, is never written. */
            assertFalse(text.contains("active"))
            assertFalse(text.contains("own"))
            assertTrue(text.contains("\"note\":\"why\""))

            LoginGuard.configure(5, 300, folder)
            assertEquals(before, LoginGuard.log(now = t0))
            assertEquals(listOf<Long?>(3L, 2L, 1L, 0L, -1L), LoginGuard.log().attempts.map { it.id })
            assertEquals(listOf("old1", "old2"), LoginGuard.log(before = 1L).attempts.map { it.username }.reversed())
            assertEquals(listOf("old1"), LoginGuard.log(before = 0L).attempts.map { it.username })
            /* A number never stands for two entries: an old login is not taken for a new one that has not ended. */
            assertEquals(4L, LoginGuard.record("borealis2", home, ApiLoginOutcome.SUCCESS, null, t0 + 1000) { ApiRole.PARTICIPANT })
            val log = LoginGuard.log(active = setOf(4L))
            assertEquals(listOf(true, false, false, false, false, false), log.attempts.map { it.active })
        } finally {
            LoginGuard.reset()
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test
    @DisplayName("a line that was cut off (the server was stopped while writing) does not take the next entry with it")
    fun cutOffLine() {
        val folder = Files.createTempDirectory("dres-login-log")
        try {
            LoginGuard.configure(5, 300, folder)
            LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, null, t0) { ApiRole.PARTICIPANT }
            LoginGuard.close()
            val file = folder.resolve("logins.jsonl")
            Files.writeString(file, Files.readString(file) + "{\"id\":2,\"timest")
            LoginGuard.configure(5, 300, folder)
            assertEquals(1, LoginGuard.log().attempts.size)
            LoginGuard.record("borealis2", home, ApiLoginOutcome.SUCCESS, null, t0 + 1000) { ApiRole.PARTICIPANT }
            LoginGuard.close()
            LoginGuard.configure(5, 300, folder)
            assertEquals(listOf("borealis2", "aurora1"), LoginGuard.log().attempts.map { it.username })
        } finally {
            LoginGuard.reset()
            Files.walk(folder).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }

    @Test
    @DisplayName("what does not belong into the log is left out: control characters, and whatever is too long")
    fun cleanEntries() {
        LoginGuard.record("  eve\n\"}{\u0000name  ", home, ApiLoginOutcome.UNKNOWN_USER, "agent\r\nX-Injected: 1", t0)
        LoginGuard.record("x".repeat(500), home, ApiLoginOutcome.UNKNOWN_USER, "y".repeat(1000), t0 + 1)
        val log = LoginGuard.log(10, t0 + 2).attempts
        assertEquals("eve\"}{name", log[1].username)
        assertEquals("agentX-Injected: 1", log[1].client)
        assertEquals(64, log[0].username.length); assertTrue(log[0].username.endsWith("\u2026"))
        assertEquals(160, log[0].client!!.length)
        /* A blank description of the client is none. */
        LoginGuard.record("eve", home, ApiLoginOutcome.UNKNOWN_USER, "   ", t0 + 3)
        assertNull(LoginGuard.log(1, t0 + 4).attempts.single().client)
    }

    @Test
    @DisplayName("the log is written to a file and read again when the server starts; the password is never in it")
    fun persistence() {
        val folder = Files.createTempDirectory("dres-login-log-")
        try {
            LoginGuard.configure(3, 10, folder)
            LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, "Mozilla/5.0", t0) { ApiRole.PARTICIPANT }
            repeat(3) {
                LoginGuard.failed("admin", elsewhere, t0 + 10 + it)
                LoginGuard.record("admin", elsewhere, ApiLoginOutcome.WRONG_PASSWORD, null, t0 + 10 + it) { ApiRole.ADMIN }
            }
            repeat(5) { LoginGuard.record("admin", elsewhere, ApiLoginOutcome.LOCKED, null, t0 + 100 + it) { ApiRole.ADMIN } }
            LoginGuard.unlock("admin", null, "root", t0 + 200)
            val before = LoginGuard.log(100, t0 + 300).attempts

            val file = folder.resolve("logins.jsonl")
            val lines = Files.readAllLines(file)
            /*
             * One login, three failed attempts, the lock being lifted; and for the five attempts that were refused
             * during the lock, the entry as it was after the first, second and fourth of them and at the end.
             */
            assertEquals(9, lines.size)
            assertEquals(listOf(1, 2, 4, 5), lines.filter { it.contains("\"LOCKED\"") }.map { Regex("\"repeats\":(\\d+)").find(it)?.groupValues?.get(1)?.toInt() ?: 1 })
            assertTrue(lines.all { it.startsWith("{") && it.endsWith("}") })
            /* An entry holds what the log shows, and nothing else (the guard is never given a password). */
            val allowed = setOf("id", "timestamp", "username", "address", "outcome", "role", "client", "repeats", "last", "by", "note")
            for (line in lines) {
                @Suppress("UNCHECKED_CAST")
                val entry = com.fasterxml.jackson.databind.ObjectMapper().readValue(line, Map::class.java) as Map<String, Any?>
                assertTrue(allowed.containsAll(entry.keys), entry.keys.toString())
            }

            /* The server starts again: the entries are there, the locks are not. */
            LoginGuard.reset()
            Files.write(file, (Files.readAllLines(file) + listOf("", "{\"timestamp\":12", "not json at all")))
            LoginGuard.configure(3, 10, folder)
            val after = LoginGuard.log(100, t0 + 300)
            assertEquals(before, after.attempts)
            assertEquals(5, after.attempts.single { it.outcome == ApiLoginOutcome.LOCKED }.repeats)
            assertTrue(after.locks.isEmpty())
            assertEquals(0L, LoginGuard.lockedFor("admin", elsewhere, t0 + 300))

            /* New entries are appended. */
            LoginGuard.record("aurora2", home, ApiLoginOutcome.SUCCESS, null, t0 + 400)
            assertEquals(7, LoginGuard.log(100, t0 + 500).attempts.size)
            LoginGuard.close()
            assertTrue(Files.readAllLines(file).last().contains("aurora2"))
        } finally {
            LoginGuard.reset()
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("a program that keeps trying during a lock makes one entry and a few lines in the file; the file is brought up to date when the server stops")
    fun refusedAttemptsInTheFile() {
        val folder = Files.createTempDirectory("dres-login-log-")
        try {
            LoginGuard.configure(3, 10, folder)
            repeat(3) {
                LoginGuard.failed("admin", elsewhere, t0 + it)
                LoginGuard.record("admin", elsewhere, ApiLoginOutcome.WRONG_PASSWORD, "tool/1.0", t0 + it) { ApiRole.ADMIN }
            }
            repeat(1000) { LoginGuard.record("admin", elsewhere, ApiLoginOutcome.LOCKED, "tool/1.0", t0 + 10 + it) { ApiRole.ADMIN } }
            val file = folder.resolve("logins.jsonl")
            /* 3 failed attempts; the entry for the refused ones after 1, 2, 4, ... 512 of them. */
            assertEquals(3 + 10, Files.readAllLines(file).size)
            assertEquals(1000, LoginGuard.log(10, t0 + 2000).attempts.first().repeats)

            /* The server is stopped without a chance to write (the file says 512), or in an orderly way (1000). */
            val killed = Files.createTempDirectory("dres-login-log-killed-")
            try {
                Files.copy(file, killed.resolve("logins.jsonl"))
                LoginGuard.close()
                assertEquals(3 + 11, Files.readAllLines(file).size)
                LoginGuard.close() /* Nothing is written twice. */
                assertEquals(3 + 11, Files.readAllLines(file).size)

                LoginGuard.reset()
                LoginGuard.configure(3, 10, folder)
                val orderly = LoginGuard.log(10, t0 + 2000)
                assertEquals(4, orderly.total)
                assertEquals(1000, orderly.attempts.first().repeats); assertEquals(t0 + 1009, orderly.attempts.first().last)
                assertEquals(t0 + 10, orderly.attempts.first().timestamp)

                LoginGuard.reset()
                LoginGuard.configure(3, 10, killed)
                val abrupt = LoginGuard.log(10, t0 + 2000)
                assertEquals(4, abrupt.total)
                assertEquals(512, abrupt.attempts.first().repeats); assertEquals(t0 + 10 + 511, abrupt.attempts.first().last)
            } finally {
                LoginGuard.reset()
                killed.toFile().deleteRecursively()
            }
        } finally {
            LoginGuard.reset()
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("the server filters the log: by user, address, role, outcome (as the page calls it), client and note; failed attempts only")
    fun filterOfTheLog() {
        LoginGuard.record("aurora1", home, ApiLoginOutcome.SUCCESS, "Mozilla/5.0 (X11; Linux x86_64) Firefox/130.0", t0) { ApiRole.PARTICIPANT }
        LoginGuard.record("Aurora2", elsewhere, ApiLoginOutcome.WRONG_PASSWORD, "vitrivr/1.0", t0 + 1) { ApiRole.PARTICIPANT }
        LoginGuard.record("nobody", elsewhere, ApiLoginOutcome.UNKNOWN_USER, null, t0 + 2)
        LoginGuard.record("judge1", home, ApiLoginOutcome.SUCCESS, "curl/8.5", t0 + 3) { ApiRole.JUDGE }
        LoginGuard.ended("aurora1", home, ApiLoginOutcome.REPLACED, ApiRole.PARTICIPANT, null, note = "this login was ended by a later login of the same user", now = t0 + 4)
        LoginGuard.ended("judge1", home, ApiLoginOutcome.LOGGED_OFF, ApiRole.JUDGE, "curl/8.5", by = "admin", now = t0 + 5)
        repeat(3) { LoginGuard.failed("admin", elsewhere, t0 + 10 + it) }
        LoginGuard.record("admin", elsewhere, ApiLoginOutcome.LOCKED, null, t0 + 20) { ApiRole.ADMIN }

        fun users(filter: String?, failedOnly: Boolean = false) = LoginGuard.log(now = t0 + 100, filter = filter, failedOnly = failedOnly).attempts.map { it.username }
        assertEquals(7, users(null).size)
        assertEquals(7, users("   ").size)
        assertEquals(listOf("aurora1", "Aurora2", "aurora1"), users("AURORA"))
        assertEquals(listOf("admin", "nobody", "Aurora2"), users(elsewhere))
        assertEquals(listOf("judge1", "judge1"), users("judge"))
        assertEquals(listOf("aurora1", "Aurora2", "aurora1"), users("participant"))
        /* The outcome, by the words of the page and by its name. */
        assertEquals(listOf("judge1", "aurora1"), users("logged in"))
        assertEquals(listOf("Aurora2"), users("wrong password"))
        assertEquals(listOf("Aurora2"), users("WRONG_PASS"))
        assertEquals(listOf("nobody"), users("unknown user"))
        assertEquals(listOf("admin"), users("refused"))
        assertEquals(listOf("judge1"), users("logged off"))
        assertEquals(listOf("aurora1"), users("ended by a new login"))
        assertEquals(listOf("aurora1"), users("later login"))
        /* The client, and who has logged somebody off. */
        assertEquals(listOf("aurora1"), users("firefox"))
        assertEquals(listOf("judge1", "judge1"), users("curl"))
        assertEquals(listOf("admin", "judge1"), users("admin"))
        assertTrue(users("no such thing").isEmpty())
        /* What did not get in. */
        assertEquals(listOf("admin", "nobody", "Aurora2"), users(null, failedOnly = true))
        assertEquals(listOf("Aurora2"), users("aurora", failedOnly = true))

        val log = LoginGuard.log(limit = 1, now = t0 + 100, filter = "aurora")
        assertEquals(1, log.attempts.size); assertEquals(3, log.matching); assertEquals(7, log.total); assertEquals(0, log.newer)
        /* Together with the logins that have not ended. */
        val first = LoginGuard.log(now = t0 + 100).attempts.last().id!!
        val judge = LoginGuard.log(now = t0 + 100, filter = "judge1").attempts.last().id!!
        val active = LoginGuard.log(now = t0 + 100, active = setOf(first, judge), activeOnly = true, filter = "judge")
        assertEquals(listOf("judge1"), active.attempts.map { it.username }); assertEquals(1, active.matching)
        assertTrue(active.attempts.single().active)
        assertTrue(LoginGuard.log(now = t0 + 100, active = setOf(first, judge), activeOnly = true, failedOnly = true).attempts.isEmpty())
    }

    @Test
    @DisplayName("the entries beyond the most recent ones are reached a page at a time: those before a certain entry")
    fun pagesOfTheLog() {
        for (i in 1..23) {
            LoginGuard.record(if (i % 2 == 0) "aurora2" else "aurora1", home, if (i % 4 == 0) ApiLoginOutcome.WRONG_PASSWORD else ApiLoginOutcome.SUCCESS, null, t0 + i) { ApiRole.PARTICIPANT }
        }
        val first = LoginGuard.log(limit = 10, now = t0 + 100)
        assertEquals((23L downTo 14L).toList(), first.attempts.map { it.id })
        assertEquals(23, first.matching); assertEquals(0, first.newer); assertEquals(23, first.total)
        val second = LoginGuard.log(limit = 10, now = t0 + 100, before = first.attempts.last().id)
        assertEquals((13L downTo 4L).toList(), second.attempts.map { it.id })
        assertEquals(23, second.matching); assertEquals(10, second.newer)
        val third = LoginGuard.log(limit = 10, now = t0 + 100, before = second.attempts.last().id)
        assertEquals(listOf(3L, 2L, 1L), third.attempts.map { it.id })
        assertEquals(20, third.newer)
        assertTrue(LoginGuard.log(limit = 10, now = t0 + 100, before = 1L).attempts.isEmpty())
        assertEquals(23, LoginGuard.log(limit = 10, now = t0 + 100, before = 1L).newer)
        assertEquals(first, LoginGuard.log(limit = 10, now = t0 + 100, before = Long.MAX_VALUE))

        /* Pages of what matches. */
        val failed = LoginGuard.log(limit = 2, now = t0 + 100, failedOnly = true, before = 20L)
        assertEquals(listOf(16L, 12L), failed.attempts.map { it.id })
        assertEquals(5, failed.matching); assertEquals(1, failed.newer)
        val aurora1 = LoginGuard.log(limit = 3, now = t0 + 100, filter = "aurora1", before = 19L)
        assertEquals(listOf(17L, 15L, 13L), aurora1.attempts.map { it.id })
        assertEquals(12, aurora1.matching); assertEquals(3, aurora1.newer)
        /* The logins that have not ended are marked on every page. */
        val marked = LoginGuard.log(limit = 3, now = t0 + 100, active = setOf(13L, 15L), own = 15L, before = 16L)
        assertEquals(listOf(true, false, true), marked.attempts.map { it.active })
        assertEquals(listOf(true, false, false), marked.attempts.map { it.own })
    }

    @Test
    @DisplayName("neither the log nor its file grows without limit")
    fun limits() {
        val folder = Files.createTempDirectory("dres-login-log-")
        try {
            LoginGuard.configure(3, 10, folder)
            /* The file is started anew at 32 MB; for the test, at a size that the entries of the test exceed several times. */
            assertTrue(LoginGuard.MAX_FILE_BYTES >= 32L * 1024L * 1024L)
            assertEquals(LoginGuard.MAX_FILE_BYTES, LoginGuard.maxFileBytes)
            val size = 3L * 1024L * 1024L
            LoginGuard.maxFileBytes = size
            val count = LoginGuard.MAX_KEPT + 10_000
            var started = System.nanoTime()
            for (i in 0 until count) {
                LoginGuard.record("user$i", "203.0.113.${i % 250}", if (i % 3 == 0) ApiLoginOutcome.SUCCESS else ApiLoginOutcome.UNKNOWN_USER, "a client that says quite a lot about itself, as browsers do", t0 + i)
            }
            val adding = (System.nanoTime() - started) / 1_000_000
            /* One answer hands out so many at most; all of them are kept. */
            val log = LoginGuard.log(Int.MAX_VALUE, t0 + count)
            assertEquals(LoginGuard.MAX_LIMIT, log.attempts.size)
            assertEquals(LoginGuard.MAX_KEPT, log.total)
            assertEquals(LoginGuard.MAX_KEPT, log.matching)
            assertEquals(0, log.newer)
            assertEquals("user${count - 1}", log.attempts.first().username)
            assertEquals(50_000, LoginGuard.MAX_KEPT)

            /* The filter looks at all of them, and the earliest are reached page by page. */
            started = System.nanoTime()
            val found = LoginGuard.log(10, t0 + count, filter = "user10007")
            val filtering = (System.nanoTime() - started) / 1_000_000
            assertEquals(listOf("user10007"), found.attempts.map { it.username })
            assertEquals(1, found.matching)
            assertTrue(LoginGuard.log(10, t0 + count, filter = "user9999").attempts.isEmpty(), "the first ten thousand are not kept anymore")
            val earliest = LoginGuard.log(3, t0 + count, before = 10_004L)
            assertEquals(listOf("user10002", "user10001", "user10000"), earliest.attempts.map { it.username })
            assertEquals(LoginGuard.MAX_KEPT - 3, earliest.newer)
            assertEquals(LoginGuard.MAX_KEPT, earliest.matching)
            assertTrue(filtering < 3000, "looking through the full log took $filtering ms")
            /* The entries share the texts they have in common. */
            assertTrue(log.attempts[0].client === log.attempts[1].client)
            assertTrue(log.attempts[0].address === log.attempts[250].address)

            LoginGuard.close()
            val current = folder.resolve("logins.jsonl"); val previous = folder.resolve("logins.1.jsonl")
            assertTrue(Files.exists(previous), "the file is started anew, the one before it is kept")
            assertTrue(Files.size(previous) <= size + 1024)
            assertTrue(!Files.exists(current) || Files.size(current) <= size + 1024)
            assertEquals(2, Files.list(folder).use { it.count() }.toInt().coerceAtMost(2))

            /* After a restart, the latest entries are there again: as many as the two files hold. */
            LoginGuard.reset()
            started = System.nanoTime()
            LoginGuard.configure(3, 10, folder)
            val reading = (System.nanoTime() - started) / 1_000_000
            val again = LoginGuard.log(10, t0 + count)
            val lines = (Files.readAllLines(previous).size + (if (Files.exists(current)) Files.readAllLines(current).size else 0))
            assertEquals(lines, again.total)
            assertTrue(again.total >= 10_000, "after the restart, ${again.total} entries are there")
            assertEquals("user${count - 1}", again.attempts.first().username)
            assertEquals(count.toLong(), again.attempts.first().id)
            /* The next entry gets the number that follows. */
            assertEquals(count + 1L, LoginGuard.record("next", home, ApiLoginOutcome.SUCCESS, null, t0 + count + 1))
            println("full login log: adding $count entries $adding ms, filter $filtering ms, reading ${again.total} entries $reading ms")
        } finally {
            LoginGuard.reset()
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("the number of user names and addresses that are kept track of is limited; locks are kept")
    fun trackedLimit() {
        repeat(3) { LoginGuard.failed("admin", home, t0) }
        for (i in 0 until LoginGuard.MAX_TRACKED + 500) {
            LoginGuard.failed("name$i", elsewhere, t0 + 1)
        }
        assertTrue(LoginGuard.tracked <= LoginGuard.MAX_TRACKED, "${LoginGuard.tracked}")
        assertTrue(LoginGuard.lockedFor("admin", home, t0 + 2) > 0L, "a lock is not given up to make room")
        /* The latest ones are still counted. */
        assertEquals(1, LoginGuard.failed("name${LoginGuard.MAX_TRACKED + 499}", elsewhere, t0 + 3).attemptsLeft)
    }
}
