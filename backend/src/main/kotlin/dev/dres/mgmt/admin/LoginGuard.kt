package dev.dres.mgmt.admin

import dev.dres.api.rest.types.users.ApiLoginAttempt
import dev.dres.run.audit.LogFiles
import dev.dres.api.rest.types.users.ApiLoginLock
import dev.dres.api.rest.types.users.ApiLoginLog
import dev.dres.api.rest.types.users.ApiLoginOutcome
import dev.dres.api.rest.types.users.ApiRole
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Watches over the logins: after too many failed attempts, further attempts are refused for a while, and every
 * attempt is kept in a log for the administrators.
 *
 * **The lock.** Failed attempts are counted per user name and per address they come from. After [maxAttempts] failed
 * attempts in a row, logins with that user name from that address are refused for [lockMs], without looking at the
 * password; then the count starts anew. A successful login clears the count. Failed attempts that lie further back
 * than [lockMs] are forgotten.
 *
 * The address is part of it for a reason: the user names of a competition are known to everybody who takes part. If
 * failed attempts were counted for the user name alone, anybody could keep another team (or the administrators) from
 * logging in, from anywhere, by entering wrong passwords for them. This way, only logins from the address the failed
 * attempts came from are refused. Computers that share an address (behind the same router) share the count; an
 * administrator can lift a lock at any time ([unlock]), and the log tells where the attempts came from.
 *
 * Addresses of the newer kind (IPv6) are counted by their network (the first half of the address), since a single
 * computer can use any number of addresses of its network.
 *
 * Attempts with the same user name from the same address are checked one after the other ([oneAtATime]), so that
 * a program cannot have many passwords checked at the same moment before the first of them counts as failed.
 *
 * The count and the locks are kept in memory: stopping the server lifts all locks. Whoever is logged in stays
 * logged in; a lock is only about new logins.
 *
 * **The log.** The most recent [MAX_KEPT] attempts are kept in memory and written to the file `logins.jsonl` in the
 * audit folder (one attempt per line; the file is started anew at [MAX_FILE_BYTES], and the one before it is kept as
 * `logins.1.jsonl`), from which they are read again when the server starts. The password is never part of an entry.
 * Attempts that are refused while a lock lasts make a single entry, so that a program that keeps trying cannot flood
 * the log. One answer hands out [MAX_LIMIT] entries at most; the filter looks at all that are kept, and the entries
 * beyond the most recent ones are reached a page at a time.
 *
 * @version 1.0.0
 */
object LoginGuard {

    private val LOGGER = LoggerFactory.getLogger(LoginGuard::class.java)

    /** The number of attempts that are kept in memory. */
    const val MAX_KEPT = 50_000

    /** The number of attempts that are handed out at most with one answer. */
    const val MAX_LIMIT = 5_000

    /** The number of user names and addresses with failed attempts that are kept track of. */
    const val MAX_TRACKED = 20_000

    /**
     * The size at which the file of the log is started anew (bytes). The file before it is kept, so what is read when
     * the server starts is at least this much: more than [MAX_KEPT] entries, however long they are.
     */
    const val MAX_FILE_BYTES = 32L * 1024L * 1024L

    /** What the log calls the outcomes; the filter of the log finds an entry by these words as well. */
    private val OUTCOME_WORDS = mapOf(
        ApiLoginOutcome.SUCCESS to "Logged in",
        ApiLoginOutcome.WRONG_PASSWORD to "Wrong password",
        ApiLoginOutcome.UNKNOWN_USER to "Unknown user",
        ApiLoginOutcome.LOCKED to "Refused (locked)",
        ApiLoginOutcome.UNLOCKED to "Lock lifted",
        ApiLoginOutcome.LOGGED_OFF to "Logged off",
        ApiLoginOutcome.REPLACED to "Ended by a new login"
    )

    /** User names and descriptions of clients are shortened to this many characters. */
    private const val MAX_NAME = 64
    private const val MAX_CLIENT = 160
    private const val MAX_NOTE = 200

    private const val FILE_NAME = "logins.jsonl"
    private const val PREVIOUS_FILE_NAME = "logins.1.jsonl"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** The number of failed attempts after which logins are refused; 0 (or less) if they never are. */
    @Volatile
    var maxAttempts: Int = 5
        private set

    /** How long logins are refused then, in milliseconds. */
    @Volatile
    var lockMs: Long = 300_000L
        private set

    /** The failed attempts for a user name from an address (for an address of the newer kind: from its network, see [network]). */
    private class Failures(val username: String, val address: String, var count: Int, var last: Long) {
        /** Until when logins are refused; 0 if they are not. */
        var lockedUntil = 0L

        /** Since when logins are refused. */
        var lockedSince = 0L

        /** The entry of the log for the attempts that were refused during the current lock. */
        var refused: Entry? = null
    }

    /** An entry of the log; the number of refused attempts it stands for can still grow. */
    private class Entry(var attempt: ApiLoginAttempt) {
        /** The number of attempts the entry stood for when it was written to the file last. */
        var written = attempt.repeats
    }

    /** The failed attempts by user name and address (see [key]); in the order in which they were added. Guarded by this. */
    private val failures = LinkedHashMap<String, Failures>()

    /** The log, oldest entry first. Guarded by this. */
    private val attempts = ArrayDeque<Entry>()

    /** The number the next entry of the log gets. Guarded by this. */
    private var nextId = 1L

    /** The texts the entries have in common (user names, addresses, clients): one copy for all of them. */
    private val shared = LogFiles.Shared()

    /** The size at which the file is started anew: [MAX_FILE_BYTES], unless a test sets a smaller one. */
    @Volatile
    internal var maxFileBytes = MAX_FILE_BYTES

    /** Whose turn it is: attempts with the same user name from the same address wait for one of these (see [oneAtATime]). */
    private val turns = Array(64) { Any() }

    /** The folder the log is written to; null if it is only kept in memory. Guarded by this. */
    private var folder: Path? = null
    private var writer: BufferedWriter? = null
    private var written = 0L

    /** What [failed] reports. */
    class Failure(
        /** The number of attempts that are left before logins are refused; null if they never are. */
        val attemptsLeft: Int?,
        /** For how long logins are refused from now on (milliseconds); 0 if they are not. */
        val lockedFor: Long
    )

    /**
     * Sets the limits and the folder for the log, and reads the log that was written before. Called once when the
     * server starts.
     *
     * @param maxAttempts The number of failed attempts after which logins are refused; 0 to never refuse any.
     * @param lockSeconds How long logins are refused then, in seconds.
     * @param folder The folder for the file of the log; null to keep the log in memory only.
     */
    @Synchronized
    fun configure(maxAttempts: Int, lockSeconds: Int, folder: Path?) {
        this.maxAttempts = maxOf(0, maxAttempts)
        this.lockMs = maxOf(1, lockSeconds) * 1000L
        this.close()
        this.failures.clear()
        this.folder = folder
        this.attempts.clear()
        this.shared.clear()
        this.nextId = 1L
        if (folder != null) {
            /* The attempts that were refused during a lock are one entry; the file has a line for each state of it that was written. */
            val refused = HashMap<String, Entry>()
            for (name in listOf(PREVIOUS_FILE_NAME, FILE_NAME)) {
                val file = folder.resolve(name)
                if (!Files.isRegularFile(file)) continue
                try {
                    Files.newBufferedReader(file, StandardCharsets.UTF_8).useLines { lines ->
                        for (line in lines) {
                            if (line.isBlank()) continue
                            val attempt = try {
                                this.json.decodeFromString<ApiLoginAttempt>(line)
                            } catch (e: Exception) {
                                continue /* A line that was cut off, e.g., when the server was stopped. */
                            }
                            if (attempt.outcome == ApiLoginOutcome.LOCKED) {
                                val id = "${attempt.timestamp}\n${attempt.username}\n${attempt.address}"
                                val known = refused[id]
                                if (known != null) {
                                    if (attempt.repeats > known.attempt.repeats) known.attempt = this.share(attempt)
                                    continue
                                }
                                refused[id] = Entry(this.share(attempt)).also { this.attempts.addLast(it) }
                            } else {
                                this.attempts.addLast(Entry(this.share(attempt)))
                            }
                            /* New entries get numbers beyond the ones there are, so that a number never stands for two entries. */
                            attempt.id?.let { if (it >= this.nextId) this.nextId = it + 1L }
                            while (this.attempts.size > MAX_KEPT) {
                                val dropped = this.attempts.removeFirst().attempt
                                if (dropped.outcome == ApiLoginOutcome.LOCKED) refused.remove("${dropped.timestamp}\n${dropped.username}\n${dropped.address}")
                            }
                        }
                    }
                } catch (e: Exception) {
                    LOGGER.warn("The login log $file could not be read: ${e.message}")
                }
            }
            this.number()
        }
    }

    /**
     * Gives the entries that have no number one, and makes sure that the numbers go up from entry to entry: the log
     * is handed out a page at a time by these numbers. Entries from before there were numbers (they are the earliest
     * ones) get the numbers below the first one that exists, down to zero and below. The caller holds the lock.
     */
    private fun number() {
        var next: Long? = null
        val backwards = this.attempts.listIterator(this.attempts.size)
        while (backwards.hasPrevious()) {
            val entry = backwards.previous()
            val id = entry.attempt.id
            val below = next
            if (id == null || (below != null && id >= below)) {
                /* No number, or one that is out of order (a file that was put together by hand): the one below the entry after it. */
                entry.attempt = entry.attempt.copy(id = (below ?: this.nextId) - 1L)
            }
            next = entry.attempt.id
        }
    }

    /**
     * Runs the given check of an attempt to log in while no other attempt with that user name from that address is
     * being checked. Without this, attempts that arrive at the same moment would all be checked before the first of
     * them counts as failed, and many more passwords than [maxAttempts] could be tried before logins are refused.
     *
     * @param username The user name that was entered.
     * @param address The address the attempt comes from.
     * @param check Looks at the lock ([lockedFor]) and the password, and reports the result ([failed], [succeeded]).
     */
    fun <T> oneAtATime(username: String, address: String, check: () -> T): T =
        synchronized(this.turns[Math.floorMod(key(username, address).hashCode(), this.turns.size)]) { check() }

    /**
     * Tells whether logins with the given user name from the given address are refused at the moment.
     *
     * @return For how long they still are, in milliseconds; 0 if they are not.
     */
    @Synchronized
    fun lockedFor(username: String, address: String, now: Long = System.currentTimeMillis()): Long {
        val key = key(username, address)
        val entry = this.failures[key] ?: return 0L
        if (entry.lockedUntil > now) return entry.lockedUntil - now
        if (entry.lockedUntil > 0L || now - entry.last > this.lockMs) {
            /* The lock is over, or the failed attempts lie far back: the count starts anew. */
            this.failures.remove(key)
            this.settle(entry)
        }
        return 0L
    }

    /**
     * Takes note of a failed attempt to log in. With it, logins may be refused from now on.
     *
     * @param username The user name that was entered.
     * @param address The address the attempt came from.
     * @return What follows from it for the next attempts.
     */
    @Synchronized
    fun failed(username: String, address: String, now: Long = System.currentTimeMillis()): Failure {
        val limit = this.maxAttempts
        if (limit <= 0) return Failure(null, 0L)
        val key = key(username, address)
        var entry = this.failures[key]
        if (entry != null && entry.lockedUntil <= now && (entry.lockedUntil > 0L || now - entry.last > this.lockMs)) {
            this.failures.remove(key)
            this.settle(entry)
            entry = null
        }
        if (entry == null) {
            entry = Failures(shorten(username, MAX_NAME).lowercase(), network(address), 0, now)
            this.failures[key] = entry
            this.makeRoom(now)
        }
        entry.count++
        entry.last = now
        if (entry.count >= limit && entry.lockedUntil <= now) {
            entry.lockedSince = now
            entry.lockedUntil = now + this.lockMs
            entry.refused = null
            LOGGER.info("Logins as '${entry.username}' from ${entry.address} are refused for ${this.lockMs / 1000} s after ${entry.count} failed attempts.")
        }
        return Failure(maxOf(0, limit - entry.count), if (entry.lockedUntil > now) entry.lockedUntil - now else 0L)
    }

    /** Takes note of a successful login: earlier failed attempts with that user name from that address do not count anymore. */
    @Synchronized
    fun succeeded(username: String, address: String) {
        this.failures.remove(key(username, address))
    }

    /**
     * Adds an attempt to the log.
     *
     * @param username The user name that was entered.
     * @param address The address the attempt came from.
     * @param outcome How the attempt has ended.
     * @param client What the client says it is (header User-Agent), if it says so.
     * @param role Provides the role of the user with that name, if there is one. Only asked when an entry is added.
     * @return The number of the entry of the log that stands for the attempt.
     */
    @Synchronized
    fun record(username: String, address: String, outcome: ApiLoginOutcome, client: String?, now: Long = System.currentTimeMillis(), role: () -> ApiRole? = { null }): Long? {
        if (outcome == ApiLoginOutcome.LOCKED) {
            /* All attempts that are refused while a lock lasts make one entry. */
            val locked = this.failures[key(username, address)]
            val known = locked?.refused
            if (known != null) {
                val repeats = known.attempt.repeats + 1
                known.attempt = known.attempt.copy(repeats = repeats, last = now)
                /*
                 * The file gets the new state each time the number has doubled (and at the end of the lock, see settle):
                 * a few lines, however often a program tries.
                 */
                if (repeats and (repeats - 1) == 0) this.settle(locked)
                return known.attempt.id
            }
            val entry = this.add(ApiLoginAttempt(now, shorten(username, MAX_NAME), address, outcome, safe(role), shortenOrNull(client, MAX_CLIENT)))
            locked?.refused = entry
            return entry.attempt.id
        }
        return this.add(ApiLoginAttempt(now, shorten(username, MAX_NAME), address, outcome, safe(role), shortenOrNull(client, MAX_CLIENT))).attempt.id
    }

    /**
     * Takes note that the session of a login was ended from outside: by an administrator
     * ([ApiLoginOutcome.LOGGED_OFF]) or by a later login of the same user ([ApiLoginOutcome.REPLACED]). This is not
     * an attempt to log in and has nothing to do with the locks.
     *
     * @param username The name of the user whose session was ended.
     * @param address The address the session was used from, i.e., the one of the login that started it.
     * @param outcome [ApiLoginOutcome.LOGGED_OFF] or [ApiLoginOutcome.REPLACED].
     * @param role The role of the user.
     * @param client What the client of the session said it is.
     * @param by The name of the administrator who has ended the session.
     * @param note What has ended the session otherwise.
     * @return The number of the entry.
     */
    @Synchronized
    fun ended(username: String, address: String, outcome: ApiLoginOutcome, role: ApiRole?, client: String?, by: String? = null, note: String? = null, now: Long = System.currentTimeMillis()): Long? {
        require(outcome == ApiLoginOutcome.LOGGED_OFF || outcome == ApiLoginOutcome.REPLACED) { "Not a way a session is ended: $outcome" }
        return this.add(
            ApiLoginAttempt(
                now, shorten(username, MAX_NAME), address, outcome, role, shortenOrNull(client, MAX_CLIENT),
                by = shortenOrNull(by, MAX_NAME), note = shortenOrNull(note, MAX_NOTE)
            )
        ).attempt.id
    }

    /**
     * Returns the log for the administrators.
     *
     * @param limit The number of attempts to return at most (the most recent ones that match).
     * @param active The numbers of the entries of the logins whose sessions still exist: these are marked as active.
     * @param own The number of the entry of the login of whoever asks; it is marked as their own.
     * @param activeOnly True to return only the logins whose sessions still exist.
     * @param sessions The number of sessions there are at the moment.
     * @param filter Only entries that contain this text are returned (in the user name, the address, the role, the
     * outcome, the client, who has lifted a lock or logged a client off, or the note); upper and lower case do not
     * matter. Null or blank for all.
     * @param failedOnly True to return only the attempts that did not get in.
     * @param before Only entries with a smaller number than this are returned, i.e., entries from before that one:
     * this is how the entries beyond the most recent ones are reached, a page at a time. Null for the most recent.
     */
    fun log(
        limit: Int = MAX_LIMIT,
        now: Long = System.currentTimeMillis(),
        active: Set<Long> = emptySet(),
        own: Long? = null,
        activeOnly: Boolean = false,
        sessions: Int = 0,
        filter: String? = null,
        failedOnly: Boolean = false,
        before: Long? = null
    ): ApiLoginLog {
        /* The entries are looked through without holding the lock, so that no login waits for it: what an entry says is never changed, only replaced. */
        val snapshot: Array<ApiLoginAttempt?>
        val locks: List<ApiLoginLock>
        val maxAttempts: Int
        val lockSeconds: Int
        synchronized(this) {
            snapshot = arrayOfNulls(this.attempts.size)
            var index = 0
            for (entry in this.attempts) snapshot[index++] = entry.attempt
            locks = this.locks(now)
            maxAttempts = this.maxAttempts
            lockSeconds = (this.lockMs / 1000L).toInt()
        }
        val count = limit.coerceIn(0, MAX_LIMIT)
        val needle = filter?.trim()?.takeIf { it.isNotEmpty() }
        val recent = ArrayList<ApiLoginAttempt>(minOf(count, snapshot.size))
        var matching = 0
        var newer = 0
        for (index in snapshot.indices.reversed()) {
            val attempt = snapshot[index] ?: continue
            val isActive = attempt.outcome == ApiLoginOutcome.SUCCESS && attempt.id != null && attempt.id in active
            if (activeOnly && !isActive) continue
            if (failedOnly && !isFailure(attempt.outcome)) continue
            if (needle != null && !matches(attempt, needle)) continue
            matching++
            val id = attempt.id
            if (before != null && (id == null || id >= before)) {
                newer++
            } else if (recent.size < count) {
                recent.add(if (isActive) attempt.copy(active = true, own = attempt.id == own) else attempt)
            }
        }
        return ApiLoginLog(recent, locks, snapshot.size, maxAttempts, lockSeconds, now, sessions, matching, newer)
    }

    /** True for the outcomes of an attempt that did not get in. */
    fun isFailure(outcome: ApiLoginOutcome): Boolean =
        outcome == ApiLoginOutcome.WRONG_PASSWORD || outcome == ApiLoginOutcome.UNKNOWN_USER || outcome == ApiLoginOutcome.LOCKED

    /** True, if the given entry contains the given text in one of the places the filter looks at. */
    private fun matches(attempt: ApiLoginAttempt, needle: String): Boolean {
        fun has(text: String?) = text != null && text.contains(needle, ignoreCase = true)
        return has(attempt.username) || has(attempt.address) || has(attempt.role?.name) || has(OUTCOME_WORDS[attempt.outcome]) || has(attempt.outcome.name) ||
            has(attempt.client) || has(attempt.by) || has(attempt.note)
    }

    /** Returns the locks that are in place at the moment, the one that ends last first. */
    @Synchronized
    fun locks(now: Long = System.currentTimeMillis()): List<ApiLoginLock> = this.failures.values
        .filter { it.lockedUntil > now }
        .map { ApiLoginLock(it.username, it.address, it.count, it.lockedSince, it.lockedUntil) }
        .sortedByDescending { it.until }

    /**
     * Lifts the locks for a user name: logins are possible again, and the failed attempts do not count anymore.
     *
     * @param username The user name.
     * @param address The address the lock is for; null (or blank) for all addresses.
     * @param by The name of the administrator who lifts the lock, for the log.
     * @return The number of locks that were lifted.
     */
    @Synchronized
    fun unlock(username: String, address: String?, by: String?, now: Long = System.currentTimeMillis()): Int {
        val name = shorten(username, MAX_NAME).lowercase()
        val network = address?.takeIf { it.isNotBlank() }?.let { network(it.trim()) }
        val lifted = this.failures.entries.filter { (_, entry) -> entry.username == name && (network == null || entry.address == network) }
        var locks = 0
        for ((key, entry) in lifted) {
            this.failures.remove(key)
            this.settle(entry)
            if (entry.lockedUntil > now) {
                locks++
                this.add(ApiLoginAttempt(now, entry.username, entry.address, ApiLoginOutcome.UNLOCKED, by = by?.let { shorten(it, MAX_NAME) }))
            }
        }
        return locks
    }

    /** Lifts all locks; returns their number. For the console of the server. */
    @Synchronized
    fun unlockAll(by: String?, now: Long = System.currentTimeMillis()): Int {
        val names = this.failures.values.filter { it.lockedUntil > now }.map { it.username }.distinct()
        return names.sumOf { this.unlock(it, null, by, now) }
    }

    /** Writes what is not in the file of the log yet, and closes the file. Called when the server stops. */
    @Synchronized
    fun close() {
        this.failures.values.forEach { this.settle(it) }
        this.closeFile()
    }

    /** Closes the file of the log. The caller holds the lock. */
    private fun closeFile() {
        try {
            this.writer?.close()
        } catch (e: Exception) {
            /* Nothing to be done about it. */
        }
        this.writer = null
    }

    /** Brings the file up to date on the attempts that were refused during a lock, if it is not. The caller holds the lock. */
    private fun settle(failures: Failures) {
        val entry = failures.refused ?: return
        if (entry.attempt.repeats > entry.written) {
            entry.written = entry.attempt.repeats
            this.write(entry.attempt)
        }
    }

    /** Forgets everything; for tests. */
    @Synchronized
    internal fun reset() {
        this.close()
        this.failures.clear()
        this.attempts.clear()
        this.shared.clear()
        this.maxFileBytes = MAX_FILE_BYTES
        this.nextId = 1L
        this.folder = null
        this.maxAttempts = 5
        this.lockMs = 300_000L
    }

    /** The number of user names and addresses with failed attempts that are kept track of at the moment; for tests. */
    @get:Synchronized
    internal val tracked: Int
        get() = this.failures.size

    /** Adds an entry to the log, with a number of its own, and writes it to the file. The caller holds the lock. */
    private fun add(attempt: ApiLoginAttempt): Entry {
        val entry = Entry(this.share(attempt.copy(id = this.nextId++)))
        this.attempts.addLast(entry)
        while (this.attempts.size > MAX_KEPT) this.attempts.removeFirst()
        this.write(entry.attempt)
        return entry
    }

    /** The given entry with the texts it has in common with other entries replaced by the copies all of them share. */
    private fun share(attempt: ApiLoginAttempt): ApiLoginAttempt = attempt.copy(
        username = this.shared.of(attempt.username) ?: attempt.username,
        address = this.shared.of(attempt.address) ?: attempt.address,
        client = this.shared.of(attempt.client),
        by = this.shared.of(attempt.by),
        note = this.shared.of(attempt.note)
    )

    /** Appends an attempt to the file of the log; a failure to do so must not get in the way of a login. */
    private fun write(attempt: ApiLoginAttempt) {
        val folder = this.folder ?: return
        try {
            var writer = this.writer
            if (writer == null) {
                Files.createDirectories(folder)
                val file = folder.resolve(FILE_NAME)
                this.written = if (Files.exists(file)) Files.size(file) else 0L
                val cutOff = LogFiles.endsWithoutLineBreak(file)
                writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                this.writer = writer
                if (cutOff) {
                    /* The last line was cut off (the server was stopped while writing): the new entry gets a line of its own. */
                    writer.newLine()
                    this.written += 1L
                }
            }
            val line = this.json.encodeToString(attempt)
            writer.write(line)
            writer.newLine()
            writer.flush()
            this.written += line.length + 1L
            if (this.written > this.maxFileBytes) {
                /* The file is started anew; the one before it is kept. */
                this.closeFile()
                Files.move(folder.resolve(FILE_NAME), folder.resolve(PREVIOUS_FILE_NAME), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            LOGGER.warn("An entry of the login log could not be written: ${e.message}")
            this.closeFile()
        }
    }

    /** Lets go of failed attempts that do not matter anymore, and of the oldest ones if there are still too many. The caller holds the lock. */
    private fun makeRoom(now: Long) {
        if (this.failures.size <= MAX_TRACKED) return
        val iterator = this.failures.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.lockedUntil <= now && now - entry.last > this.lockMs) {
                this.settle(entry)
                iterator.remove()
            }
        }
        val oldest = this.failures.values.iterator()
        while (this.failures.size > MAX_TRACKED && oldest.hasNext()) {
            val entry = oldest.next()
            if (entry.lockedUntil <= now) {
                this.settle(entry)
                oldest.remove()
            }
        }
    }

    private fun safe(role: () -> ApiRole?): ApiRole? = try {
        role()
    } catch (e: Exception) {
        null
    }

    /** What failed attempts are counted for: the user name as the server looks it up, and where the attempts come from. */
    private fun key(username: String, address: String): String = shorten(username, MAX_NAME).lowercase() + "\n" + network(address)

    /**
     * What is taken as the origin of attempts from the given address: the address itself or, for an address of the
     * newer kind (IPv6), its network (the first 64 bits).
     */
    internal fun network(address: String): String {
        if (!address.contains(':') || address.endsWith("::/64")) return address
        val literal = address.removeSurrounding("[", "]").substringBefore('%')
        /* Only what is written as an address is taken apart; a name would be looked up, which is not wanted here. */
        if (!literal.all { it == ':' || it == '.' || it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return address
        return try {
            val bytes = InetAddress.getByName(literal).address
            if (bytes.size == 16) {
                (0 until 4).joinToString(":") { i -> Integer.toHexString(((bytes[2 * i].toInt() and 0xff) shl 8) or (bytes[2 * i + 1].toInt() and 0xff)) } + "::/64"
            } else {
                bytes.joinToString(".") { (it.toInt() and 0xff).toString() }
            }
        } catch (e: Exception) {
            address
        }
    }

    /** Shortens a text for the log and removes what does not belong into a line of it. */
    private fun shorten(text: String, max: Int): String {
        val clean = text.trim().filter { !it.isISOControl() }
        return if (clean.length <= max) clean else clean.take(max - 1) + "\u2026"
    }

    /** Like [shorten]; null if there is no text (or nothing is left of it). */
    private fun shortenOrNull(text: String?, max: Int): String? = text?.let { shorten(it, max) }?.takeIf { it.isNotEmpty() }
}
