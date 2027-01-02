package dev.dres.run.audit

import dev.dres.DRES
import dev.dres.api.rest.types.judgement.ApiJudgementHistoryEvent
import dev.dres.api.rest.types.judgement.ApiJudgementHistoryTask
import dev.dres.api.rest.types.judgement.ApiJudgementHistoryType
import dev.dres.run.validation.interfaces.JudgementRecord
import dev.dres.run.validation.interfaces.JudgementRecordType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.stream.Collectors
import kotlin.concurrent.thread

/**
 * Keeps the history of the judgement of tasks: what has happened to which submission, when, and which judge was
 * involved (see [ApiJudgementHistoryEvent]). The history is what the replay of the judgement overview shows; it is
 * kept beyond the end of an evaluation and across restarts of the server.
 *
 * The events of a task are appended to a file of its own, one event per line:
 * `<audit folder>/judgement/<evaluation ID>/<task ID>.jsonl`. Writing happens in a thread of its own, so that keeping
 * the history never gets in the way of judging.
 *
 * @version 1.0.0
 */
object JudgementHistory {

    private val LOGGER = LoggerFactory.getLogger(JudgementHistory::class.java)

    /** IDs become names of files and folders; nothing else than this is accepted as an ID. */
    private val ID = Regex("[A-Za-z0-9_-]{1,80}")

    /** How long (in milliseconds) a file stays open after the last event has been written to it. */
    private const val IDLE_TIMEOUT = 60_000L

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** Numbers the events. Starting from the current time keeps the numbers increasing across restarts of the server. */
    private val sequence = AtomicLong(System.currentTimeMillis())

    /** What the writer thread has to do. */
    private sealed class Job {
        class Append(val evaluationId: String, val taskId: String, val line: String) : Job()
        class Flush(val done: CountDownLatch) : Job()
        class Delete(val evaluationId: String, val done: CountDownLatch) : Job()
    }

    private val queue = LinkedBlockingQueue<Job>()

    @Volatile
    private var active = true

    /** The writer thread; started with the first event. */
    private val writer: Thread by lazy {
        thread(name = "JudgementHistoryThread", isDaemon = true, start = true) { this.write() }
    }

    /** The folder the history is kept in; null if there is none (the audit folder is not set up). */
    private fun root(): Path? = try {
        DRES.AUDIT_LOG_ROOT.resolve("judgement")
    } catch (e: UninitializedPropertyAccessException) {
        null
    }

    /** The file with the history of a task; null if there is none. */
    private fun file(evaluationId: String, taskId: String): Path? {
        if (!ID.matches(evaluationId) || !ID.matches(taskId)) return null
        return this.root()?.resolve(evaluationId)?.resolve("$taskId.jsonl")
    }

    /**
     * Adds a [JudgementRecord] to the history of a task.
     *
     * @param evaluationId The ID of the evaluation.
     * @param taskId The ID of the task.
     * @param task The name of the task.
     * @param record The [JudgementRecord].
     */
    fun record(evaluationId: String, taskId: String, task: String, record: JudgementRecord) {
        if (!this.active || !ID.matches(evaluationId) || !ID.matches(taskId)) return
        val submission = record.submission
        val event = ApiJudgementHistoryEvent(
            sequence = this.sequence.incrementAndGet(),
            timestamp = record.timestamp,
            type = ApiJudgementHistoryType.valueOf(record.type.name),
            answerSets = record.answerSets,
            task = if (submission != null) task else null,
            user = submission?.user,
            team = submission?.team,
            item = submission?.item,
            start = submission?.start,
            end = submission?.end,
            text = submission?.text?.take(200),
            submitted = submission?.submitted,
            judge = record.judge,
            verdict = record.verdict
        )
        this.queue.offer(Job.Append(evaluationId, taskId, this.json.encodeToString(event)))
        this.writer /* Makes sure that the writer thread is running. */
    }

    /**
     * Returns the history of the judgement of a task.
     *
     * @param evaluationId The ID of the evaluation.
     * @param taskId The ID of the task.
     * @return The events in their order; empty if there is no history.
     */
    fun events(evaluationId: String, taskId: String): List<ApiJudgementHistoryEvent> {
        val file = this.file(evaluationId, taskId) ?: return emptyList()
        this.flush()
        return this.read(file)
    }

    /**
     * Returns the history of the judgement of a task as the [JudgementRecord]s it was recorded from (without the
     * descriptions of the submissions): what a validator needs in order to know again what has been decided for its
     * task, after a restart of the server.
     *
     * @param evaluationId The ID of the evaluation.
     * @param taskId The ID of the task.
     * @return The records in their order; empty if there is no history.
     */
    fun records(evaluationId: String, taskId: String): List<JudgementRecord> = this.events(evaluationId, taskId).mapNotNull { event ->
        val type = try {
            JudgementRecordType.valueOf(event.type.name)
        } catch (e: IllegalArgumentException) {
            return@mapNotNull null
        }
        JudgementRecord(type, event.timestamp, event.answerSets, null, event.judge, event.verdict)
    }

    /**
     * Lists the tasks of an evaluation for which there is a history of their judgement.
     *
     * @param evaluationId The ID of the evaluation.
     * @return The tasks in the order in which their judgement has begun.
     */
    fun tasks(evaluationId: String): List<ApiJudgementHistoryTask> {
        if (!ID.matches(evaluationId)) return emptyList()
        val folder = this.root()?.resolve(evaluationId) ?: return emptyList()
        if (!Files.isDirectory(folder)) return emptyList()
        this.flush()
        val files = Files.list(folder).use { stream -> stream.filter { it.fileName.toString().endsWith(".jsonl") }.collect(Collectors.toList()) }
        return files.mapNotNull { file ->
            val events = this.read(file)
            if (events.isEmpty()) return@mapNotNull null
            ApiJudgementHistoryTask(
                taskId = file.fileName.toString().removeSuffix(".jsonl"),
                task = events.firstNotNullOfOrNull { it.task } ?: "",
                first = events.first().timestamp,
                last = events.last().timestamp,
                events = events.size,
                submissions = events.filter { it.type == ApiJudgementHistoryType.QUEUED }.flatMap { it.answerSets }.toSet().size
            )
        }.sortedBy { it.first }
    }

    /**
     * Deletes the history of the judgement of an evaluation.
     *
     * @param evaluationId The ID of the evaluation.
     */
    fun delete(evaluationId: String) {
        if (!ID.matches(evaluationId) || this.root() == null) return
        val done = CountDownLatch(1)
        this.queue.offer(Job.Delete(evaluationId, done))
        this.writer
        done.await(5, TimeUnit.SECONDS)
    }

    /** Waits until the events that have been recorded so far are written. */
    fun flush() {
        if (this.queue.isEmpty() && !this.started) return
        val done = CountDownLatch(1)
        this.queue.offer(Job.Flush(done))
        this.writer
        done.await(2, TimeUnit.SECONDS)
    }

    /** Stops keeping the history; what has been recorded so far is written. */
    fun stop() {
        if (!this.active) return
        this.active = false
        if (this.started) {
            this.writer.join(5_000)
        }
    }

    /** True, once the writer thread has had something to do. */
    @Volatile
    private var started = false

    /** Reads the events from a file. A line that cannot be read (e.g., one that is being written) is left out. */
    private fun read(file: Path): List<ApiJudgementHistoryEvent> {
        if (!Files.isRegularFile(file)) return emptyList()
        return try {
            Files.newBufferedReader(file, StandardCharsets.UTF_8).useLines { lines ->
                lines.mapNotNull { line ->
                    try {
                        if (line.isBlank()) null else this.json.decodeFromString<ApiJudgementHistoryEvent>(line)
                    } catch (e: Exception) {
                        null
                    }
                }.toList()
            }.sortedBy { it.sequence }
        } catch (e: Exception) {
            LOGGER.warn("The judgement history $file could not be read: ${e.message}")
            emptyList()
        }
    }

    /** The loop of the writer thread. */
    private fun write() {
        this.started = true
        /* The open files with the time of their last use. */
        val open = HashMap<Path, Pair<BufferedWriter, Long>>()
        fun flushAll() = open.values.forEach { try { it.first.flush() } catch (e: Exception) { /* Tried again with the next event. */ } }
        fun close(filter: (Path) -> Boolean) {
            val iterator = open.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (filter(entry.key)) {
                    try { entry.value.first.close() } catch (e: Exception) { /* Nothing to be done about it. */ }
                    iterator.remove()
                }
            }
        }
        while (this.active || this.queue.isNotEmpty()) {
            try {
                val job = this.queue.poll(1, TimeUnit.SECONDS)
                val now = System.currentTimeMillis()
                when (job) {
                    null -> {
                        flushAll()
                        close { open[it]!!.second < now - IDLE_TIMEOUT }
                    }
                    is Job.Append -> {
                        val file = this.file(job.evaluationId, job.taskId) ?: continue
                        val writer = open[file]?.first ?: run {
                            Files.createDirectories(file.parent)
                            Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                        }
                        writer.write(job.line)
                        writer.newLine()
                        open[file] = writer to now
                        if (this.queue.isEmpty()) {
                            flushAll() /* What is recorded can be read right away. */
                        }
                    }
                    is Job.Flush -> {
                        flushAll()
                        job.done.countDown()
                    }
                    is Job.Delete -> {
                        val folder = this.root()?.resolve(job.evaluationId)
                        if (folder != null) {
                            close { it.startsWith(folder) }
                            if (Files.isDirectory(folder)) {
                                Files.list(folder).use { stream -> stream.forEach { Files.deleteIfExists(it) } }
                                Files.deleteIfExists(folder)
                            }
                        }
                        job.done.countDown()
                    }
                }
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                LOGGER.warn("The judgement history could not be written: ${e.message}")
            }
        }
        close { true }
    }
}
