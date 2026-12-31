package dev.dres.run.audit

import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLog
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogEntry
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogOutcome
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.data.model.submissions.DbAnswerSet
import kotlinx.dnq.query.asSequence
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.IdentityHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The submission log for the administrators: every attempt to submit, whether the submission was taken (and with
 * what verdict) or rejected (and why), by whom, for which evaluation and task, and from where.
 *
 * The submissions that are taken are stored with their evaluation anyway. What the log adds is everything in one
 * place and in the order of time, and above all the attempts that were *not* taken, which leave no other trace an
 * administrator could look at: a participant who is not logged in anymore, a submission after the end of the task, a
 * media item that does not exist, the limit of submissions that is reached.
 *
 * **What is kept.** The most recent [MAX_KEPT] entries are kept in memory and written to the file
 * `submissions.jsonl` in the audit folder (one entry per line; the file is started anew at [MAX_FILE_BYTES], and the
 * one before it is kept as `submissions.1.jsonl`), from which they are read again when the server starts. The session
 * of a request is never part of an entry. Nothing of an entry is withheld from the administrators, whatever the task:
 * the log is for them only.
 *
 * The entries share the texts they have in common (the names of users, teams, evaluations and tasks, addresses,
 * clients, reasons), so that a full log takes some tens of megabytes of memory rather than a multiple of that.
 *
 * An attempt that is rejected again and again (the same user and address, the same content, the same reason, within
 * [COLLAPSE_MS] of the attempt before) makes a single entry that counts the attempts, so that a program that keeps
 * trying cannot flood the log. Nor can somebody who sends ever different requests in order to push everything else
 * out of the log: of one user (or, if nobody is logged in, one address), no more than [MAX_REJECTED_PER_SOURCE]
 * rejected attempts make entries of their own within [COLLAPSE_MS]; the ones beyond that are counted by one entry. A
 * submission that is taken always makes an entry of its own.
 *
 * The verdict of an entry is the one the submission had when it arrived (what the client was told). If the verdict
 * changes later (a judge decides, an administrator changes it), the entry says so in addition ([verdict]).
 *
 * **What it costs.** Taking note of an attempt means adding an entry to a list in memory. The file is written by a
 * thread of its own, so that a submission never waits for the disk; if that thread cannot keep up, lines for the file
 * are left out (and counted, see [dropped]) rather than kept without limit.
 *
 * @version 1.0.0
 */
object SubmissionLog {

    private val LOGGER = LoggerFactory.getLogger(SubmissionLog::class.java)

    /** The number of entries that are kept in memory. */
    const val MAX_KEPT = 100_000

    /** The number of entries that are handed out at most with one answer. */
    const val MAX_LIMIT = 5_000

    /**
     * The size at which the file of the log is started anew (bytes). The file before it is kept, so what is read when
     * the server starts is at least this much: several times [MAX_KEPT] entries of the usual size.
     */
    const val MAX_FILE_BYTES = 128L * 1024L * 1024L

    /** An attempt that is rejected like the one before it within this time (milliseconds) is counted with it. */
    const val COLLAPSE_MS = 60_000L

    /**
     * The number of rejected attempts of one user (or, if nobody is logged in, of one address) that make entries of
     * their own within [COLLAPSE_MS]; further ones are counted by a single entry, whatever they are.
     */
    const val MAX_REJECTED_PER_SOURCE = 20

    /** The number of answers of a submission that are kept. */
    const val MAX_ANSWERS = 8

    /** The number of lines that can wait for the file at a time. */
    private const val MAX_QUEUED = 50_000

    /** The number of rejected attempts that are remembered in order to count attempts like them. */
    private const val MAX_RECENT = 2_000

    /** Texts are shortened to these many characters. */
    private const val MAX_NAME = 128
    private const val MAX_TEXT = 200
    private const val MAX_REASON = 300
    private const val MAX_CLIENT = 160

    private const val FILE_NAME = "submissions.jsonl"
    private const val PREVIOUS_FILE_NAME = "submissions.1.jsonl"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** What a rejection by a filter of a task says before the reason: the ID in it is different for every attempt. */
    private val REJECTED_PREFIX = Regex("^Submission [0-9a-fA-F-]{8,64} was rejected by filter: ")

    /**
     * What is known about an attempt to submit before it is clear what becomes of it. Whoever handles the attempt
     * fills in what it learns on the way.
     *
     * @param address The address the attempt comes from.
     * @param client What the client says it is (header User-Agent).
     * @param evaluationId The ID of the evaluation, as the request states it.
     * @param timestamp When the attempt arrived (milliseconds).
     */
    class Attempt(val address: String, val client: String?, val evaluationId: String?, val timestamp: Long = System.currentTimeMillis()) {
        var evaluation: String? = null
        var taskId: String? = null
        var task: String? = null
        var user: String? = null
        var team: String? = null
        var answers: List<ApiSubmissionLogAnswer> = emptyList()
        var moreAnswers: Int = 0

        /** Takes what was submitted from the given [ApiClientSubmission]. */
        fun submitted(submission: ApiClientSubmission) {
            val all = submission.answerSets.flatMap { it.answers }
            this.answers = all.take(MAX_ANSWERS).map {
                ApiSubmissionLogAnswer(
                    shortenOrNull(it.mediaItemName, MAX_NAME),
                    shortenOrNull(it.mediaItemCollectionName, MAX_NAME),
                    it.start,
                    it.end,
                    shortenOrNull(it.text, MAX_TEXT)
                )
            }
            this.moreAnswers = maxOf(0, all.size - MAX_ANSWERS)
        }
    }

    /** An entry of the log; what it says can still change (the number of attempts it stands for, the verdict). */
    private class Entry(var entry: ApiSubmissionLogEntry) {
        /** The number of attempts the entry stood for when it was handed to the file last. */
        var written = entry.repeats

        /** False, once the entry has been dropped from the log to make room. */
        var kept = true
    }

    /** The log, oldest entry first. Guarded by this. */
    private val entries = ArrayDeque<Entry>()

    /** The entries of the submissions that were taken, by the ID of the submission. Guarded by this. */
    private val bySubmission = HashMap<String, Entry>()

    /** The latest rejected attempts by what they have in common with attempts like them (see [sameAs]). Guarded by this. */
    private val recent = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = this.size > MAX_RECENT
    }

    /**
     * How many rejected attempts of a source have made entries of their own lately, and the entry that counts the
     * ones beyond the limit.
     */
    private class Burst(var since: Long) {
        var entries = 0
        var further: Entry? = null
    }

    /** The [Burst]s by source: the name of the user or, if nobody is logged in, the address. Guarded by this. */
    private val bursts = object : LinkedHashMap<String, Burst>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Burst>?): Boolean = this.size > MAX_RECENT
    }

    /** The texts the entries have in common (see [share]). */
    private val shared = LogFiles.Shared()

    /** The size at which the file is started anew: [MAX_FILE_BYTES], unless a test sets a smaller one. */
    @Volatile
    internal var maxFileBytes = MAX_FILE_BYTES

    /** The number the next entry gets. Guarded by this. */
    private var nextId = 1L

    /** The submissions that were taken and the attempts that were rejected among the entries that are kept. Guarded by this. */
    private var accepted = 0
    private var rejected = 0

    /** Writes the file of the log; null, if the log is only kept in memory. Guarded by this. */
    private var sink: Sink? = null

    /** The number of lines that were not written to the file, because too many were waiting for it. */
    private val droppedLines = AtomicLong()

    /** See [droppedLines]. */
    val dropped: Long
        get() = this.droppedLines.get()

    /**
     * Sets the folder for the file of the log and reads the log that was written before. Called once when the server
     * starts.
     *
     * @param folder The folder for the file of the log; null to keep the log in memory only.
     */
    @Synchronized
    fun configure(folder: Path?) {
        this.close()
        this.clear()
        if (folder == null) return
        val read = LinkedHashMap<Long, Entry>()
        var last = 0L
        for (name in listOf(PREVIOUS_FILE_NAME, FILE_NAME)) {
            val file = folder.resolve(name)
            if (!Files.isRegularFile(file)) continue
            try {
                Files.newBufferedReader(file, StandardCharsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        val entry = try {
                            this.json.decodeFromString<ApiSubmissionLogEntry>(line)
                        } catch (e: Exception) {
                            continue /* A line that was cut off, e.g., when the server was stopped. */
                        }
                        /* An entry that has changed (more attempts, another verdict) has a line for each state that was written; the last one counts. */
                        val known = read[entry.id]
                        if (known != null) known.entry = entry else read[entry.id] = Entry(entry)
                        if (entry.id > last) last = entry.id
                        /* The files can hold many more entries than are kept: the earliest ones are let go while reading. */
                        if (read.size > 2 * MAX_KEPT) {
                            val earliest = read.entries.iterator()
                            while (read.size > MAX_KEPT && earliest.hasNext()) {
                                earliest.next()
                                earliest.remove()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                LOGGER.warn("The submission log $file could not be read: ${e.message}")
            }
        }
        for (entry in read.values.sortedBy { it.entry.id }) {
            entry.written = entry.entry.repeats
            this.keep(entry)
        }
        /* New entries get numbers beyond all that were read, also beyond those that are not kept anymore. */
        this.nextId = last + 1L
        this.sink = Sink(folder)
    }

    /**
     * Takes note of a submission that was taken.
     *
     * @param attempt What is known about the attempt.
     * @param submissionId The ID of the submission.
     * @param verdict The verdict of the submission, as the client is told.
     * @param remark What there is to say about it beyond the verdict, if anything.
     */
    fun accepted(attempt: Attempt, submissionId: String, verdict: ApiVerdictStatus, remark: String? = null) = safely {
        synchronized(this) {
            val entry = Entry(
                ApiSubmissionLogEntry(
                    id = this.nextId++,
                    timestamp = attempt.timestamp,
                    outcome = ApiSubmissionLogOutcome.ACCEPTED,
                    address = shorten(attempt.address, MAX_NAME),
                    evaluationId = shortenOrNull(attempt.evaluationId, MAX_NAME),
                    evaluation = shortenOrNull(attempt.evaluation, MAX_NAME),
                    taskId = shortenOrNull(attempt.taskId, MAX_NAME),
                    task = shortenOrNull(attempt.task, MAX_NAME),
                    user = shortenOrNull(attempt.user, MAX_NAME),
                    team = shortenOrNull(attempt.team, MAX_NAME),
                    answers = attempt.answers,
                    moreAnswers = attempt.moreAnswers,
                    verdict = verdict,
                    reason = shortenOrNull(remark, MAX_REASON),
                    submissionId = shorten(submissionId, MAX_NAME),
                    client = shortenOrNull(attempt.client, MAX_CLIENT)
                )
            )
            this.keep(entry)
            this.sink?.write(entry.entry)
        }
    }

    /**
     * Takes note of an attempt to submit that was rejected.
     *
     * @param attempt What is known about the attempt.
     * @param code The HTTP status of the answer.
     * @param reason Why the attempt was rejected, as the client is told.
     */
    fun rejected(attempt: Attempt, code: Int, reason: String?) = safely {
        val why = shortenOrNull(reason?.replace(REJECTED_PREFIX, ""), MAX_REASON) ?: "No reason was given."
        synchronized(this) {
            val now = attempt.timestamp
            val key = sameAs(attempt, code, why)
            val known = this.recent[key]
            if (known != null && known.kept && now - (known.entry.last ?: known.entry.timestamp) <= COLLAPSE_MS) {
                /* The same attempt once more: it is counted with the entry there is. */
                val repeats = known.entry.repeats + 1
                known.entry = known.entry.copy(repeats = repeats, last = maxOf(now, known.entry.timestamp))
                this.rejected++
                /* The file gets the new state each time the number has doubled (and at the end, see close): a few lines, however often a program tries. */
                if (repeats and (repeats - 1) == 0) {
                    known.written = repeats
                    this.sink?.write(known.entry)
                }
                return@safely
            }
            /* Many different attempts of one source in a short time: beyond the limit, they are counted by one entry. */
            val source = attempt.user?.let { "user\n$it" } ?: "address\n${attempt.address}"
            val burst = this.bursts.getOrPut(source) { Burst(now) }
            if (now - burst.since > COLLAPSE_MS || now < burst.since) {
                burst.since = now
                burst.entries = 0
                burst.further = null
            }
            val further = burst.entries >= MAX_REJECTED_PER_SOURCE
            if (further) {
                val counting = burst.further?.takeIf { it.kept }
                if (counting != null) {
                    val repeats = counting.entry.repeats + 1
                    counting.entry = counting.entry.copy(repeats = repeats, last = maxOf(now, counting.entry.timestamp))
                    this.rejected++
                    if (repeats and (repeats - 1) == 0) {
                        counting.written = repeats
                        this.sink?.write(counting.entry)
                    }
                    return@safely
                }
            }
            val entry = Entry(
                ApiSubmissionLogEntry(
                    id = this.nextId++,
                    timestamp = now,
                    outcome = ApiSubmissionLogOutcome.REJECTED,
                    address = shorten(attempt.address, MAX_NAME),
                    evaluationId = shortenOrNull(attempt.evaluationId, MAX_NAME),
                    evaluation = shortenOrNull(attempt.evaluation, MAX_NAME),
                    taskId = shortenOrNull(attempt.taskId, MAX_NAME),
                    task = shortenOrNull(attempt.task, MAX_NAME),
                    user = shortenOrNull(attempt.user, MAX_NAME),
                    team = shortenOrNull(attempt.team, MAX_NAME),
                    answers = if (further) emptyList() else attempt.answers,
                    moreAnswers = if (further) 0 else attempt.moreAnswers,
                    code = code,
                    reason = if (further) {
                        shorten("More than $MAX_REJECTED_PER_SOURCE rejected attempts within a minute: this entry counts the further ones, whatever they were. The first of them: $why", MAX_REASON)
                    } else {
                        why
                    },
                    client = shortenOrNull(attempt.client, MAX_CLIENT)
                )
            )
            this.keep(entry)
            if (further) {
                burst.further = entry
            } else {
                burst.entries++
                this.recent[key] = entry
            }
            this.sink?.write(entry.entry)
        }
    }

    /**
     * Tells whether the log has an entry for the submission with the given ID; whoever is about to report a changed
     * verdict ([verdict]) can save the effort of finding it out otherwise.
     */
    @Synchronized
    fun knows(submissionId: String): Boolean = this.bySubmission.containsKey(submissionId)

    /**
     * Takes note of the verdict a submission has now. Nothing happens if the log has no entry for the submission, or
     * if the entry says so already.
     *
     * @param submissionId The ID of the submission.
     * @param verdict The verdict of the submission as a whole.
     */
    fun verdict(submissionId: String, verdict: ApiVerdictStatus, now: Long = System.currentTimeMillis()) = safely {
        synchronized(this) {
            val known = this.bySubmission[submissionId] ?: return@safely
            val current = known.entry.verdictNow ?: known.entry.verdict
            if (current == verdict) return@safely
            known.entry = known.entry.copy(verdictNow = verdict.takeIf { it != known.entry.verdict }, verdictChanged = now)
            this.sink?.write(known.entry)
        }
    }

    /**
     * Takes note of the verdict of the submission the given answer set belongs to, as it is now. Called when an answer
     * set has been changed, with whatever has changed about it; requires an ongoing transaction. Nothing is looked up
     * for a submission the log has no entry for.
     *
     * @param answerSet The [DbAnswerSet] that has changed.
     */
    fun changed(answerSet: DbAnswerSet) = safely {
        val submission = answerSet.submission
        val submissionId = submission.submissionId
        if (!this.knows(submissionId)) return@safely
        val verdict = overall(submission.answerSets.asSequence().map { it.status.toApi() }.toList()) ?: return@safely
        this.verdict(submissionId, verdict)
    }

    /**
     * The verdict of a submission as a whole, as the client is told when it submits: the verdict most of its answer
     * sets have (as a rule, a submission has one answer set). Among verdicts that are equally frequent, the first of
     * correct, wrong, undecidable and not judged yet counts.
     *
     * @param verdicts The verdicts of the answer sets of the submission.
     * @return The verdict; null without answer sets.
     */
    fun overall(verdicts: List<ApiVerdictStatus>): ApiVerdictStatus? {
        if (verdicts.isEmpty()) return null
        val counts = verdicts.groupingBy { it }.eachCount()
        val most = counts.values.max()
        return listOf(ApiVerdictStatus.CORRECT, ApiVerdictStatus.WRONG, ApiVerdictStatus.UNDECIDABLE, ApiVerdictStatus.INDETERMINATE).first { counts[it] == most }
    }

    /**
     * Returns the log for the administrators.
     *
     * @param limit The number of entries to return at most (the most recent ones that match).
     * @param filter Only entries that contain this text are returned (in the names of user, team, evaluation and task,
     * the address, the result, the reason, what was submitted, or the client); upper and lower case do not matter.
     * Null or blank for all.
     * @param rejectedOnly True to return only the attempts that were rejected.
     * @param before Only entries with a smaller number than this are returned, i.e., entries from before that one:
     * this is how the entries beyond the most recent ones are reached, a page at a time. Null for the most recent.
     */
    fun log(limit: Int = MAX_LIMIT, filter: String? = null, rejectedOnly: Boolean = false, before: Long? = null, now: Long = System.currentTimeMillis()): ApiSubmissionLog {
        /* The entries are looked through without holding the lock, so that no submission waits for it: what an entry says is never changed, only replaced. */
        val snapshot: Array<ApiSubmissionLogEntry?>
        val accepted: Int
        val rejected: Int
        synchronized(this) {
            snapshot = arrayOfNulls(this.entries.size)
            var index = 0
            for (entry in this.entries) snapshot[index++] = entry.entry
            accepted = this.accepted
            rejected = this.rejected
        }
        val count = limit.coerceIn(0, MAX_LIMIT)
        val needle = filter?.trim()?.takeIf { it.isNotEmpty() }
        val result = ArrayList<ApiSubmissionLogEntry>(minOf(count, snapshot.size))
        /* The entries share most of their texts: whether such a text contains what is looked for is found out once. */
        val looked = IdentityHashMap<String, Boolean>()
        var matching = 0
        var newer = 0
        for (index in snapshot.indices.reversed()) {
            val entry = snapshot[index] ?: continue
            if (rejectedOnly && entry.outcome != ApiSubmissionLogOutcome.REJECTED) continue
            if (needle != null && !matches(entry, needle, looked)) continue
            matching++
            if (before != null && entry.id >= before) {
                newer++
            } else if (result.size < count) {
                result.add(entry)
            }
        }
        return ApiSubmissionLog(result, matching, snapshot.size, accepted, rejected, now, newer)
    }

    /**
     * Returns the entry with the given number, as it is by now.
     *
     * @return The entry; null, if the log does not have it (anymore).
     */
    @Synchronized
    fun entry(id: Long): ApiSubmissionLogEntry? {
        /* The entries are in the order of their numbers. */
        var low = 0
        var high = this.entries.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val found = this.entries[middle].entry
            when {
                found.id < id -> low = middle + 1
                found.id > id -> high = middle - 1
                else -> return found
            }
        }
        return null
    }

    /** Hands everything that is not in the file of the log yet to the file, and closes it. Called when the server stops. */
    @Synchronized
    fun close() {
        val sink = this.sink ?: return
        /* Attempts that were counted with an entry since the entry was written last. */
        for (entry in this.recent.values + this.bursts.values.mapNotNull { it.further }) {
            if (entry.kept && entry.entry.repeats > entry.written) {
                entry.written = entry.entry.repeats
                sink.write(entry.entry)
            }
        }
        sink.close()
        this.sink = null
    }

    /** Waits until everything that was handed to the file of the log so far is in the file; for tests. */
    internal fun flush() {
        val sink = synchronized(this) { this.sink } ?: return
        sink.flush()
    }

    /** Forgets everything; for tests. */
    @Synchronized
    internal fun reset() {
        this.close()
        this.clear()
        this.maxFileBytes = MAX_FILE_BYTES
    }

    /** Empties the log in memory. The caller holds the lock. */
    private fun clear() {
        this.entries.clear()
        this.bySubmission.clear()
        this.recent.clear()
        this.bursts.clear()
        this.shared.clear()
        this.nextId = 1L
        this.accepted = 0
        this.rejected = 0
        this.droppedLines.set(0L)
    }

    /** Adds an entry to the log in memory and drops the oldest ones, if there are too many. The caller holds the lock. */
    private fun keep(entry: Entry) {
        entry.entry = this.share(entry.entry)
        this.entries.addLast(entry)
        if (entry.entry.outcome == ApiSubmissionLogOutcome.ACCEPTED) {
            this.accepted++
            entry.entry.submissionId?.let { this.bySubmission[it] = entry }
        } else {
            this.rejected += entry.entry.repeats
        }
        while (this.entries.size > MAX_KEPT) {
            val dropped = this.entries.removeFirst()
            dropped.kept = false
            if (dropped.entry.outcome == ApiSubmissionLogOutcome.ACCEPTED) {
                this.accepted--
                dropped.entry.submissionId?.let { this.bySubmission.remove(it, dropped) }
            } else {
                this.rejected -= dropped.entry.repeats
            }
        }
    }

    /**
     * The given entry with the texts it has in common with other entries replaced by the copies all of them share,
     * and with its answers in a list that is no larger than it has to be.
     */
    private fun share(entry: ApiSubmissionLogEntry): ApiSubmissionLogEntry {
        val shared = this.shared
        val answers = when (entry.answers.size) {
            0 -> emptyList()
            1 -> listOf(share(entry.answers[0]))
            else -> ArrayList<ApiSubmissionLogAnswer>(entry.answers.size).also { list -> entry.answers.forEach { list.add(share(it)) } }
        }
        return entry.copy(
            address = shared.of(entry.address) ?: entry.address,
            evaluationId = shared.of(entry.evaluationId),
            evaluation = shared.of(entry.evaluation),
            taskId = shared.of(entry.taskId),
            task = shared.of(entry.task),
            user = shared.of(entry.user),
            team = shared.of(entry.team),
            answers = answers,
            reason = shared.of(entry.reason),
            client = shared.of(entry.client)
        )
    }

    private fun share(answer: ApiSubmissionLogAnswer): ApiSubmissionLogAnswer =
        answer.copy(item = this.shared.of(answer.item), collection = this.shared.of(answer.collection))

    /** What attempts that count as the same attempt have in common. */
    private fun sameAs(attempt: Attempt, code: Int, reason: String): String =
        listOf(attempt.address, attempt.user ?: "", attempt.evaluationId ?: "", attempt.taskId ?: "", code.toString(), reason, attempt.answers.hashCode().toString(), attempt.moreAnswers.toString())
            .joinToString("\n")

    /**
     * True, if the given entry contains the given text in one of the places the filter looks at.
     *
     * @param looked What is known already about the texts that entries share (see [share]): whether they contain it.
     */
    private fun matches(entry: ApiSubmissionLogEntry, needle: String, looked: IdentityHashMap<String, Boolean>): Boolean {
        fun has(text: String?) = text != null && text.contains(needle, ignoreCase = true)
        fun shares(text: String?): Boolean {
            if (text == null) return false
            val known = looked[text]
            if (known != null) return known
            val found = text.contains(needle, ignoreCase = true)
            looked[text] = found
            return found
        }
        if (shares(entry.user) || shares(entry.team) || shares(entry.evaluation) || shares(entry.task) || shares(entry.address) || shares(entry.reason) || shares(entry.client)) return true
        if (has(entry.outcome.name) || has(entry.verdict?.name) || has(entry.verdictNow?.name) || has(entry.submissionId) || has(entry.code?.toString())) return true
        return entry.answers.any { shares(it.item) || has(it.text) || shares(it.collection) }
    }

    /** Taking note of an attempt must never get in the way of the attempt itself. */
    private inline fun safely(action: () -> Unit) {
        try {
            action()
        } catch (e: Throwable) {
            LOGGER.warn("An entry of the submission log could not be made: ${e.message}")
        }
    }

    /** Shortens a text for the log and removes what does not belong into a line of it. */
    private fun shorten(text: String, max: Int): String {
        val clean = text.trim().filter { !it.isISOControl() }
        return if (clean.length <= max) clean else clean.take(max - 1) + "\u2026"
    }

    /** Like [shorten]; null if there is no text (or nothing is left of it). */
    private fun shortenOrNull(text: String?, max: Int): String? = text?.let { shorten(it, max) }?.takeIf { it.isNotEmpty() }

    /**
     * Writes the file of the log, with a thread of its own: whoever hands it a line does not wait for the disk.
     *
     * @param folder The folder of the file.
     */
    private class Sink(private val folder: Path) {
        private val queue = LinkedBlockingQueue<Runnable>(MAX_QUEUED)
        private val executor = ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, this.queue,
            { runnable -> Thread(runnable, "SubmissionLogWriter").apply { isDaemon = true } },
            { _, _ -> if (droppedLines.incrementAndGet() == 1L) LOGGER.warn("The file of the submission log cannot keep up; entries are missing in the file (not in the log the administrators see).") }
        )

        /** The file and the number of bytes in it; only used by the thread that writes (and, once that is gone, to close the file). */
        @Volatile
        private var writer: BufferedWriter? = null
        private var bytes = 0L

        /** Hands an entry to the file. */
        fun write(entry: ApiSubmissionLogEntry) {
            this.executor.execute { this.append(entry) }
        }

        /** Waits until everything that was handed over so far is in the file. */
        fun flush() {
            try {
                this.executor.submit(Runnable { this.writer?.flush() }).get(10, TimeUnit.SECONDS)
            } catch (e: Exception) {
                /* Not written, then. */
            }
        }

        /** Writes what was handed over, closes the file and ends the thread. */
        fun close() {
            this.executor.shutdown()
            try {
                if (this.executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    /* The thread has written everything and is gone: the file is closed here. */
                    this.closeFile()
                } else {
                    LOGGER.warn("The file of the submission log could not be completed in time.")
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun append(entry: ApiSubmissionLogEntry) {
            try {
                var writer = this.writer
                if (writer == null) {
                    Files.createDirectories(this.folder)
                    val file = this.folder.resolve(FILE_NAME)
                    this.bytes = if (Files.exists(file)) Files.size(file) else 0L
                    val cutOff = LogFiles.endsWithoutLineBreak(file)
                    writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                    this.writer = writer
                    if (cutOff) {
                        /* The last line was cut off (the server was stopped while writing): the new entry gets a line of its own. */
                        writer.newLine()
                        this.bytes += 1L
                    }
                }
                val line = json.encodeToString(entry)
                writer.write(line)
                writer.newLine()
                this.bytes += line.length + 1L
                /* While more lines are waiting, they are written together. */
                if (this.queue.isEmpty()) writer.flush()
                if (this.bytes > maxFileBytes) {
                    /* The file is started anew; the one before it is kept. */
                    this.closeFile()
                    Files.move(this.folder.resolve(FILE_NAME), this.folder.resolve(PREVIOUS_FILE_NAME), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (e: Exception) {
                LOGGER.warn("An entry of the submission log could not be written: ${e.message}")
                this.closeFile()
            }
        }

        private fun closeFile() {
            try {
                this.writer?.close()
            } catch (e: Exception) {
                /* Nothing to be done about it. */
            }
            this.writer = null
        }
    }
}
