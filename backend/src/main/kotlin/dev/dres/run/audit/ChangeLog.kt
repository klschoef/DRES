package dev.dres.run.audit

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.system.ApiChange
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.api.rest.types.system.ApiChangeKind
import dev.dres.api.rest.types.system.ApiChangeLog
import dev.dres.mgmt.admin.UserManager
import dev.dres.utilities.extensions.sessionToken
import io.javalin.http.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The change log for the administrators: who has changed which evaluation template (tasks, teams and so on that were
 * added, modified or deleted) and who has done what with which evaluation (created, started, stopped, tasks started
 * and stopped, settings changed), each with its time.
 *
 * The most recent [MAX_KEPT] entries are kept in memory and returned by [log]. Every entry is also appended as a line
 * of JSON to the file `changes.jsonl` in the folder of the audit log, from which the entries are read again when the
 * server starts. The file is started anew when it reaches [MAX_FILE_BYTES]; the one before it is kept.
 *
 * Noting a change must never get in the way of the change itself: whatever goes wrong here is logged and ignored.
 *
 * @version 1.0.0
 */
object ChangeLog {

    private val LOGGER = LoggerFactory.getLogger(ChangeLog::class.java)

    /** The number of entries that are kept in memory. */
    const val MAX_KEPT = 10000

    /** The largest number of entries a request can ask for. */
    const val MAX_LIMIT = 5000

    /** The size at which the file of the log is started anew. */
    const val MAX_FILE_BYTES = 5L * 1024L * 1024L

    /** Texts are shortened to this many characters. */
    const val MAX_NAME = 120
    const val MAX_DETAILS = 600

    private const val FILE_NAME = "changes.jsonl"
    private const val PREVIOUS_FILE_NAME = "changes.1.jsonl"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private val entries = ArrayDeque<ApiChange>()
    private var nextId = 1L
    private var folder: Path? = null
    private var writer: BufferedWriter? = null
    private var written = 0L

    /**
     * Sets the folder the log is written to and reads the entries that are there.
     *
     * @param folder The folder of the audit log; null for a log that is kept in memory only.
     */
    @Synchronized
    fun configure(folder: Path?) {
        this.closeFile()
        this.folder = folder
        this.entries.clear()
        this.nextId = 1L
        if (folder == null) return
        for (name in listOf(PREVIOUS_FILE_NAME, FILE_NAME)) {
            val file = folder.resolve(name)
            if (!Files.isRegularFile(file)) continue
            try {
                Files.newBufferedReader(file, StandardCharsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.isBlank()) continue
                        val entry = try {
                            this.json.decodeFromString<ApiChange>(line)
                        } catch (e: Exception) {
                            continue /* A line that was cut off, e.g., when the server was stopped. */
                        }
                        this.entries.addLast(entry)
                        if (entry.id >= this.nextId) this.nextId = entry.id + 1L
                        while (this.entries.size > MAX_KEPT) this.entries.removeFirst()
                    }
                }
            } catch (e: Exception) {
                LOGGER.warn("The change log $file could not be read: ${e.message}")
            }
        }
    }

    /** Notes a change of an evaluation template. */
    fun template(user: String?, action: ApiChangeAction, templateId: String?, template: String?, what: String, details: String? = null, now: Long = System.currentTimeMillis()) =
        this.add(ApiChangeKind.TEMPLATE, user, action, templateId, template, what, details, now)

    /** Notes a change of an evaluation: something an administrator did with it, or (without a user) something the server did by itself. */
    fun evaluation(user: String?, action: ApiChangeAction, evaluationId: String?, evaluation: String?, what: String, details: String? = null, now: Long = System.currentTimeMillis()) =
        this.add(ApiChangeKind.EVALUATION, user, action, evaluationId, evaluation, what, details, now)

    private fun add(kind: ApiChangeKind, user: String?, action: ApiChangeAction, targetId: String?, target: String?, what: String, details: String?, now: Long) {
        try {
            synchronized(this) {
                val entry = ApiChange(
                    id = this.nextId++,
                    timestamp = now,
                    kind = kind,
                    action = action,
                    user = clean(user, MAX_NAME),
                    targetId = clean(targetId, MAX_NAME),
                    target = clean(target, MAX_NAME),
                    what = clean(what, MAX_NAME) ?: "?",
                    details = clean(details, MAX_DETAILS)
                )
                this.entries.addLast(entry)
                while (this.entries.size > MAX_KEPT) this.entries.removeFirst()
                this.write(entry)
            }
        } catch (e: Exception) {
            LOGGER.warn("A change could not be noted: ${e.message}")
        }
    }

    /**
     * Returns the change log.
     *
     * @param limit The number of entries to return at most (the most recent ones that match).
     * @param filter Only entries that contain this text (in the user, the name of the template or evaluation, what was
     * changed or the details; upper and lower case do not matter); null or blank for all.
     * @param kind Only changes of templates, or only changes of evaluations; null for both.
     */
    @Synchronized
    fun log(limit: Int = MAX_LIMIT, filter: String? = null, kind: ApiChangeKind? = null, now: Long = System.currentTimeMillis()): ApiChangeLog {
        val needle = filter?.trim()?.takeIf { it.isNotEmpty() }
        val max = limit.coerceIn(0, MAX_LIMIT)
        val out = ArrayList<ApiChange>(minOf(max, this.entries.size))
        var matching = 0
        val iterator = this.entries.listIterator(this.entries.size)
        while (iterator.hasPrevious()) {
            val entry = iterator.previous()
            if (kind != null && entry.kind != kind) continue
            if (needle != null && !matches(entry, needle)) continue
            matching++
            if (out.size < max) out.add(entry)
        }
        return ApiChangeLog(out, matching, this.entries.size, now)
    }

    /**
     * The name of the user who has sent the given request, for the log.
     *
     * @return The name; null, if it cannot be found out.
     */
    fun userOf(ctx: Context): String? = try {
        val session = ctx.sessionToken()
        AccessManager.sessionOf(session)?.username?.takeIf { it.isNotBlank() }
            ?: AccessManager.userIdForSession(session)?.let { UserManager.get(id = it)?.username }
    } catch (e: Exception) {
        null
    }

    /** Closes the file of the log; to be called when the server stops. */
    @Synchronized
    fun close() = this.closeFile()

    /** Forgets everything; for tests. */
    @Synchronized
    internal fun reset() {
        this.closeFile()
        this.folder = null
        this.entries.clear()
        this.nextId = 1L
    }

    private fun matches(entry: ApiChange, needle: String): Boolean {
        fun has(text: String?) = text != null && text.contains(needle, ignoreCase = true)
        return has(entry.user) || has(entry.target) || has(entry.what) || has(entry.details) || has(entry.targetId) ||
            has(entry.action.name) || has(entry.kind.name)
    }

    /** Removes line breaks and other control characters and shortens the text; null for nothing. */
    private fun clean(text: String?, max: Int): String? {
        if (text == null) return null
        val cleaned = text.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= max) cleaned else cleaned.take(max - 1) + "…"
    }

    /** Appends an entry to the file of the log. The caller holds the lock. */
    private fun write(entry: ApiChange) {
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
            val line = this.json.encodeToString(entry)
            writer.write(line)
            writer.newLine()
            writer.flush()
            this.written += line.toByteArray(StandardCharsets.UTF_8).size + 1L
            if (this.written > MAX_FILE_BYTES) {
                /* The file is started anew; the one before it is kept. */
                this.closeFile()
                Files.move(folder.resolve(FILE_NAME), folder.resolve(PREVIOUS_FILE_NAME), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            LOGGER.warn("An entry of the change log could not be written: ${e.message}")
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
