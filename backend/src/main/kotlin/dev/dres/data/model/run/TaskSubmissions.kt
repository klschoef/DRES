package dev.dres.data.model.run

import dev.dres.api.rest.KotlinxJsonMapper
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.data.model.admin.UserId
import dev.dres.data.model.run.interfaces.TaskId
import dev.dres.data.model.submissions.AnswerSetId
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.SubmissionId
import dev.dres.data.model.template.team.TeamId
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.mapDistinct
import kotlinx.dnq.query.query
import kotlinx.dnq.util.findById
import org.slf4j.LoggerFactory
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * The submissions of a task as the database holds them, kept in memory and brought up to date with what changes.
 *
 * Every viewer asks for the submissions of the current task every other second, the scores of a task are calculated
 * from its submissions whenever one of them changes, and every new submission is checked against the earlier ones
 * of its team. Asking the database for the submissions of a task each time means going through the submissions of
 * all tasks of all evaluations (it has no index for this), and reading thousands of submissions with their answers
 * takes a tenth of a second and more. With a hundred participants, the server did little else.
 *
 * So the submissions of a task are read once. After that, only those are read again that have changed: the
 * evaluation tells which answer sets a committed transaction has added or changed ([changed]). What is kept here is
 * therefore always what has been committed; a transaction that is still open does not show.
 *
 * As a safeguard against a change that nobody told about, everything is read again from time to time while the
 * submissions are asked for ([FULL_RELOAD_MS]).
 *
 * @param store The [TransientEntityStore] to read from.
 * @param taskId The [TaskId] of the task.
 * @param fullReloadMs How often everything is read again (in milliseconds).
 *
 * @version 1.0.0
 */
class TaskSubmissions(
    val taskId: TaskId,
    private val fullReloadMs: Long,
    /** Reads all submissions of the task (what has been committed), each with the references to its answer sets. */
    private val readAll: () -> List<Pair<ApiSubmission, List<Reference>>>,
    /** Reads the submissions of the given answer sets (IDs in the database); null, if they cannot be read one by one. */
    private val readChanged: (List<String>) -> List<Pair<ApiSubmission, List<Reference>>>?,
    /**
     * Reads the status of every answer set of the task that is stored, by the ID of the answer set in the database.
     * With it, the regular look at everything (see [fullReloadMs]) only has to read the submissions that are not
     * kept as they are stored. Null (or a result of null), if that is not available: then everything is read.
     */
    private val readStates: (() -> Map<String, String>?)? = null
) {

    /** The [TaskSubmissions] of the task with the given [TaskId] as the given [TransientEntityStore] holds them. */
    constructor(store: TransientEntityStore, taskId: TaskId, fullReloadMs: Long = FULL_RELOAD_MS) : this(
        taskId, fullReloadMs, { readAll(store, taskId) }, { xdIds -> read(store, taskId, xdIds) }, { states(store, taskId) }
    )

    companion object {
        /** How often all submissions of a task are read again while they are asked for (in milliseconds). */
        val FULL_RELOAD_MS: Long = System.getProperty("dres.submissions.reloadMs")?.toLongOrNull()?.takeIf { it > 0L } ?: 30_000L

        private val LOGGER = LoggerFactory.getLogger(TaskSubmissions::class.java)

        /**
         * Reads all submissions of the task, in a transaction of its own: what the thread that asks has changed in a
         * transaction that is still open must not get in here.
         */
        private fun readAll(store: TransientEntityStore, taskId: TaskId): List<Pair<ApiSubmission, List<Reference>>> = store.transactional(readonly = true, isNew = true) {
            DbAnswerSet.filter { it.task.id eq taskId }.mapDistinct { it.submission }.asSequence().map { entry(it, taskId) }.toList()
        }

        /**
         * Reads the submissions of the given answer sets, in a transaction of its own (see [readAll]).
         *
         * @param xdIds The IDs of the answer sets in the database.
         * @return The submissions, or null if they could not be read one by one (then everything is read).
         */
        private fun read(store: TransientEntityStore, taskId: TaskId, xdIds: List<String>): List<Pair<ApiSubmission, List<Reference>>>? {
            if (xdIds.isEmpty()) return emptyList()
            return try {
                store.transactional(readonly = true, isNew = true) {
                    val submissions = LinkedHashMap<String, DbSubmission>()
                    for (xdId in xdIds) {
                        val submission = DbAnswerSet.findById(xdId).submission
                        submissions.putIfAbsent(submission.xdId, submission)
                    }
                    submissions.values.map { entry(it, taskId) }
                }
            } catch (e: Throwable) {
                /* E.g., an answer set that has been removed in the meantime. */
                LOGGER.info("The submissions of task $taskId are read again as a whole: ${e.message}")
                null
            }
        }

        /**
         * Reads the status of every answer set of the task, in a transaction of its own (see [readAll]). This takes
         * a fraction of the time it takes to read the submissions themselves.
         *
         * @return The status of every answer set by the ID of the answer set in the database.
         */
        private fun states(store: TransientEntityStore, taskId: TaskId): Map<String, String> = store.transactional(readonly = true, isNew = true) {
            val states = HashMap<String, String>()
            /* From the task to its answer sets: much quicker than searching all answer sets for those of the task. */
            DbTask.query(DbTask::id eq taskId).firstOrNull()?.answerSets?.asSequence()?.forEach { states[it.xdId] = it.status.description }
            states
        }

        /** Describes a [DbSubmission]. Requires a transaction. */
        private fun entry(submission: DbSubmission, taskId: TaskId): Pair<ApiSubmission, List<Reference>> {
            val api = submission.toApi()
            val teamId = api.teamId
            val userId = api.memberId
            /* A submission can hold answer sets for several tasks (not in an interactive evaluation, though). */
            val references = submission.answerSets.asSequence().filter { it.task.id == taskId }.map { Reference(it.id, it.xdId, teamId, userId) }.toList()
            return api to references
        }

        /** A new value for [Snapshot.epoch]. */
        private fun newEpoch(): String = java.lang.Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong())

        /** Joins the JSON of the elements of a list to the JSON of the list. */
        private fun join(elements: List<ByteArray>): ByteArray {
            val out = ByteArray(elements.sumOf { it.size } + maxOf(elements.size - 1, 0) + 2)
            var position = 0
            out[position++] = '['.code.toByte()
            for ((index, element) in elements.withIndex()) {
                if (index > 0) out[position++] = ','.code.toByte()
                System.arraycopy(element, 0, out, position, element.size)
                position += element.size
            }
            out[position] = ']'.code.toByte()
            return out
        }

        /** The order in which submissions are handed out: by the time of submission. */
        private val ORDER = compareBy<Entry>({ it.submission.timestamp }, { it.submission.submissionId })

        /** The [TaskSubmissions] of the tasks that are held by a running evaluation; they are let go with their tasks. */
        private val registry = ConcurrentHashMap<TaskId, WeakReference<TaskSubmissions>>()

        /**
         * Returns the [TaskSubmissions] of the task with the given [TaskId], if a running evaluation holds that task.
         *
         * @param taskId The [TaskId] of the task.
         * @return [TaskSubmissions] or null.
         */
        fun of(taskId: TaskId): TaskSubmissions? {
            val reference = this.registry[taskId] ?: return null
            val submissions = reference.get()
            if (submissions == null) {
                this.registry.remove(taskId, reference)
            }
            return submissions
        }

        /** Makes the given [TaskSubmissions] the ones [of] returns for their task. */
        fun register(submissions: TaskSubmissions) {
            this.registry[submissions.taskId] = WeakReference(submissions)
            /* Tasks of evaluations that are gone leave an empty entry behind; they are few, but need not stay. */
            if (this.registry.size > 256) {
                this.registry.entries.removeIf { it.value.get() == null }
            }
        }

        /** Removes the [TaskSubmissions] of the task with the given [TaskId] from what [of] returns. */
        fun unregister(taskId: TaskId) {
            this.registry.remove(taskId)
        }
    }

    /**
     * An answer set of the task: what never changes about it.
     *
     * @param id The [AnswerSetId].
     * @param xdId The ID of the entity in the database, by which it is found without a search.
     * @param teamId The [TeamId] of the team that has submitted it.
     * @param userId The [UserId] of the member who has submitted it.
     */
    class Reference(val id: AnswerSetId, val xdId: String, val teamId: TeamId, val userId: UserId)

    /**
     * A submission with the references to its answer sets. What is derived from it (the submission without what was
     * submitted, see [ApiSubmission.blinded], and the JSON of both) is made when somebody asks for it and kept for
     * as long as the submission does not change.
     */
    private class Entry(val submission: ApiSubmission, val references: List<Reference>, val version: Long) {
        val blinded: ApiSubmission by lazy { this.submission.blinded() }
        val json: ByteArray by lazy { KotlinxJsonMapper.elementToJson(this.submission) }
        val blindedJson: ByteArray by lazy { KotlinxJsonMapper.elementToJson(this.blinded) }
    }

    /** What is handed out: all submissions in the order of submission, and the answer sets of every team. */
    private class Snapshot(
        val entries: List<Entry>,
        val list: List<ApiSubmission>,
        val byTeam: Map<TeamId, List<Reference>>,
        val loaded: Long,
        /** Changes whenever what a viewer has received before cannot be brought up to date by adding to it (see [changes]). */
        val epoch: String,
        /** The number of the latest change that is part of this snapshot. */
        val version: Long,
        /** The number of notifications (see [changed], [invalidate]) that had arrived when this snapshot was started; it includes all of them. */
        val applied: Long
    ) {
        /** The JSON of the list of all submissions as they are; all viewers that may see everything get the same. */
        val json: ByteArray by lazy { join(this.entries.map { it.json }) }
    }

    /** The submissions by ID. Guarded by [lock]. */
    private val entries = LinkedHashMap<SubmissionId, Entry>()

    /** The number of changes so far: every submission that is added or changed gets the next number. Guarded by [lock]. */
    private var counter = 0L

    /** See [Snapshot.epoch]. Guarded by [lock]. */
    private var epoch = newEpoch()

    /** The IDs (in the database) of the answer sets that have been added or changed since they were read. Guarded by itself. */
    private val pending = HashSet<String>()

    /** True, if everything has to be read (again). Guarded by [pending]. */
    private var stale = true

    /**
     * The number of notifications about changes so far ([changed], [invalidate]). Guarded by [pending].
     *
     * A snapshot is only up to date if it includes all of them. That nothing is [pending] does not say so: while
     * somebody is reading what has changed, nothing is pending, but the snapshot that is still in place does not
     * have it yet. Whoever asks at that moment has to wait for the new snapshot, otherwise a submission that has
     * just been stored is not there for the checks of the next one.
     */
    private var notifications = 0L

    @Volatile
    private var snapshot: Snapshot? = null

    private val lock = Any()

    /** True while somebody reads all submissions again only because of the age of what is kept (see [fullReloadMs]). */
    @Volatile
    private var rereading = false

    /** The number of times all submissions have been read, and the number of submissions that were read one by one (for tests and diagnosis). */
    @Volatile
    var fullLoads = 0L
        private set

    @Volatile
    var partialLoads = 0L
        private set

    /** The number of times what is kept has been compared with what is stored, instead of reading everything again. */
    @Volatile
    var comparisons = 0L
        private set

    /**
     * Tells that answer sets of the task have been added or changed by a transaction that has been committed.
     *
     * @param xdIds The IDs of the entities in the database.
     */
    fun changed(xdIds: Collection<String>) {
        if (xdIds.isEmpty()) return
        synchronized(this.pending) {
            this.pending.addAll(xdIds)
            this.notifications++
        }
    }

    /** Tells that the submissions of the task have changed in a way that is not known: all of them are read again. */
    fun invalidate() {
        synchronized(this.pending) {
            this.stale = true
            this.notifications++
        }
    }

    /**
     * Lets go of what is kept in memory. The submissions are read again when they are asked for the next time; used
     * for the tasks of an evaluation that are over, which are hardly ever asked for.
     */
    fun release() {
        synchronized(this.lock) {
            synchronized(this.pending) {
                this.stale = true
                this.pending.clear()
                this.notifications++
            }
            this.entries.clear()
            this.epoch = newEpoch()
            this.snapshot = null
        }
    }

    /**
     * Returns the submissions of the task, in the order of submission.
     *
     * @return [List] of [ApiSubmission]s; the list does not change.
     */
    fun list(): List<ApiSubmission> = this.current().list

    /**
     * Returns the submissions of the task as somebody may see them who must not know what other teams have submitted:
     * the submissions of the given teams as they are, all others without what was submitted (by whom, when and the
     * verdict remain; see [ApiSubmission.blinded]).
     *
     * @param ownTeams The [TeamId]s of the teams whose submissions are returned as they are.
     * @return [List] of [ApiSubmission]s in the order of submission.
     */
    fun listFor(ownTeams: Set<TeamId>): List<ApiSubmission> = this.current().entries.map {
        if (it.submission.teamId in ownTeams) it.submission else it.blinded
    }

    /**
     * Returns the JSON of [list], as a response with that list has it. Every viewer asks for the submissions of the
     * current task every other second; writing thousands of submissions as JSON for each of these requests took
     * more of the server's time than anything else.
     */
    fun json(): ByteArray = this.current().json

    /** Returns the JSON of [listFor], as a response with that list has it (see [json]). */
    fun jsonFor(ownTeams: Set<TeamId>): ByteArray = join(this.current().entries.map {
        if (it.submission.teamId in ownTeams) it.json else it.blindedJson
    })

    /**
     * What a viewer needs to bring the submissions it has received before up to date.
     *
     * @param token Stands for the state the viewer has with this answer; the viewer states it with its next request.
     * @param complete True, if [json] holds all submissions and replaces what the viewer has. False, if it only holds
     * the submissions that have been added or changed since the state the viewer has stated.
     * @param json The JSON of the list of submissions.
     */
    class Changes(val token: String, val complete: Boolean, val json: ByteArray)

    /**
     * Returns the submissions of the task for a viewer that asks for them again and again: only those that have been
     * added or changed since the state the viewer has, if it states one that this can build on. A task with thousands
     * of submissions otherwise means megabytes for every viewer every other second, although only a few submissions
     * have changed.
     *
     * @param since The [Changes.token] of the answer the viewer has received last; null if it has none.
     * @param ownTeams Null, if the viewer may see everything. Otherwise the [TeamId]s of the teams whose submissions
     * the viewer gets as they are; all others come without what was submitted (see [listFor]).
     * @return [Changes]
     */
    fun changes(since: String?, ownTeams: Set<TeamId>?): Changes {
        val snapshot = this.current()
        /* What a viewer has received depends on who it was for: a state that was handed out for somebody else is nothing to build on. */
        val variant = if (ownTeams == null) "a" else "b" + Integer.toHexString(ownTeams.sorted().hashCode())
        val prefix = "${snapshot.epoch}-$variant-"
        val known = since?.takeIf { it.startsWith(prefix) }?.substring(prefix.length)?.toLongOrNull()?.takeIf { it in 0L..snapshot.version }
        val json = when {
            known == null && ownTeams == null -> snapshot.json
            else -> join(snapshot.entries.filter { known == null || it.version > known }.map {
                if (ownTeams == null || it.submission.teamId in ownTeams) it.json else it.blindedJson
            })
        }
        return Changes(prefix + snapshot.version, known == null, json)
    }

    /**
     * Returns the answer sets a team has submitted for the task, in the order of submission.
     *
     * @param teamId The [TeamId] of the team.
     * @return The [Reference]s to the answer sets.
     */
    fun ofTeam(teamId: TeamId): List<Reference> = this.current().byTeam[teamId] ?: emptyList()

    /**
     * Returns the answer sets a member of a team has submitted for the task, in the order of submission.
     *
     * @param teamId The [TeamId] of the team.
     * @param userId The [UserId] of the member.
     * @return The [Reference]s to the answer sets.
     */
    fun ofMember(teamId: TeamId, userId: UserId): List<Reference> = this.ofTeam(teamId).filter { it.userId == userId }

    /** Returns what is kept, after bringing it up to date if necessary. */
    private fun current(): Snapshot {
        this.snapshot?.let {
            if (this.upToDate(it)) return it
            /*
             * Only its age speaks against what is kept, and somebody is reading everything again already. Reading
             * thousands of submissions takes a moment; nobody has to wait for it, since what is kept includes
             * everything that has been reported.
             */
            if (this.rereading && this.includesAllReported(it)) return it
        }
        synchronized(this.lock) {
            this.snapshot?.let { if (this.upToDate(it)) return it }

            /* What has changed is taken note of before the database is read: a change in the meantime is read the next time. */
            val now = System.currentTimeMillis()
            val all: Boolean
            val changed: List<String>
            val applied: Long
            val aged: Boolean
            val routine: Boolean
            synchronized(this.pending) {
                val present = this.snapshot
                all = this.stale || present == null || now - present.loaded >= this.fullReloadMs
                /* Nothing but the age of what is kept is the reason to look at everything. */
                aged = all && !this.stale && present != null
                /* ... and nothing has been reported that is not part of it. */
                routine = aged && this.pending.isEmpty() && present?.applied == this.notifications
                changed = this.pending.toList()
                this.pending.clear()
                this.stale = false
                applied = this.notifications
            }
            if (routine) {
                this.rereading = true
            }
            try {
                return this.read(now, all, aged, changed, applied)
            } finally {
                this.rereading = false
            }
        }
    }

    /**
     * Reads what has changed (or everything) and replaces what is kept. The caller holds [lock].
     *
     * @param now The current time.
     * @param all True, if everything is to be looked at.
     * @param aged True, if nothing but the age of what is kept is the reason for that.
     * @param changed The IDs (in the database) of the answer sets that have been added or changed.
     * @param applied The number of notifications that had arrived when [changed] was taken.
     */
    private fun read(now: Long, all: Boolean, aged: Boolean, changed: List<String>, applied: Long): Snapshot {
        var loaded = this.snapshot?.loaded ?: now
        var wanted: List<String>? = if (all) null else changed
        if (all && aged) {
            /*
             * The regular look at everything. Whatever was stored without being reported shows as a difference
             * between the status of the answer sets as they are stored and as they are kept; only those are read.
             */
            val differing = this.differing()
            if (differing != null) {
                /* Worth a line: every change should have been reported (unless it was stored at this very moment). */
                val unreported = differing.size - differing.count { it in changed }
                if (unreported > 0) {
                    LOGGER.info("$unreported answer set(s) of task ${this.taskId} were not kept as they are stored, without having been reported as changed; they are read again.")
                }
                wanted = (differing + changed).distinct()
                loaded = now
                this.comparisons++
            }
        }
        val partial = if (wanted == null) null else if (wanted.isEmpty()) emptyList() else try {
            this.readChanged(wanted)
        } catch (e: Throwable) {
            LOGGER.info("The submissions of task ${this.taskId} are read again as a whole: ${e.message}")
            null
        }
        if (partial != null) {
            for (read in partial) {
                this.put(read)
            }
            this.partialLoads += partial.size
        } else {
            val everything = try {
                this.readAll()
            } catch (e: Throwable) {
                /* Nothing is lost: what could not be read is read with the next request. */
                synchronized(this.pending) { this.stale = true }
                throw e
            }
            /* A submission that is not there anymore cannot be taken back from a viewer by sending more submissions. */
            val ids = everything.mapTo(HashSet()) { it.first.submissionId }
            if (this.entries.keys.retainAll(ids)) {
                this.epoch = newEpoch()
            }
            for (read in everything) {
                this.put(read)
            }
            this.fullLoads++
            loaded = now
        }
        /*
         * In the order of submission, whichever way the submissions were read. (They are nearly in that order
         * already, so sorting costs next to nothing.)
         */
        val ordered = this.entries.values.sortedWith(ORDER)
        val byTeam = HashMap<TeamId, MutableList<Reference>>()
        val list = ArrayList<ApiSubmission>(ordered.size)
        for (entry in ordered) {
            list.add(entry.submission)
            for (reference in entry.references) {
                byTeam.getOrPut(reference.teamId) { ArrayList() }.add(reference)
            }
        }
        return Snapshot(ordered, list, byTeam, loaded, this.epoch, this.counter, applied).also { this.snapshot = it }
    }

    /**
     * Compares what is kept with what is stored. The caller holds [lock].
     *
     * @return The IDs (in the database) of the answer sets that are stored, but not kept with the status they have.
     * Null, if that cannot be told (see [readStates]) or if an answer set that is kept is not stored anymore: then
     * everything has to be read.
     */
    private fun differing(): List<String>? {
        val states = try {
            this.readStates?.invoke()
        } catch (e: Throwable) {
            LOGGER.info("The submissions of task ${this.taskId} are read again as a whole: ${e.message}")
            null
        } ?: return null
        val kept = HashMap<String, String?>()
        for (entry in this.entries.values) {
            for (reference in entry.references) {
                kept[reference.xdId] = entry.submission.answers.firstOrNull { it.id == reference.id }?.status?.name
            }
        }
        if (kept.keys.any { it !in states }) return null
        return states.filter { (xdId, status) -> kept[xdId] != status }.keys.toList()
    }

    /**
     * Takes in a submission as it has been read from the database. If it is the same as before, nothing changes
     * (and what has been derived from it is kept); otherwise it counts as a change. The caller must hold [lock].
     */
    private fun put(read: Pair<ApiSubmission, List<Reference>>) {
        val known = this.entries[read.first.submissionId]
        if (known == null || known.submission != read.first || known.references.size != read.second.size) {
            this.entries[read.first.submissionId] = Entry(read.first, read.second, ++this.counter)
        }
    }

    /** True, if the given [Snapshot] includes everything that has been reported as changed and is not due to be read again. */
    private fun upToDate(snapshot: Snapshot): Boolean {
        if (System.currentTimeMillis() - snapshot.loaded >= this.fullReloadMs) return false
        return this.includesAllReported(snapshot)
    }

    /** True, if the given [Snapshot] includes everything that has been reported as changed. */
    private fun includesAllReported(snapshot: Snapshot): Boolean
        = synchronized(this.pending) { !this.stale && snapshot.applied == this.notifications }
}
