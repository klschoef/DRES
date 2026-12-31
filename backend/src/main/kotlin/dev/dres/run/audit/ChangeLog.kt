package dev.dres.run.audit

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.system.ApiChange
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.api.rest.types.system.ApiChangeDetails
import dev.dres.api.rest.types.system.ApiChangeField
import dev.dres.api.rest.types.system.ApiChangeKind
import dev.dres.api.rest.types.system.ApiChangeLog
import dev.dres.mgmt.admin.UserManager
import dev.dres.utilities.extensions.sessionToken
import io.javalin.http.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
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
 * **Details.** Along with an entry, the log keeps what was changed in detail ([ApiChangeField]s: what something was
 * before and what it is after, e.g., the duration, the target and the hints of a task). The list of the log ([log])
 * does not hand these out, only the line of each entry, in which targets and hints are merely named; the details of
 * one entry are returned by [details], for an administrator who asks for them. They are part of the file.
 *
 * Noting a change must never get in the way of the change itself: whatever goes wrong here is logged and ignored.
 *
 * @version 1.1.0
 */
object ChangeLog {

    private val LOGGER = LoggerFactory.getLogger(ChangeLog::class.java)

    /** The number of entries that are kept in memory. */
    const val MAX_KEPT = 10000

    /** The largest number of entries a request can ask for. */
    const val MAX_LIMIT = 5000

    /** The size at which the file of the log is started anew. */
    const val MAX_FILE_BYTES = 32L * 1024L * 1024L

    /** Texts are shortened to this many characters. */
    const val MAX_NAME = 120
    const val MAX_DETAILS = 600

    /** A value of the details of a change (what something was or is) is shortened to this many characters. */
    const val MAX_VALUE = 4000

    /** The details of a change have this many lines at most, and this many characters in all; what is beyond is left out, and the last line says so. */
    const val MAX_FIELDS = 250
    const val MAX_FIELD_CHARS = 60_000

    /**
     * The details of all entries together have this many characters at most in memory (some 60 MB). Beyond that, the
     * earliest entries give up their details (the entries themselves stay, and so does what is in the file). With
     * entries as they usually are, a few hundred characters each, this is never reached.
     */
    const val MAX_DETAIL_CHARS = 30_000_000L

    private const val FILE_NAME = "changes.jsonl"
    private const val PREVIOUS_FILE_NAME = "changes.1.jsonl"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** An entry with its details. */
    private class Entry(val change: ApiChange, val fields: List<ApiChangeField>) {
        /** The number of characters of the details. */
        val chars: Long = fields.sumOf { it.name.length + (it.before?.length ?: 0) + (it.after?.length ?: 0) + (it.value?.length ?: 0) }.toLong()
    }

    /** The entries, in the order of their numbers. */
    private val entries = ArrayDeque<Entry>()
    private var nextId = 1L

    /** The number of characters of the details of all [entries], and how many entries at the front have given up theirs. */
    private var detailChars = 0L
    private var withoutDetails = 0

    /** [MAX_DETAIL_CHARS], unless a test sets a smaller number. */
    @Volatile
    internal var maxDetailChars = MAX_DETAIL_CHARS

    private var folder: Path? = null
    private var writer: BufferedWriter? = null
    private var written = 0L

    /** The size at which the file is started anew: [MAX_FILE_BYTES], unless a test sets a smaller one. */
    @Volatile
    internal var maxFileBytes = MAX_FILE_BYTES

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
        this.detailChars = 0L
        this.withoutDetails = 0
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
                            /* A line is the entry, with its details under "fields" (lines from before there were details have none). */
                            val parsed = this.json.parseToJsonElement(line).jsonObject
                            val fields = parsed["fields"]?.let { this.json.decodeFromJsonElement<List<ApiChangeField>>(it) } ?: emptyList()
                            val change = this.json.decodeFromJsonElement<ApiChange>(parsed)
                            Entry(if (change.detailed == fields.isNotEmpty()) change else change.copy(detailed = fields.isNotEmpty()), fields)
                        } catch (e: Exception) {
                            continue /* A line that was cut off, e.g., when the server was stopped. */
                        }
                        /* The entries are kept in the order of their numbers (they are found by them). */
                        if (this.entries.isNotEmpty() && entry.change.id <= this.entries.last().change.id) continue
                        this.keep(entry)
                        if (entry.change.id >= this.nextId) this.nextId = entry.change.id + 1L
                    }
                }
            } catch (e: Exception) {
                LOGGER.warn("The change log $file could not be read: ${e.message}")
            }
        }
    }

    /**
     * Notes a change of an evaluation template.
     *
     * @param fields What was changed in detail (see [fields]); it is handed out only when an administrator asks for
     * the details of this entry.
     */
    fun template(user: String?, action: ApiChangeAction, templateId: String?, template: String?, what: String, details: String? = null, now: Long = System.currentTimeMillis(), fields: List<ApiChangeField> = emptyList()) =
        this.add(ApiChangeKind.TEMPLATE, user, action, templateId, template, what, details, now, fields)

    /**
     * Notes a change of an evaluation: something an administrator did with it, or (without a user) something the
     * server did by itself.
     *
     * @param fields What was changed in detail (see [fields]).
     */
    fun evaluation(user: String?, action: ApiChangeAction, evaluationId: String?, evaluation: String?, what: String, details: String? = null, now: Long = System.currentTimeMillis(), fields: List<ApiChangeField> = emptyList()) =
        this.add(ApiChangeKind.EVALUATION, user, action, evaluationId, evaluation, what, details, now, fields)

    /** Collects the details of a change. */
    class Fields {
        internal val list = ArrayList<ApiChangeField>()

        /** Something there is to know about the change (e.g., which task was started); nothing, if there is no value. */
        fun fact(name: String, value: Any?) {
            val text = value?.toString()?.takeIf { it.isNotBlank() } ?: return
            this.list.add(ApiChangeField(name, value = text))
        }

        /** Something that was changed, with what it was and what it is; null for what was or is not there. */
        fun change(name: String, before: Any?, after: Any?) {
            val was = before?.toString()?.takeIf { it.isNotBlank() }
            val now = after?.toString()?.takeIf { it.isNotBlank() }
            if (was == null && now == null) return
            this.list.add(ApiChangeField(name, was, now))
        }

        /** Lines that were put together elsewhere. */
        fun all(fields: List<ApiChangeField>) {
            this.list.addAll(fields)
        }
    }

    /**
     * Puts the details of a change together. Whatever goes wrong while doing so leaves the change without details
     * (or with those that were there by then): describing a change must never get in the way of the change.
     */
    fun fields(build: Fields.() -> Unit): List<ApiChangeField> {
        val fields = Fields()
        try {
            fields.build()
        } catch (e: Exception) {
            LOGGER.debug("The details of a change could not be put together: ${e.message}")
        }
        return fields.list
    }

    private fun add(kind: ApiChangeKind, user: String?, action: ApiChangeAction, targetId: String?, target: String?, what: String, details: String?, now: Long, fields: List<ApiChangeField>) {
        try {
            val kept = limited(fields)
            synchronized(this) {
                val change = ApiChange(
                    id = this.nextId++,
                    timestamp = now,
                    kind = kind,
                    action = action,
                    user = clean(user, MAX_NAME),
                    targetId = clean(targetId, MAX_NAME),
                    target = clean(target, MAX_NAME),
                    what = clean(what, MAX_NAME) ?: "?",
                    details = clean(details, MAX_DETAILS),
                    detailed = kept.isNotEmpty()
                )
                val entry = Entry(change, kept)
                this.keep(entry)
                this.write(entry)
            }
        } catch (e: Exception) {
            LOGGER.warn("A change could not be noted: ${e.message}")
        }
    }

    /**
     * Adds an entry to those in memory. No more than [MAX_KEPT] entries are kept, and their details together have no
     * more than [maxDetailChars] characters: beyond that, the earliest entries give up their details. The caller holds
     * the lock.
     */
    private fun keep(entry: Entry) {
        this.entries.addLast(entry)
        this.detailChars += entry.chars
        while (this.entries.size > MAX_KEPT) {
            this.detailChars -= this.entries.removeFirst().chars
            if (this.withoutDetails > 0) this.withoutDetails--
        }
        /* The latest entry keeps its details, whatever their size. */
        while (this.detailChars > this.maxDetailChars && this.withoutDetails < this.entries.size - 1) {
            val earliest = this.entries[this.withoutDetails]
            if (earliest.fields.isNotEmpty()) {
                this.entries[this.withoutDetails] = Entry(earliest.change.copy(detailed = false), emptyList())
                this.detailChars -= earliest.chars
            }
            this.withoutDetails++
        }
    }

    /** The details of a change as they are kept: cleaned, shortened, and no more of them than the limits allow. */
    private fun limited(fields: List<ApiChangeField>): List<ApiChangeField> {
        val out = ArrayList<ApiChangeField>(minOf(fields.size, MAX_FIELDS))
        var chars = 0
        for (field in fields) {
            val name = clean(field.name, MAX_NAME) ?: continue
            val kept = ApiChangeField(name, value(field.before), value(field.after), value(field.value))
            if (kept.before == null && kept.after == null && kept.value == null) continue
            val size = name.length + (kept.before?.length ?: 0) + (kept.after?.length ?: 0) + (kept.value?.length ?: 0)
            if (out.size >= MAX_FIELDS - 1 || chars + size > MAX_FIELD_CHARS) {
                out.add(ApiChangeField("…", value = "${fields.size - out.size} further line(s) are not kept."))
                break
            }
            chars += size
            out.add(kept)
        }
        return out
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
            val entry = iterator.previous().change
            if (kind != null && entry.kind != kind) continue
            if (needle != null && !matches(entry, needle)) continue
            matching++
            if (out.size < max) out.add(entry)
        }
        return ApiChangeLog(out, matching, this.entries.size, now)
    }

    /**
     * Returns an entry with its details.
     *
     * @param id The number of the entry.
     * @return The entry and what was changed, line by line; null, if the log does not have the entry (anymore).
     */
    @Synchronized
    fun details(id: Long): ApiChangeDetails? {
        var low = 0
        var high = this.entries.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val found = this.entries[middle]
            when {
                found.change.id < id -> low = middle + 1
                found.change.id > id -> high = middle - 1
                else -> return ApiChangeDetails(found.change, found.fields)
            }
        }
        return null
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
        this.detailChars = 0L
        this.withoutDetails = 0
        this.nextId = 1L
        this.maxFileBytes = MAX_FILE_BYTES
        this.maxDetailChars = MAX_DETAIL_CHARS
    }

    private fun matches(entry: ApiChange, needle: String): Boolean {
        fun has(text: String?) = text != null && text.contains(needle, ignoreCase = true)
        return has(entry.user) || has(entry.target) || has(entry.what) || has(entry.details) || has(entry.targetId) ||
            has(entry.action.name) || has(entry.kind.name)
    }

    /**
     * A value of the details of a change as it is kept: without control characters but for line breaks (a description
     * can have several lines), and shortened; null for nothing.
     */
    private fun value(text: String?): String? {
        if (text == null) return null
        val cleaned = text.replace("\r\n", "\n").map { if (it.isISOControl() && it != '\n') ' ' else it }.joinToString("").trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= MAX_VALUE) cleaned else cleaned.take(MAX_VALUE - 1) + "…"
    }

    /** Removes line breaks and other control characters and shortens the text; null for nothing. */
    private fun clean(text: String?, max: Int): String? {
        if (text == null) return null
        val cleaned = text.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= max) cleaned else cleaned.take(max - 1) + "…"
    }

    /** Appends an entry to the file of the log. The caller holds the lock. */
    private fun write(entry: Entry) {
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
            /* The entry as it is, with its details under "fields". */
            val change = this.json.encodeToJsonElement(entry.change).jsonObject
            val line = (if (entry.fields.isEmpty()) change else JsonObject(change + ("fields" to this.json.encodeToJsonElement(entry.fields)))).toString()
            writer.write(line)
            writer.newLine()
            writer.flush()
            this.written += line.toByteArray(StandardCharsets.UTF_8).size + 1L
            if (this.written > this.maxFileBytes) {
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
