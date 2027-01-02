package dev.dres.run.validation.judged

import com.fasterxml.jackson.annotation.JsonIgnore
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.submissions.*
import dev.dres.run.audit.AuditLogger
import dev.dres.run.exceptions.JudgementSupersededException
import dev.dres.run.exceptions.JudgementTimeoutException
import dev.dres.run.validation.MemberLimitRule
import dev.dres.run.validation.RepeatedItemRule
import dev.dres.run.validation.interfaces.DirectJudgement
import dev.dres.run.validation.interfaces.JudgedSubmission
import dev.dres.run.validation.interfaces.JudgementEvent
import dev.dres.run.validation.interfaces.JudgementOutcome
import dev.dres.run.validation.interfaces.JudgementOverviewItem
import dev.dres.run.validation.interfaces.JudgementRecord
import dev.dres.run.validation.interfaces.JudgementRecordType
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.run.validation.interfaces.OwnJudgement
import dev.dres.run.validation.interfaces.AnswerSetValidator
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.*
import org.slf4j.LoggerFactory
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * An implementation of the [JudgementValidator] that checks, if a submission is correct based on a manual judgement by a user.
 *
 * @author Luca Rossetto
 * @author Ralph Gasser
 * @author Loris Sauter
 *
 * @version 2.1.0
 */
open class BasicJudgementValidator(
    override val taskTemplate: ApiTaskTemplate,
    protected val store: TransientEntityStore,
    private val taskType: ApiTaskType,
    knownCorrectRanges: Collection<ItemRange> = emptyList(),
    knownWrongRanges: Collection<ItemRange> = emptyList(),
    /**
     * Provides the overlap (in percent) from which a waiting submission receives the verdict of a judged one
     * automatically; 100 means that only equal segments do. Read whenever it is needed, so that the setting of the
     * evaluation can be changed at any time.
     */
    private val overlapThreshold: () -> Int = { 100 },
    /**
     * Receives a [JudgementRecord] for everything that happens to a submission in judgement, in the order in which
     * it happens. Used to keep the history of the judgement of a task, so that it can be replayed.
     */
    private val recorder: ((JudgementRecord) -> Unit)? = null,
    /**
     * The lock of the evaluation, under which its submissions are processed. Everything this validator decides in
     * a transaction of its own (a verdict with the rules that follow from it) takes place under that lock, too.
     * Without one, the validator uses a lock of its own.
     */
    lock: Any? = null,
) : AnswerSetValidator, JudgementValidator {

    companion object {
        private val counter = AtomicInteger()

        /**
         * Numbers the [JudgementEvent]s of all validators. Starting from the current time keeps the numbers
         * increasing when the server is restarted, which a judgement view that stays open relies on.
         */
        private val eventCounter = AtomicLong(System.currentTimeMillis())

        /** The number of [JudgementEvent]s a validator keeps. */
        private const val RECENT_EVENTS = 100
        private const val judgementTimeout = 60_000 //ms until a request is re-scheduled

        /**
         * The number of verdicts per validator that a judge can still revise (see [judge]): the most recent ones of
         * all judges together. A judge has an overview of their own ones (see [judgedBy]), so it covers a task with
         * many submissions.
         */
        private const val REVISABLE_JUDGEMENTS = 5_000

        /**
         * How long (in milliseconds) an answer set in the queue may be missing from the database before it is given
         * up; see [load].
         */
        private const val MISSING_TIMEOUT = 30_000L

        /** How long (in milliseconds) a submission is still listed in the [overview] after it has received its verdict. */
        const val OVERVIEW_HOLD = 5_000L

        /** The number of submissions with a verdict that are remembered for the [overview]; a changed verdict brings one back. */
        private const val OVERVIEW_RESOLVED = 1_000

        /** The number of tokens of elements taken from their judge by an administrator that are remembered (see [superseded]). */
        private const val SUPERSEDED_TOKENS = 500

        private val LOGGER = LoggerFactory.getLogger(BasicJudgementValidator::class.java)

        private const val defaultPriority = 0;

        /**
         * The key used to read the task type configuration order
         * The value expected under this key is LIFO, which results in LIFO ordering of the queue,
         * all other parameters or the absence of one results in the default FIFO behaviour.
         */
        private const val CONFIGURATION_ORDER_KEY = "JUDGEMENT.order"

        /**
         * The key used to read the task type configuration priority.
         * The value is expected to be a number. Higher number represents higher priority.
         * Consumers are expected to respect the {priority}
         */
        private const val CONFIGURATION_PRIORITY_KEY = "JUDGEMENT.priority"


    }

    /** The [BasicJudgementValidator]'s ID is simply an auto-incrementing number. */
    override val id = "bjv${counter.incrementAndGet()}"

    /** A [BasicJudgementValidator] is always deferring. */
    override val deferring: Boolean = true

    /** The priority of this [JudgementValidator], higher priorities are represent by a higher number and consumers are expected to respect this */
    override val priority = this.taskType.configuration[CONFIGURATION_PRIORITY_KEY]?.toInt() ?: defaultPriority

    /**
     * The lock under which this validator gives verdicts; see the constructor. It is taken before [updateLock],
     * never while holding it without holding this one already.
     *
     * A verdict and the rules that follow from it are decided by looking at the stored submissions. So is the
     * processing of a new submission. If the two overlapped, neither would see what the other one is about to
     * store, and their decisions could contradict each other: a submission that a judge has just rated could be
     * ignored in favour of a later one, or a member could end up with one submission too many that counts.
     */
    private val sequence: Any = lock ?: Any()

    /** Internal lock on relevant data structures. */
    private val updateLock = ReentrantReadWriteLock()

    /** Internal queue that keeps track of all the [AnswerSetId]s and associated [ItemRange]s that require judgement. */
    private val queue = LinkedList<Pair<AnswerSetId,ItemRange>>()

    /** Internal map of all [AnswerSetId]s and associated [ItemRange]s that have been retrieved by a judge and are pending a verdict. */
    private val waiting = HashMap<String, Pair<AnswerSetId,ItemRange>>()

    /** Internal queue that keeps track of all the pending [ItemRange]s in need of judgement. */
    private val queuedItemRanges: MutableMap<ItemRange, MutableList<AnswerSetId>> = HashMap()

    /** Helper structure to keep track when a request needs to be re-scheduled */
    private val timeouts = mutableListOf<Pair<Long, String>>()

    /**
     * The [ItemRange]s that have come back from a judge without a verdict (see [checkTimeOuts]) and have not been
     * looked at since: with automatic rating by overlap, a verdict that was given while they were with their judge may
     * hold for them (see [nextInternal]).
     */
    private val returned = LinkedHashSet<ItemRange>()

    /** Internal map of known [ItemRange]s to associated [DbVerdictStatus]. */
    private val cache: MutableMap<ItemRange, DbVerdictStatus> = ConcurrentHashMap()

    /**
     * The most recent judgements by token. A judge who notices a mistake can send another verdict for the same
     * token (see [judge]).
     */
    private val judged = object : LinkedHashMap<String, Judgement>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Judgement>): Boolean = this.size > REVISABLE_JUDGEMENTS
    }

    /**
     * A judgement that has been made.
     *
     * @param first The [AnswerSetId] that was presented to the judge.
     * @param range The judged [ItemRange].
     * @param verdict The verdict.
     * @param answerSets The [AnswerSetId]s that received the verdict.
     * @param ranges The judged [ItemRange] and all [ItemRange]s that have taken over its verdict because they overlap with it.
     * @param judge The ID of the user who has judged; null if unknown.
     * @param time When the verdict was given, or changed last (milliseconds).
     * @param others The number of answer sets other than [first] that have their verdict from this judgement when it
     * is made or changed: those of the same segment and those that took the verdict over because they overlap.
     */
    private class Judgement(
        val first: AnswerSetId, val range: ItemRange, val verdict: ApiVerdictStatus, val answerSets: List<AnswerSetId>, val ranges: MutableSet<ItemRange>,
        val judge: String? = null, val time: Long = System.currentTimeMillis(), var others: Int = 0
    )

    /**
     * The answer sets that a rule has ignored (repeated items, number of submissions per member), as opposed to those
     * a judge has left undecided: both are [DbVerdictStatus.UNDECIDABLE]. When a judge changes a verdict that was the
     * reason for a rule to ignore submissions, these are looked at again (see [reconsider]).
     */
    private val ignoredByRule = HashSet<AnswerSetId>()

    /**
     * The [ItemRange]s whose verdict comes from a judge (with the token of that judgement) or is known from the task
     * (no token). With automatic rating by overlap, these are the ones other submissions take their verdict from; a
     * verdict that was itself taken over is not passed on.
     */
    private val sources = HashMap<ItemRange, String?>()

    /**
     * The answer sets of the queue that were not found in the database, with the time at which that was noticed
     * first; see [load].
     */
    private val notFound = HashMap<AnswerSetId, Long>()

    /** How long an answer set of the queue may be missing from the database before it is given up; see [load]. */
    @get:JsonIgnore
    internal var missingTimeout = MISSING_TIMEOUT

    /**
     * Who is looking at an element.
     *
     * @param id The ID of the judge, if known.
     * @param name The name of the judge, if known.
     * @param since The time (in milliseconds) since which the judge has had the element.
     */
    private class Holder(val id: String?, val name: String?, val since: Long)

    /** Who is looking at the element with a given token. */
    private val holders = HashMap<String, Holder>()

    /**
     * The tokens of elements that were taken from their judge because an administrator has placed a verdict for
     * them (see [judgeDirectly]); the most recent ones, oldest first.
     */
    private val supersededTokens = LinkedHashSet<String>()

    /** A submission in judgement, for the [overview]. */
    private class Tracked(val submission: JudgedSubmission, val queued: Long) {
        var verdict: ApiVerdictStatus? = null
        var how: JudgementRecordType? = null
        var by: String? = null
        var resolved: Long? = null
    }

    /**
     * The submissions in judgement in the order of their arrival: those that wait for a verdict and the most recent
     * ones that have received one.
     */
    private val tracked = LinkedHashMap<AnswerSetId, Tracked>()

    /** The submissions in [tracked] that have received their verdict, oldest verdict first. */
    private val resolved = ArrayDeque<AnswerSetId>()

    /** The most recent verdicts, oldest first. */
    private val recent = ArrayDeque<JudgementEvent>()

    /** Internal flag whether to use LIFO */
    private val lifo = when(this.taskType.configuration.getOrDefault(CONFIGURATION_ORDER_KEY, "fifo")) {
        "lifo" -> true
        else -> false
    }

    /** True, if submissions of a member for a media item are ignored once that member has a correct submission for the item; see [RepeatedItemRule]. */
    private val ignoreRepeatedItems = RepeatedItemRule.appliesTo(this.taskType)

    /** The maximum number of submissions of a member that count (verdict correct or wrong), or null if there is no such limit; see [MemberLimitRule]. */
    private val memberLimit: Int? = MemberLimitRule.limitOf(this.taskType)

    init {
        knownCorrectRanges.forEach { this.cache[it] = DbVerdictStatus.CORRECT; this.sources[it] = null }
        knownWrongRanges.forEach { this.cache[it] = DbVerdictStatus.WRONG; this.sources[it] = null }
    }

    /**
     * Tells this validator what has been decided for its task so far.
     *
     * A validator remembers the verdicts it has seen being given: a submission that arrives later receives the
     * verdict of its segment or, with automatic rating by overlap, that of a judged segment that overlaps enough. A
     * validator that is created for a task that has submissions already (the server has been restarted) has seen
     * nothing. With this, it knows the verdicts again, so that judges are not asked about a segment a second time.
     *
     * The verdicts are those of the stored answer sets. The history of the judgement of the task, if there is one,
     * tells how each of them came about. That matters in three places:
     *
     * - A verdict of a judge is passed on to segments that overlap enough; a verdict that was itself taken over is not
     *   (see [sources]). Without a history, every segment with a verdict passes it on.
     * - An answer set that a rule has ignored is undecidable like one that a judge has left undecided, but it says
     *   nothing about its segment. Without a history, an undecidable answer set only counts as a verdict where no such
     *   rule is in place. The answer sets a rule has ignored are remembered as such again (see [ignoredByRule]).
     * - Where an administrator has changed the verdicts of single submissions, so that those of a segment differ, the
     *   segment keeps the verdict it has from judgement. Without a history, such a segment has no verdict that is
     *   known: a judge decides about the next submission of it.
     *
     * Answer sets that still wait for a verdict are left alone; whoever creates the validator hands them to
     * [validate] again. The verdicts judges can still revise (see [judged]) are not restored: their tokens are gone.
     *
     * Called before anybody else uses the validator. Requires an ongoing transaction.
     *
     * @param answerSets The stored answer sets of the task.
     * @param history The history of the judgement of the task in its order; empty if there is none.
     * @return The number of segments whose verdict is known from this.
     */
    fun restore(answerSets: Sequence<DbAnswerSet>, history: List<JudgementRecord> = emptyList()): Int = this.updateLock.write {
        /* What has set the verdict of an answer set last, and which answer sets a judge has judged. */
        val last = HashMap<AnswerSetId, JudgementRecord>()
        val byJudge = HashSet<AnswerSetId>()
        for (record in history) {
            when (record.type) {
                JudgementRecordType.VERDICT -> record.answerSets.forEach { last[it] = record; byJudge.add(it) }
                JudgementRecordType.AUTOMATIC,
                JudgementRecordType.REVISED,
                JudgementRecordType.IGNORED -> record.answerSets.forEach { last[it] = record }
                /* The answer set waits for a verdict (again, if a changed verdict has brought it back). */
                JudgementRecordType.QUEUED -> record.answerSets.forEach { last.remove(it) }
                else -> { /* Who has looked at what says nothing about verdicts. */ }
            }
        }

        /* The stored answer sets by segment, as validate() sees them. */
        class Stored(val id: AnswerSetId, val status: ApiVerdictStatus)
        val segments = LinkedHashMap<ItemRange, MutableList<Stored>>()
        for (answerSet in answerSets) {
            val range = try {
                ItemRange(answerSet.answers.firstOrNull() ?: continue)
            } catch (e: Exception) {
                continue /* An answer without what a segment is made of. */
            }
            segments.getOrPut(range) { mutableListOf() }.add(Stored(answerSet.id, answerSet.status.toApi()))
        }

        val rules = this.ignoreRepeatedItems || this.memberLimit != null
        var known = 0
        var passedOn = 0
        for ((range, stored) in segments) {
            if (this.cache.containsKey(range)) continue /* Known from the task itself. */

            /* The answer sets whose verdict says something about the segment. */
            val decided = ArrayList<Stored>()
            for (entry in stored) {
                val how = last[entry.id]
                when (entry.status) {
                    ApiVerdictStatus.CORRECT,
                    ApiVerdictStatus.WRONG -> decided.add(entry)
                    ApiVerdictStatus.UNDECIDABLE -> when {
                        how?.type == JudgementRecordType.IGNORED -> this.ignoredByRule.add(entry.id)
                        how != null && how.verdict == ApiVerdictStatus.UNDECIDABLE -> decided.add(entry)
                        how == null && !rules -> decided.add(entry)
                        else -> { /* A rule or a judge: not known, so it says nothing. */ }
                    }
                    else -> { /* It waits for a verdict. */ }
                }
            }
            if (decided.isEmpty()) continue
            var verdicts = decided.map { it.status }.toSet()
            if (verdicts.size > 1) {
                /* An administrator has changed single submissions: the segment has the verdict it has from judgement. */
                verdicts = decided.filter { entry ->
                    last[entry.id]?.let { (it.type == JudgementRecordType.VERDICT || it.type == JudgementRecordType.AUTOMATIC) && it.verdict == entry.status } ?: false
                }.map { it.status }.toSet()
            }
            val verdict = verdicts.singleOrNull() ?: continue
            this.cache[range] = verdict.toDb()
            known++
            /* A verdict of a judge is passed on by overlap; so is one of which the history knows nothing. */
            if (decided.any { it.id in byJudge } || decided.none { last.containsKey(it.id) }) {
                this.sources[range] = null
                passedOn++
            }
        }
        if (known > 0 || this.ignoredByRule.isNotEmpty()) {
            LOGGER.info(
                "Judgement of task '${this.taskTemplate.name}': the verdicts of $known segment(s) are known again ($passedOn of them can be taken over by segments that overlap enough); " +
                    "${this.ignoredByRule.size} submission(s) are known to have been ignored by a rule."
            )
        }
        known
    }

    /** The most recent verdicts of this [BasicJudgementValidator], oldest first. */
    @get:JsonIgnore
    override val events: List<JudgementEvent>
        get() = this.updateLock.read { this.recent.toList() }

    /** Returns the number of [DbSubmission]s that are currently pending a judgement. */
    override val pending: Int
        get() = updateLock.read { this.queue.size + this.waiting.size }

    /** Returns the number of [DbAnswerSet]s pending judgement. */
    override val open: Int
        get() {
            checkTimeOuts()
            return this.updateLock.read { this.queue.size }
        }

    /** True, if there are [DbAnswerSet]s pending judgement. */
    override val hasOpen: Boolean
        get() {
            checkTimeOuts()
            return this.updateLock.read { this.queue.isNotEmpty() }
        }

    /**
     * Validates the [DbAnswerSet]. For the [BasicJudgementValidator] this means that the [DbAnswerSet] is enqueued for judgement.
     *
     * @param answerSet The [DbAnswerSet] to validate.
     */
    override fun validate(answerSet: DbAnswerSet) = synchronized(this.sequence) {
        this.store.transactional {
            //only validate submissions which are not already validated
            if (answerSet.status != DbVerdictStatus.INDETERMINATE) {
                return@transactional
            }

            //check cache first — ConcurrentHashMap, safe without lock
            val itemRange = ItemRange(answerSet.answers.first()) //TODO reason about semantics
            /*
             * The verdict may be known: for the same segment or, with automatic rating by overlap, for a judged segment
             * that overlaps enough. Otherwise, the answer set waits for a judge. Looking the verdict up and joining the
             * queue is one step under the lock, so that a verdict that is given at the same moment cannot be missed.
             */
            val submission = this.describe(answerSet)
            val cachedStatus = this.updateLock.write {
                val known = this.cache[itemRange] ?: this.inherit(itemRange)
                this.arrived(submission)
                if (known != null) {
                    this.note(JudgementRecordType.AUTOMATIC, listOf(answerSet.id), verdict = known.toApi())
                } else {
                    if (itemRange !in this.queuedItemRanges.keys) {
                        if (this.lifo) {
                            this.queue.offerFirst(answerSet.id to itemRange)
                        } else {
                            this.queue.offerLast(answerSet.id to itemRange)
                        }
                        this.queuedItemRanges[itemRange] = mutableListOf(answerSet.id)
                    } else {
                        this.queuedItemRanges[itemRange]!!.add(answerSet.id)
                        /* The segment is with a judge already: so is this submission. */
                        this.holderOf(itemRange)?.let { this.note(JudgementRecordType.TAKEN, listOf(answerSet.id), it.name) }
                    }
                }
                known
            }
            if (cachedStatus != null) {
                answerSet.status = cachedStatus
                /* A verdict that is known right away can also be the one a rule waits for (see applyRules). */
                val withdrawn = this.applyRules(answerSet)
                if (withdrawn.isNotEmpty()) {
                    this.updateLock.write {
                        this.note(JudgementRecordType.IGNORED, withdrawn)
                        this.dequeue(withdrawn)
                    }
                }
            }
        }
    }

    /**
     * Takes note of an answer set that a rule has ignored when it was submitted (see [JudgementValidator.ignored]).
     *
     * @param answerSet The [DbAnswerSet] that has been ignored.
     */
    override fun ignored(answerSet: DbAnswerSet) = synchronized(this.sequence) {
        /* Within the transaction of the submission (not a read-only one of its own, which would not see the answer set yet). */
        val submission = this.store.transactional { this.describe(answerSet) }
        this.updateLock.write {
            this.arrived(submission)
            this.note(JudgementRecordType.IGNORED, listOf(submission.answerSetId))
        }
    }

    /** Describes the submission of an answer set for the [overview] and the history. Requires an ongoing transaction. */
    private fun describe(answerSet: DbAnswerSet): JudgedSubmission {
        val answer = answerSet.answers.firstOrNull()
        val submission = answerSet.submission
        return JudgedSubmission(answerSet.id, submission.user.username, submission.team.name, answer?.item?.name, answer?.start, answer?.end, answer?.text, submission.timestamp)
    }

    /**
     * Takes note of a submission that has arrived for judgement. The caller must hold the write lock.
     *
     * @param submission The submission.
     */
    private fun arrived(submission: JudgedSubmission) {
        val now = System.currentTimeMillis()
        /* A submission that arrives again (after a restart of the server) keeps its place. */
        this.tracked[submission.answerSetId] = Tracked(submission, this.tracked[submission.answerSetId]?.queued ?: now)
        this.resolved.remove(submission.answerSetId)
        this.record(JudgementRecord(JudgementRecordType.QUEUED, now, listOf(submission.answerSetId), submission))
    }

    /**
     * Takes note of something that has happened to submissions in judgement: for the [overview] and for the
     * history. The caller must hold the write lock.
     *
     * @param type What has happened.
     * @param answerSets The IDs of the answer sets it has happened to.
     * @param judge The name of the judge, if a judge was involved.
     * @param verdict The verdict, if there is one.
     */
    private fun note(type: JudgementRecordType, answerSets: Collection<AnswerSetId>, judge: String? = null, verdict: ApiVerdictStatus? = null) {
        val now = System.currentTimeMillis()
        val ids = when (type) {
            /* A submission that has its verdict keeps it: it is neither ignored nor removed afterwards. */
            JudgementRecordType.IGNORED,
            JudgementRecordType.REMOVED -> answerSets.distinct().filter { this.tracked[it]?.let { entry -> entry.resolved == null } ?: false }
            else -> answerSets.distinct()
        }
        if (ids.isEmpty()) return
        when (type) {
            JudgementRecordType.VERDICT,
            JudgementRecordType.AUTOMATIC,
            JudgementRecordType.IGNORED,
            JudgementRecordType.REVISED -> for (id in ids) {
                val entry = this.tracked[id] ?: continue
                entry.verdict = if (type == JudgementRecordType.IGNORED) ApiVerdictStatus.UNDECIDABLE else verdict
                entry.how = type
                entry.by = judge
                entry.resolved = now
                this.resolved.remove(id)
                this.resolved.addLast(id)
            }
            JudgementRecordType.REMOVED -> ids.forEach { this.tracked.remove(it); this.resolved.remove(it) }
            else -> { /* Who is looking at what is taken from the queue itself. */ }
        }
        when (type) {
            JudgementRecordType.IGNORED -> this.ignoredByRule.addAll(ids)
            JudgementRecordType.VERDICT,
            JudgementRecordType.AUTOMATIC,
            JudgementRecordType.REVISED,
            JudgementRecordType.REMOVED -> this.ignoredByRule.removeAll(ids.toSet())
            else -> { }
        }
        while (this.resolved.size > OVERVIEW_RESOLVED) {
            this.tracked.remove(this.resolved.removeFirst())
        }
        this.record(JudgementRecord(type, now, ids, null, judge, if (type == JudgementRecordType.IGNORED) ApiVerdictStatus.UNDECIDABLE else verdict))
    }

    /** Hands a [JudgementRecord] to the [recorder]. Keeping the history must never get in the way of judging. */
    private fun record(record: JudgementRecord) {
        try {
            this.recorder?.invoke(record)
        } catch (e: Throwable) {
            LOGGER.warn("A record of the judgement history could not be passed on: ${e.message}")
        }
    }

    /** The judge who is looking at the given [ItemRange], if any. The caller must hold the lock. */
    private fun holderOf(range: ItemRange): Holder? = this.waiting.entries.firstOrNull { it.value.second == range }?.let { this.holders[it.key] }

    /**
     * Retrieves and returns the next element that requires a verdict from this [JudgementValidator]'s internal queue.
     *
     * If such an element exists, then the [ApiAnswerSet] is returned alongside a unique token, that can be used to update
     * the [ApiAnswerSet]'s [VerdictStatus].
     *
     * @return [Pair] containing a string token and the [ApiAnswerSet] that should be judged. Can be null!
     */
    override fun next(): Pair<String, ApiAnswerSet>? = this.next(null)

    /**
     * Retrieves the next element that requires a verdict for the given judge; see [next].
     *
     * @param judge The ID of the user who is going to judge the element; null if unknown.
     */
    override fun next(judge: String?): Pair<String, ApiAnswerSet>? = synchronized(this.sequence) { this.nextInternal(judge) }

    /** See [next]. The caller holds the lock of the evaluation: an entry whose verdict is known by now receives it here. */
    private fun nextInternal(judge: String?): Pair<String, ApiAnswerSet>? = this.updateLock.write {
        checkTimeOuts()

        /*
         * With automatic rating by overlap, a judged segment that overlaps enough says what the verdict is. That is
         * looked at when a submission arrives and when a segment is judged, but a segment that is with a judge at
         * that time is left to that judge. If it comes back without a verdict, it takes the verdict over now, wherever
         * it is in the queue, instead of going to a judge once more.
         */
        if (this.returned.isNotEmpty()) {
            val back = this.returned.toList()
            this.returned.clear()
            val presented = this.waiting.values.map { it.second }.toSet()
            for (range in back) {
                if (range in presented || this.cache[range] != null || this.queuedItemRanges[range].isNullOrEmpty()) continue
                this.takeOver(range)
            }
        }

        var remaining = this.queue.size
        while (remaining-- > 0) {
            val polled = this.queue.poll() ?: break
            val range = polled.second
            val ids = this.queuedItemRanges[range]
            if (ids.isNullOrEmpty()) {
                /* All answer sets of the entry have been withdrawn from judgement in the meantime (see dequeue()). */
                this.queuedItemRanges.remove(range)
                continue
            }

            /* The verdict for the segment is known by now: the answer sets were not in the database yet when it was given (see load()). */
            val known = this.cache[range]
            if (known != null) {
                this.resolve(range, known)
                continue
            }

            /* Nothing is handed to a judge for which a judged segment that overlaps enough says what the verdict is (see above). */
            if (this.takeOver(range)) {
                continue
            }

            var judgeName: String? = null
            val offer = this.store.transactional(true) {
                val (found, missing) = this.load(ids)
                /* The answer set the entry was queued with is the one to look at; if it is missing, another one of the same segment is. */
                val answerSet = found.firstOrNull { it.id == polled.first } ?: found.firstOrNull()
                judgeName = this.nameOf(judge)
                Triple(answerSet?.id, answerSet?.toApi(), found.map { it.id } + missing)
            }
            val answerSetId = offer.first
            val answerSet = offer.second
            if (offer.third.isEmpty()) {
                this.queuedItemRanges.remove(range) /* None of the answer sets exists (anymore). */
                continue
            }
            this.queuedItemRanges[range] = offer.third.toMutableList()
            if (answerSetId == null || answerSet == null) {
                this.queue.offer(polled) /* Nothing to show yet: the entry stays in the queue, the next one is tried. */
                continue
            }
            val token = UUID.randomUUID().toString()
            this.waiting[token] = answerSetId to range
            this.holders[token] = Holder(judge, judgeName, System.currentTimeMillis())
            this.timeouts.add((System.currentTimeMillis() + judgementTimeout) to token)
            this.note(JudgementRecordType.TAKEN, offer.third, judgeName)
            AuditLogger.prepareJudgement(answerSet, this, token)
            return@write token to answerSet
        }
        null
    }

    /**
     * With automatic rating by overlap: makes an entry of the queue take over the verdict of a judged segment it
     * overlaps with enough (see [sourceFor]), if there is one.
     *
     * The caller must hold the write lock; the entry of the range is not with a judge. It leaves the queue, unless
     * some of its answer sets are not in the database yet (see [settle]).
     *
     * @param range The [ItemRange] of the entry.
     * @return True, if the entry has taken a verdict over, so that there is nothing to judge.
     */
    private fun takeOver(range: ItemRange): Boolean {
        /* The usual case needs no transaction: only equal segments share a verdict, or nothing has been judged. */
        if (this.sources.isEmpty() || this.threshold() >= 100 || range.length <= 0L) return false
        var source: ItemRange? = null
        var verdict: DbVerdictStatus? = null
        var apiVerdict: ApiVerdictStatus? = null
        var result: Rated? = null
        val ignored = this.store.transactional {
            val withdrawn = mutableListOf<AnswerSetId>()
            val from = this.sourceFor(range, this.threshold()) ?: return@transactional withdrawn
            val known = this.cache[from] ?: return@transactional withdrawn
            source = from
            verdict = known
            apiVerdict = known.toApi()
            result = this.rate(range, known, withdrawn)
            withdrawn
        }
        val rated = result ?: return false
        val taken = verdict ?: return false
        this.settle(range, taken, source?.let { this.sources[it] }?.let { token -> this.judged[token] }, rated.missing)
        this.note(JudgementRecordType.AUTOMATIC, rated.rated, verdict = apiVerdict)
        this.note(JudgementRecordType.REMOVED, rated.others - ignored.toSet())
        this.note(JudgementRecordType.IGNORED, ignored)
        this.dequeue(ignored)
        return true
    }

    /**
     * Loads the answer sets with the given IDs.
     *
     * An answer set joins the queue while its submission is being processed, i.e., before the transaction of that
     * submission is committed. Until then, the answer set cannot be found here. It must not get lost because of
     * that: the caller keeps the IDs that are returned as missing in the queue, and they are tried again later. An
     * answer set that stays missing (its submission has failed) is given up after [missingTimeout].
     *
     * Requires an ongoing transaction; the caller must hold the write lock.
     *
     * @param ids The [AnswerSetId]s to load.
     * @return The answer sets that were found and the IDs that are missing (without those that have been given up).
     */
    private fun load(ids: Collection<AnswerSetId>): Pair<List<DbAnswerSet>, List<AnswerSetId>> {
        val found = mutableListOf<DbAnswerSet>()
        val missing = mutableListOf<AnswerSetId>()
        val now = System.currentTimeMillis()
        for (id in ids.distinct()) {
            val answerSet = DbAnswerSet.query(DbAnswerSet::id eq id).singleOrNull()
            if (answerSet != null) {
                found.add(answerSet)
                this.notFound.remove(id)
            } else if (now - this.notFound.getOrPut(id) { now } < this.missingTimeout) {
                missing.add(id)
            } else {
                this.notFound.remove(id)
                this.note(JudgementRecordType.REMOVED, listOf(id))
            }
        }
        return found to missing
    }

    /**
     * Gives the verdict that is known for an [ItemRange] to the answer sets that still wait in the queue for it.
     * These are answer sets that were not in the database yet when the verdict was given (see [load]).
     *
     * The caller must hold the write lock; the entry of the range has been taken from [queue].
     *
     * @param range The [ItemRange] with a known verdict.
     * @param verdict The verdict.
     */
    private fun resolve(range: ItemRange, verdict: DbVerdictStatus) {
        val ids = this.queuedItemRanges[range] ?: return
        var missing: List<AnswerSetId> = emptyList()
        var apiVerdict: ApiVerdictStatus? = null
        val rated = mutableListOf<AnswerSetId>()
        val others = mutableListOf<AnswerSetId>()
        val ignored = this.store.transactional {
            val withdrawn = mutableListOf<AnswerSetId>()
            val (found, notYet) = this.load(ids)
            missing = notYet
            apiVerdict = verdict.toApi()
            for (answerSet in found.sortedBy { it.submission.timestamp }) {
                if (answerSet.status != DbVerdictStatus.INDETERMINATE) {
                    others.add(answerSet.id)
                } else if (this.applyVerdict(answerSet, verdict, withdrawn)) {
                    rated.add(answerSet.id)
                }
            }
            withdrawn
        }
        this.requeue(range, missing)
        this.note(JudgementRecordType.AUTOMATIC, rated, verdict = apiVerdict)
        this.note(JudgementRecordType.IGNORED, ignored)
        this.note(JudgementRecordType.REMOVED, others - ignored.toSet())
        this.dequeue(ignored)
    }

    /**
     * Leaves the given answer sets of an [ItemRange] in the queue and takes the range out of it if there are none.
     *
     * The caller must hold the write lock.
     *
     * @param range The [ItemRange].
     * @param ids The [AnswerSetId]s that still wait for a verdict for the range.
     */
    private fun requeue(range: ItemRange, ids: List<AnswerSetId>) {
        this.queue.removeIf { it.second == range }
        if (ids.isEmpty()) {
            this.queuedItemRanges.remove(range)
        } else {
            this.queuedItemRanges[range] = ids.toMutableList()
            this.queue.offer(ids.first() to range)
        }
    }

    /**
     * Places a verdict for the [Submission] identified by the given token.
     *
     * A token can be used again after its verdict, in order to revise that verdict (a judge who has pressed the
     * wrong button). This is possible for the most recent verdicts of this [JudgementValidator].
     *
     * @param token The token used to identify the [Submission].
     * @param verdict The verdict of the judge.
     */
    override fun judge(token: String, verdict: ApiVerdictStatus) = this.judge(token, verdict, null)

    /**
     * Places a verdict for the [Submission] identified by the given token on behalf of the given judge; see [judge].
     *
     * @param token The token used to identify the [Submission].
     * @param verdict The verdict of the judge.
     * @param judge The ID of the user who has judged; null if unknown.
     */
    override fun judge(token: String, verdict: ApiVerdictStatus, judge: String?) {
        this.judgeInternal(token, verdict, judge)
    }

    /**
     * The judgements of the given judge that can still be changed, most recent first: what the judge has seen, the
     * verdict, and the status the answer set has now (which differs, if somebody else has changed it since).
     *
     * @param judge The ID of the judge.
     */
    override fun judgedBy(judge: String): List<OwnJudgement> {
        val own = this.updateLock.read {
            this.judged.entries.filter { it.value.judge == judge }.map { it.key to it.value }
        }
        if (own.isEmpty()) return emptyList()
        return this.store.transactional(true) {
            own.mapNotNull { (token, judgement) ->
                val answerSet = DbAnswerSet.query(DbAnswerSet::id eq judgement.first).singleOrNull() ?: return@mapNotNull null
                OwnJudgement(token, answerSet.toApi(), judgement.verdict, answerSet.status.toApi(), judgement.time, judgement.others)
            }
        }.sortedByDescending { it.time }
    }

    /** True, if the given token belongs to a judgement that has been made (and can be changed with it). */
    override fun isJudged(token: String): Boolean = this.updateLock.read { token in this.judged }

    /** What the verdict that was placed last has done to other submissions. Written under the write lock. */
    private var outcome = JudgementOutcome.NONE

    /**
     * Places a verdict as [judge] does and tells what it has done to submissions other than the one the judge has
     * seen: how many have received the verdict with it, and how many a rule ignores now.
     */
    override fun judgeWithOutcome(token: String, verdict: ApiVerdictStatus, judge: String?): JudgementOutcome = synchronized(this.sequence) {
        this.updateLock.write {
            this.outcome = JudgementOutcome.NONE
            this.judge(token, verdict, judge)
            this.outcome
        }
    }

    /**
     * Extends the reservation of the element identified by the given token by another timeout period, because the
     * judge is still working on it.
     *
     * @param token The token used to identify the element.
     * @return True, if the element is still reserved for the holder of the token.
     */
    override fun keepAlive(token: String, extend: Boolean): Boolean = this.updateLock.write {
        this.checkTimeOuts()
        if (!this.waiting.containsKey(token)) {
            return@write false
        }
        if (extend) {
            this.timeouts.removeAll { it.second == token }
            this.timeouts.add((System.currentTimeMillis() + judgementTimeout) to token)
        }
        true
    }

    override fun superseded(token: String): Boolean = this.updateLock.read { token in this.supersededTokens }

    /**
     * Places a verdict for answer sets that wait for one, without them having been handed out (see
     * [JudgementValidator.judgeDirectly]).
     *
     * Every segment with one of the given answer sets is judged, in the order in which the segments have arrived:
     * with the rules for repeated items and for the number of submissions per member, the earlier submission comes
     * first, as it does when judges work through the queue.
     */
    override fun judgeDirectly(answerSets: Collection<AnswerSetId>, verdict: ApiVerdictStatus, judge: String?): DirectJudgement = synchronized(this.sequence) { this.judgeDirectlyInternal(answerSets, verdict, judge) }

    /** See [judgeDirectly]. The caller holds the lock of the evaluation. */
    private fun judgeDirectlyInternal(answerSets: Collection<AnswerSetId>, verdict: ApiVerdictStatus, judge: String?): DirectJudgement = this.updateLock.write {
        this.checkTimeOuts()
        val selected = answerSets.toSet()
        val tokens = mutableListOf<String>()
        val elements = mutableListOf<AnswerSetId>()
        fun ranges(): List<ItemRange> = this.queuedItemRanges.entries.filter { (_, ids) -> ids.any { it in selected } }.map { it.key }

        /*
         * A segment whose verdict is known only waits for answer sets that were not in the database yet when the
         * verdict was given (see load()). They receive that verdict now, and not another one for the same segment.
         */
        val presented = this.waiting.values.map { it.second }.toSet()
        for (range in ranges()) {
            val known = this.cache[range] ?: continue
            if (range in presented) continue
            this.queue.removeIf { it.second == range }
            this.resolve(range, known)
        }

        /* The given answer sets that wait for a verdict: those of segments without one. */
        fun stillWaiting(): Set<AnswerSetId> {
            val ids = HashSet<AnswerSetId>()
            for ((range, queued) in this.queuedItemRanges) {
                if (this.cache[range] == null) queued.filterTo(ids) { it in selected }
            }
            return ids
        }
        val before = stillWaiting()
        if (before.isEmpty()) return@write DirectJudgement(0, 0, tokens, elements)

        val position = HashMap<AnswerSetId, Int>()
        this.tracked.keys.forEachIndexed { index, id -> position[id] = index }
        val inOrder = ranges().sortedBy { range -> this.queuedItemRanges[range]?.minOfOrNull { position[it] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE }
        for (range in inOrder) {
            /*
             * A segment may be done by now: it has taken the verdict over from a segment before it (by overlap), or
             * a rule has withdrawn its answer sets from judgement because of a verdict before it.
             */
            if (this.cache[range] != null) continue
            val ids = this.queuedItemRanges[range] ?: continue
            if (ids.none { it in selected }) continue

            /* The segment is taken from the queue, or from the judge who is looking at it. */
            val held = this.waiting.entries.firstOrNull { it.value.second == range }
            val first = if (held != null) {
                val heldToken = held.key
                val heldFirst = held.value.first
                this.waiting.remove(heldToken)
                this.holders.remove(heldToken)
                this.timeouts.removeAll { it.second == heldToken }
                this.supersededTokens.add(heldToken)
                while (this.supersededTokens.size > SUPERSEDED_TOKENS) {
                    this.supersededTokens.remove(this.supersededTokens.first())
                }
                heldFirst
            } else {
                val entry = this.queue.firstOrNull { it.second == range }
                this.queue.removeIf { it.second == range }
                entry?.first ?: ids.first()
            }

            /* From here on, this is a judgement like that of a judge, with a token of its own. */
            val token = UUID.randomUUID().toString()
            this.store.transactional(true) {
                DbAnswerSet.query(DbAnswerSet::id eq first).singleOrNull()?.toApi()
            }?.let { AuditLogger.prepareJudgement(it, this, token) }
            this.conclude(token, first to range, verdict, judge, revisable = false)
            tokens.add(token)
            elements.add(first)
        }
        val decided = before - stillWaiting()
        DirectJudgement(decided.size, decided.count { this.tracked[it]?.how == JudgementRecordType.IGNORED }, tokens, elements)
    }

    /**
     * Internal implementation for re-use of the judgement logic for re-use.
     *
     * @param token The token used to identify the [DbSubmission].
     * @param verdict The verdict of the judge.
     * @param judge The ID of the user who has judged; null if unknown.
     */
    protected fun judgeInternal(token: String, verdict: ApiVerdictStatus, judge: String? = null): AnswerSetId = synchronized(this.sequence) { this.updateLock.write {
        val next = this.waiting.remove(token)
        if (next == null) {
            val previous = this.judged[token]
            if (previous == null) {
                if (token in this.supersededTokens) {
                    throw JudgementSupersededException("An administrator has rated this submission in the meantime.")
                }
                throw JudgementTimeoutException("This JudgementValidator does not contain a submission for the token '$token'.") //submission with token not found TODO: this should be logged
            }
            return@write this.revise(token, previous, verdict, judge)
        }
        this.holders.remove(token)
        this.conclude(token, next, verdict, judge)
    } }

    /**
     * Applies a verdict to an element: to all answer sets of its segment and, with automatic rating by overlap, to
     * the segments in the queue that overlap enough.
     *
     * The caller must hold the write lock and must have taken the element out of [waiting] or [queue].
     *
     * @param token The token the judgement is known by; a later verdict with the same token revises it (see [revise]).
     * @param next The element: the answer set it was queued with and its [ItemRange].
     * @param verdict The verdict.
     * @param judge The ID of the user who has placed the verdict, if known.
     * @param revisable True, if the judgement is to be remembered so that the judge can change the verdict. Not so
     * for a verdict of an administrator: nobody holds its token, and it must not push the judgements of the judges
     * out of the limited number that are remembered.
     * @return The ID of the answer set the element was queued with.
     */
    private fun conclude(token: String, next: Pair<AnswerSetId, ItemRange>, verdict: ApiVerdictStatus, judge: String?, revisable: Boolean = true): AnswerSetId {
        /* Remove from queue set. */
        val otherSubmissions = this.queuedItemRanges.remove(next.second) ?: emptyList()
        val judgedAnswerSets = mutableListOf<AnswerSetId>()
        val judgement = Judgement(next.first, next.second, verdict, judgedAnswerSets, mutableSetOf(next.second), judge)
        /* Answer sets of the judged segment that are not in the database yet (see load()). */
        val leftover = mutableListOf<AnswerSetId>()
        /* With automatic rating by overlap: the segments from the queue that take the verdict over, each with its answer sets that are not in the database yet. */
        val adopted = mutableListOf<Pair<ItemRange, List<AnswerSetId>>>()
        /* The answer sets that have received the verdict automatically, and those that have left judgement without one. */
        val rated = mutableListOf<AnswerSetId>()
        val others = mutableListOf<AnswerSetId>()
        var applied: DbVerdictStatus? = null
        var event: JudgementEvent? = null
        val ignored = this.store.transactional {
            val users = mutableListOf<String>()
            val dbVerdict = verdict.toDb()
            val rules = this.ignoreRepeatedItems || this.memberLimit != null
            val withdrawn = mutableListOf<AnswerSetId>()
            val unjudged = mutableListOf<DbAnswerSet>()
            /* Answer sets of the segment that are not in the database yet stay in the queue; they receive the verdict later (see load()). */
            val (answerSets, missing) = this.load(otherSubmissions + next.first)
            leftover.addAll(missing)
            this.cache[next.second] = dbVerdict
            for (answerSet in answerSets) {
                if (answerSet.status != DbVerdictStatus.INDETERMINATE) {
                    /*
                     * An answer set that does not wait for a verdict anymore keeps its status: a rule has withdrawn
                     * it from judgement in the meantime, or an administrator has placed a verdict for it while the
                     * judge was looking at it.
                     */
                    others.add(answerSet.id)
                } else if (!rules) {
                    answerSet.status = dbVerdict
                    judgedAnswerSets.add(answerSet.id)
                    users.add(answerSet.submission.user.username)
                } else {
                    unjudged.add(answerSet)
                }
            }

            /*
             * With the rules for repeated items and for the number of submissions per member, the verdict is applied in
             * the order of submission. Every verdict can withdraw other answer sets of the same member from judgement,
             * also answer sets that are part of this very judgement.
             */
            for (answerSet in unjudged.sortedBy { it.submission.timestamp }) {
                if (answerSet.status != DbVerdictStatus.INDETERMINATE) {
                    continue /* Withdrawn by the verdict for another answer set of the same member. */
                }
                if (this.applyVerdict(answerSet, dbVerdict, withdrawn)) {
                    judgedAnswerSets.add(answerSet.id)
                    users.add(answerSet.submission.user.username)
                }
            }

            /*
             * Automatic rating by overlap: segments that wait in the queue and overlap enough with the judged one
             * receive the same verdict. A segment another judge is looking at is left to that judge, and so is a
             * segment for which another judged segment says otherwise.
             */
            var automatic = 0
            val threshold = this.threshold()
            if (threshold < 100 && next.second.length > 0L) {
                val presented = this.waiting.values.map { it.second }.toSet()
                for (range in this.queuedItemRanges.keys) {
                    if (range in presented || next.second.overlap(range) * 100.0 < threshold) continue
                    if (this.cache[range] != null) continue /* The verdict is known already; see resolve(). */
                    if (this.contradicted(range, dbVerdict, threshold, next.second)) continue
                    val result = this.rate(range, dbVerdict, withdrawn)
                    automatic += result.rated.size
                    rated.addAll(result.rated)
                    others.addAll(result.others)
                    adopted.add(range to result.missing)
                }
            }
            applied = dbVerdict
            event = JudgementEvent(eventCounter.incrementAndGet(), System.currentTimeMillis(), this.nameOf(judge), verdict, users.distinct(), automatic, false)
            withdrawn
        }
        if (revisable) {
            this.judged[token] = judgement
        }
        this.sources[next.second] = token
        this.requeue(next.second, leftover)
        applied?.let { dbVerdict -> adopted.forEach { (range, missing) -> this.settle(range, dbVerdict, judgement, missing) } }
        event?.let { this.remember(it) }
        this.note(JudgementRecordType.VERDICT, judgedAnswerSets, event?.judge, verdict)
        this.note(JudgementRecordType.AUTOMATIC, rated, verdict = verdict)
        this.note(JudgementRecordType.IGNORED, ignored)
        this.note(JudgementRecordType.REMOVED, others - ignored.toSet())
        this.dequeue(ignored)
        /* For the judge: what the verdict has done besides rating the submission that was on display. */
        this.outcome = JudgementOutcome(
            judgedAnswerSets.count { it != next.first } + rated.size,
            ignored.distinct().count { it != next.first },
            0
        )
        judgement.others = this.outcome.same
        return next.first
    }

    /** The overlap in percent from which a verdict is taken over automatically; 100 if only equal segments take it over. */
    private fun threshold(): Int = this.overlapThreshold().coerceIn(1, 100)

    /** The name of the user with the given ID; null if there is none. Requires an ongoing transaction. */
    private fun nameOf(userId: String?): String? = userId?.let { id -> DbUser.query(DbUser::id eq id).firstOrNull()?.username }

    /** Remembers a [JudgementEvent]. The caller must hold the write lock. */
    private fun remember(event: JudgementEvent) {
        this.recent.addLast(event)
        while (this.recent.size > RECENT_EVENTS) {
            this.recent.removeFirst()
        }
    }

    /**
     * With automatic rating by overlap: finds the [ItemRange] with a verdict by a judge (or known from the task) that
     * the given one overlaps with most, provided the overlap is large enough. If the given [ItemRange] overlaps
     * enough with several such ranges and their verdicts differ, there is no answer: a judge has to decide.
     *
     * Requires an ongoing transaction; the caller must hold the lock.
     *
     * @param range The [ItemRange] that needs a verdict.
     * @param threshold The overlap in percent that is required (see [threshold]).
     * @return The [ItemRange] to take the verdict from, or null.
     */
    private fun sourceFor(range: ItemRange, threshold: Int): ItemRange? {
        if (threshold >= 100 || range.length <= 0L) return null
        var best: ItemRange? = null
        var bestOverlap = 0.0
        for (source in this.sources.keys) {
            val overlap = source.overlap(range) * 100.0
            if (overlap < threshold) continue
            val verdict = this.cache[source] ?: continue
            if (best != null && this.cache[best] != verdict) return null
            if (overlap > bestOverlap) {
                best = source
                bestOverlap = overlap
            }
        }
        return best
    }

    /**
     * With automatic rating by overlap: true, if a judged segment other than the given one, with which the given
     * [ItemRange] overlaps enough, has another verdict than the given one.
     *
     * Requires an ongoing transaction; the caller must hold the lock.
     *
     * @param range The [ItemRange] that is about to take a verdict over.
     * @param verdict The verdict it is about to take over.
     * @param threshold The overlap in percent that is required (see [threshold]).
     * @param except The judged segment the verdict comes from.
     */
    private fun contradicted(range: ItemRange, verdict: DbVerdictStatus, threshold: Int, except: ItemRange): Boolean =
        this.sources.keys.any { source ->
            source != except && source.overlap(range) * 100.0 >= threshold && this.cache[source].let { it != null && it != verdict }
        }

    /**
     * With automatic rating by overlap: makes the given [ItemRange], for which a submission has just arrived, take
     * over the verdict of a judged segment it overlaps with enough (see [sourceFor]).
     *
     * Requires an ongoing transaction; the caller must hold the write lock.
     *
     * @param range The [ItemRange] of the new submission.
     * @return The verdict, or null if the submission has to wait for a judge.
     */
    private fun inherit(range: ItemRange): DbVerdictStatus? {
        if (range in this.queuedItemRanges) return null /* Submissions of this segment wait for a judge already; this one joins them. */
        if (this.sources.isEmpty() || range.length <= 0L) return null /* Nothing to take a verdict from. */
        val source = this.sourceFor(range, this.threshold()) ?: return null
        val verdict = this.cache[source] ?: return null
        this.cache[range] = verdict
        this.sources[source]?.let { token -> this.judged[token]?.ranges?.add(range) }
        return verdict
    }

    /**
     * What [rate] has done.
     *
     * @param rated The IDs of the answer sets that have received the verdict.
     * @param others The IDs of the answer sets that had left judgement before.
     * @param missing The IDs of the answer sets that are not in the database yet (see [load]).
     */
    private class Rated(val rated: List<AnswerSetId>, val others: List<AnswerSetId>, val missing: List<AnswerSetId>)

    /**
     * With automatic rating by overlap: gives a verdict to all answer sets that wait for a judge for the given
     * [ItemRange]. The queue is left as it is; once the transaction is committed, [settle] takes the range out of it.
     *
     * Requires an ongoing transaction; the caller must hold the write lock.
     *
     * @param range The [ItemRange] that takes over the verdict. It must not be with a judge.
     * @param verdict The verdict.
     * @param withdrawn Collects the [AnswerSetId]s of the answer sets that are no longer to be judged because of these verdicts.
     * @return What has been done.
     */
    private fun rate(range: ItemRange, verdict: DbVerdictStatus, withdrawn: MutableList<AnswerSetId>): Rated {
        val (answerSets, missing) = this.load(this.queuedItemRanges[range] ?: return Rated(emptyList(), emptyList(), emptyList()))
        val rated = mutableListOf<AnswerSetId>()
        val others = mutableListOf<AnswerSetId>()
        for (answerSet in answerSets.sortedBy { it.submission.timestamp }) {
            if (answerSet.status != DbVerdictStatus.INDETERMINATE) {
                others.add(answerSet.id) /* Withdrawn from judgement in the meantime. */
            } else if (this.applyVerdict(answerSet, verdict, withdrawn)) {
                rated.add(answerSet.id)
            }
        }
        return Rated(rated, others, missing)
    }

    /**
     * With automatic rating by overlap: takes an [ItemRange] that has received its verdict by [rate] out of the queue
     * and remembers the verdict for later submissions of the same segment.
     *
     * The caller must hold the write lock.
     *
     * @param range The [ItemRange] that has taken over the verdict.
     * @param verdict The verdict.
     * @param judgement The [Judgement] the verdict comes from, if any; a revision of that judgement then reaches the range, too.
     * @param missing The answer sets of the range that are not in the database yet. They stay in the queue and receive the verdict later (see [load]).
     */
    private fun settle(range: ItemRange, verdict: DbVerdictStatus, judgement: Judgement?, missing: List<AnswerSetId>) {
        this.requeue(range, missing)
        this.cache[range] = verdict
        judgement?.ranges?.add(range)
    }

    /**
     * Rates the submissions in the queue that overlap enough with a segment that has a verdict by a judge, if
     * automatic rating by overlap is switched on. Called when that setting is changed; from then on, [judge] and
     * [validate] take care of it.
     *
     * @return The number of submissions that have received a verdict.
     */
    override fun rateOverlapping(): Int = synchronized(this.sequence) { this.rateOverlappingInternal() }

    /** See [rateOverlapping]. The caller holds the lock of the evaluation. */
    private fun rateOverlappingInternal(): Int = this.updateLock.write {
        if (this.queuedItemRanges.isEmpty() || this.sources.isEmpty()) return@write 0
        class Adopted(val range: ItemRange, val verdict: DbVerdictStatus, val apiVerdict: ApiVerdictStatus, val judgement: Judgement?, val result: Rated)
        val adopted = mutableListOf<Adopted>()
        var count = 0
        val ignored = this.store.transactional {
            val withdrawn = mutableListOf<AnswerSetId>()
            val threshold = this.threshold()
            if (threshold < 100) {
                val presented = this.waiting.values.map { it.second }.toSet()
                for (range in this.queuedItemRanges.keys) {
                    if (range in presented) continue /* Left to the judge who is looking at it. */
                    if (this.cache[range] != null) continue /* The verdict is known already; see resolve(). */
                    val source = this.sourceFor(range, threshold) ?: continue
                    val verdict = this.cache[source] ?: continue
                    val result = this.rate(range, verdict, withdrawn)
                    count += result.rated.size
                    adopted.add(Adopted(range, verdict, verdict.toApi(), this.sources[source]?.let { token -> this.judged[token] }, result))
                }
            }
            withdrawn
        }
        for (it in adopted) {
            this.settle(it.range, it.verdict, it.judgement, it.result.missing)
            this.note(JudgementRecordType.AUTOMATIC, it.result.rated, verdict = it.apiVerdict)
            this.note(JudgementRecordType.REMOVED, it.result.others - ignored.toSet())
        }
        this.note(JudgementRecordType.IGNORED, ignored)
        this.dequeue(ignored)
        count
    }

    /**
     * Returns the submissions that are in judgement, in the order of their arrival: those that wait for a verdict
     * (with the judge who is looking at them, if any) and, for [OVERVIEW_HOLD] afterwards, those that have received
     * their verdict.
     */
    override fun overview(): List<JudgementOverviewItem> = this.updateLock.write {
        this.checkTimeOuts()
        val now = System.currentTimeMillis()

        /* Who is looking at which answer set, and which answer sets are in the queue at all. */
        val holders = HashMap<AnswerSetId, Holder>()
        for ((token, element) in this.waiting) {
            val holder = this.holders[token] ?: continue
            (this.queuedItemRanges[element.second] ?: listOf(element.first)).forEach { holders[it] = holder }
        }
        val queued = HashSet<AnswerSetId>()
        this.queuedItemRanges.values.forEach { queued.addAll(it) }
        this.waiting.values.forEach { queued.add(it.first) }

        /* A submission that is neither in the queue nor has a verdict has left judgement in some other way. */
        val gone = this.tracked.values.filter { it.resolved == null && it.submission.answerSetId !in queued }.map { it.submission.answerSetId }
        this.note(JudgementRecordType.REMOVED, gone)

        this.tracked.values.filter { it.resolved?.let { time -> now - time <= OVERVIEW_HOLD } ?: true }.map { entry ->
            val holder = if (entry.resolved == null) holders[entry.submission.answerSetId] else null
            JudgementOverviewItem(entry.submission, entry.queued, holder?.let { it.name ?: "a judge" }, holder?.since, entry.verdict, entry.how, entry.by, entry.resolved)
        }
    }

    /**
     * Gives the verdict to the given [DbAnswerSet], unless one of the rules for repeated items and for the number of
     * submissions per member stands against it: in that case, the [DbAnswerSet] is ignored
     * ([DbVerdictStatus.UNDECIDABLE]). Requires an ongoing transaction.
     *
     * @param answerSet The [DbAnswerSet] to give the verdict to.
     * @param verdict The verdict.
     * @param withdrawn Collects the [AnswerSetId]s of the [DbAnswerSet]s that are ignored because of this: the given one, if a rule stands against the verdict, and others that are no longer to be judged because of the verdict.
     * @return True, if the [DbAnswerSet] has received the verdict.
     */
    private fun applyVerdict(answerSet: DbAnswerSet, verdict: DbVerdictStatus, withdrawn: MutableList<AnswerSetId>): Boolean {
        val limit = this.memberLimit
        if (limit != null && MemberLimitRule.counts(verdict) && !MemberLimitRule.counts(answerSet.status) && MemberLimitRule.reached(answerSet, limit)) {
            answerSet.status = DbVerdictStatus.UNDECIDABLE /* The member has reached the limit already. */
            withdrawn.add(answerSet.id)
            return false
        }
        if (this.ignoreRepeatedItems && verdict == DbVerdictStatus.CORRECT && RepeatedItemRule.hasCorrect(answerSet)) {
            answerSet.status = DbVerdictStatus.UNDECIDABLE /* The member has a correct submission for the item already. */
            withdrawn.add(answerSet.id)
            return false
        }
        answerSet.status = verdict
        withdrawn.addAll(this.applyRules(answerSet))
        return true
    }

    /**
     * Replaces the verdict of an earlier judgement: all [DbAnswerSet]s that received the earlier verdict and still
     * have it receive the new one, including later submissions of the same segment and those that took the verdict
     * over because they overlap.
     *
     * The rules are applied again for the new verdict, which can make them ignore submissions that wait for a
     * verdict. And they are undone where the earlier verdict was their reason: if a submission is no longer correct,
     * or no longer counts, the submissions of its member that a rule has ignored are looked at again and return to
     * judgement, unless a rule still ignores them (see [reconsider]).
     *
     * The caller must hold the write lock.
     *
     * @param token The token of the earlier judgement.
     * @param previous The earlier [Judgement].
     * @param verdict The new verdict.
     * @param judge The ID of the user who has judged; null if unknown.
     * @return The [AnswerSetId] that was presented to the judge.
     */
    private fun revise(token: String, previous: Judgement, verdict: ApiVerdictStatus, judge: String?): AnswerSetId {
        if (verdict == previous.verdict) {
            return previous.first
        }
        val revised = mutableListOf<AnswerSetId>()
        /* The answer sets that a rule has ignored because of the earlier verdict and that return to judgement. */
        val returned = mutableListOf<AnswerSetId>()
        /* The answer sets of the judgement that a rule ignores with the new verdict (see below). */
        val overruled = mutableListOf<AnswerSetId>()
        var event: JudgementEvent? = null
        val ignored = this.store.transactional {
            val users = mutableListOf<String>()
            val dbVerdict = verdict.toDb()
            val previousVerdict = previous.verdict.toDb()
            val withdrawn = mutableListOf<AnswerSetId>()
            previous.ranges.forEach { this.cache[it] = dbVerdict }
            val answerSets = LinkedHashMap<AnswerSetId, DbAnswerSet>()
            for (answerSetId in previous.answerSets) {
                DbAnswerSet.query(DbAnswerSet::id eq answerSetId).singleOrNull()?.let { answerSets[answerSetId] = it }
            }
            /*
             * Submissions of the same segment that arrived after the judgement have received its verdict right away, and
             * so have submissions that took the verdict over because they overlap with the judged segment; they follow it.
             */
            DbAnswerSet.query(DbAnswerSet::id eq previous.first).singleOrNull()?.task?.answerSets?.asSequence()?.forEach { other ->
                val answer = other.answers.firstOrNull()
                if (answer != null && other.status == previousVerdict && ItemRange(answer) in previous.ranges) {
                    answerSets.putIfAbsent(other.id, other)
                }
            }
            val changed = mutableListOf<DbAnswerSet>()
            /* The answer sets that do not receive the new verdict because a rule stands against it; they are ignored from now on. */
            val overruledNow = mutableListOf<DbAnswerSet>()
            for (answerSet in answerSets.values.sortedBy { it.submission.timestamp }) {
                if (answerSet.status != previousVerdict) {
                    continue /* Changed in the meantime, e.g., by an administrator. */
                }
                if (this.applyVerdict(answerSet, dbVerdict, withdrawn)) {
                    revised.add(answerSet.id)
                    users.add(answerSet.submission.user.username)
                    changed.add(answerSet)
                } else {
                    overruledNow.add(answerSet)
                    overruled.add(answerSet.id)
                }
            }
            /*
             * The earlier verdict may have been the reason for a rule to ignore other submissions of the same member:
             * a correct submission for the submissions of the member for the same item, a submission that counts for
             * all of them once the limit was reached. Where that reason is gone, they are looked at again.
             */
            val freesItem = this.ignoreRepeatedItems && previousVerdict == DbVerdictStatus.CORRECT && dbVerdict != DbVerdictStatus.CORRECT
            val freesPlace = this.memberLimit != null && MemberLimitRule.counts(previousVerdict) && !MemberLimitRule.counts(dbVerdict)
            val again = mutableListOf<DbAnswerSet>()
            if (freesItem || freesPlace) {
                again.addAll(changed)
            }
            /*
             * A submission that counted with the earlier verdict and is ignored with the new one (wrong before, and
             * now it would be the second correct one of its member for the item) does not count anymore either.
             */
            if (this.memberLimit != null && MemberLimitRule.counts(previousVerdict)) {
                again.addAll(overruledNow)
            }
            if (again.isNotEmpty()) {
                returned.addAll(this.reconsider(again, withdrawn))
            }
            event = JudgementEvent(eventCounter.incrementAndGet(), System.currentTimeMillis(), this.nameOf(judge), verdict, users.distinct(), 0, true)
            withdrawn
        }
        this.judged[token] = Judgement(previous.first, previous.range, verdict, revised.toList(), previous.ranges, previous.judge ?: judge, others = revised.count { it != previous.first })
        event?.let { this.remember(it) }
        this.note(JudgementRecordType.REVISED, revised, event?.judge, verdict)
        /*
         * An answer set that had the earlier verdict and is ignored with the new one is in the hands of the rule from
         * now on: it is shown as ignored, and it is looked at again when the reason for the rule is gone.
         */
        overruled.forEach { this.tracked[it]?.resolved = null }
        this.note(JudgementRecordType.IGNORED, ignored)
        this.ignoredByRule.addAll(overruled) /* Also if the overview does not show the answer set anymore. */
        this.dequeue(ignored)
        /* A submission that has returned to judgement and was ignored again right away (by a rule, for another reason) has not returned. */
        val back = returned.distinct().filter { it !in ignored }
        this.outcome = JudgementOutcome(revised.count { it != previous.first }, ignored.distinct().count { it != previous.first && it !in returned }, back.size)
        return previous.first
    }

    /**
     * Places the verdict of an administrator for a single answer set (see [JudgementValidator.overrideVerdict]).
     *
     * The answer sets of the same segment keep their verdicts, and so does the verdict that later submissions of
     * that segment receive: an administrator changes the verdict of one submission.
     */
    override fun overrideVerdict(answerSetId: AnswerSetId, verdict: ApiVerdictStatus, by: String?): JudgementOutcome? = synchronized(this.sequence) {
        this.updateLock.write {
            var found = false
            var changed = false
            var name: String? = null
            var user: String? = null
            val returned = mutableListOf<AnswerSetId>()
            val ignored = this.store.transactional {
                val withdrawn = mutableListOf<AnswerSetId>()
                val answerSet = DbAnswerSet.query(DbAnswerSet::id eq answerSetId).singleOrNull() ?: return@transactional withdrawn
                found = true
                val previous = answerSet.status
                val dbVerdict = verdict.toDb()
                if (previous == dbVerdict) return@transactional withdrawn
                changed = true
                name = this.nameOf(by)
                user = answerSet.submission.user.username
                answerSet.status = dbVerdict
                withdrawn.addAll(this.applyRules(answerSet))
                val freesItem = this.ignoreRepeatedItems && previous == DbVerdictStatus.CORRECT && dbVerdict != DbVerdictStatus.CORRECT
                val freesPlace = this.memberLimit != null && MemberLimitRule.counts(previous) && !MemberLimitRule.counts(dbVerdict)
                if (freesItem || freesPlace) {
                    returned.addAll(this.reconsider(listOf(answerSet), withdrawn))
                }
                withdrawn
            }
            if (!found) return@write JudgementOutcome.NONE
            if (changed) {
                /* If the answer set was waiting for a judge, it does not anymore. */
                this.dequeue(listOf(answerSetId))
                this.remember(JudgementEvent(eventCounter.incrementAndGet(), System.currentTimeMillis(), name, verdict, listOfNotNull(user), 0, true))
                this.note(JudgementRecordType.REVISED, listOf(answerSetId), name, verdict)
                this.note(JudgementRecordType.IGNORED, ignored)
                this.dequeue(ignored)
            }
            val back = returned.distinct().filter { it !in ignored }
            JudgementOutcome(0, ignored.distinct().count { it != answerSetId && it !in returned }, back.size)
        }
    }

    /**
     * Looks again at the submissions that a rule has ignored, after verdicts of their members have changed so that
     * they are no longer correct or no longer count: every such submission that no rule ignores anymore returns to
     * judgement, in the order of submission. It receives the verdict that is known for its segment, or joins the
     * queue for a judge.
     *
     * Requires an ongoing transaction; the caller must hold the write lock.
     *
     * @param changed The [DbAnswerSet]s whose verdicts have changed.
     * @param withdrawn Collects the [AnswerSetId]s of the answer sets that a rule ignores because of the verdicts that are given here.
     * @return The [AnswerSetId]s of the answer sets that have returned to judgement.
     */
    private fun reconsider(changed: List<DbAnswerSet>, withdrawn: MutableList<AnswerSetId>): List<AnswerSetId> {
        if (this.ignoredByRule.isEmpty()) return emptyList()
        val limit = this.memberLimit
        val task = changed.first().task
        val back = mutableListOf<AnswerSetId>()
        for ((teamId, userId) in changed.map { it.submission.team.id to it.submission.user.id }.distinct()) {
            val candidates = MemberLimitRule.ofMember(task, teamId, userId)
                .filter { it.status == DbVerdictStatus.UNDECIDABLE && it.id in this.ignoredByRule }
                .sortedBy { it.submission.timestamp }
                .toList()
            for (candidate in candidates) {
                if (candidate.status != DbVerdictStatus.UNDECIDABLE) continue
                if (this.ignoreRepeatedItems && RepeatedItemRule.hasCorrect(candidate)) continue /* Another correct submission for the item. */
                if (limit != null && MemberLimitRule.reached(candidate, limit)) continue        /* The limit is still reached. */
                val answer = candidate.answers.firstOrNull() ?: continue
                val range = ItemRange(answer)
                candidate.status = DbVerdictStatus.INDETERMINATE
                this.ignoredByRule.remove(candidate.id)
                this.arrived(this.describe(candidate))
                back.add(candidate.id)
                val known = this.cache[range] ?: this.inherit(range)
                if (known != null) {
                    /* The verdict for the segment is known; a rule may stand against it (then the submission is ignored again). */
                    if (this.applyVerdict(candidate, known, withdrawn)) {
                        this.note(JudgementRecordType.AUTOMATIC, listOf(candidate.id), verdict = known.toApi())
                    }
                } else if (range !in this.queuedItemRanges.keys) {
                    if (this.lifo) {
                        this.queue.offerFirst(candidate.id to range)
                    } else {
                        this.queue.offerLast(candidate.id to range)
                    }
                    this.queuedItemRanges[range] = mutableListOf(candidate.id)
                } else {
                    this.queuedItemRanges[range]!!.add(candidate.id)
                    this.holderOf(range)?.let { this.note(JudgementRecordType.TAKEN, listOf(candidate.id), it.name) }
                }
            }
        }
        return back
    }

    /**
     * Applies the rules that take effect when a [DbAnswerSet] has received its verdict:
     *
     * - [RepeatedItemRule]: once a member has a correct submission for a media item, the other submissions of that
     *   member for the item that are still waiting for a verdict are ignored.
     * - [MemberLimitRule]: once a member has reached the maximum number of submissions that count, all submissions of
     *   that member that are still waiting for a verdict are ignored.
     *
     * Ignored submissions are [DbVerdictStatus.UNDECIDABLE]. Requires an ongoing transaction.
     *
     * @param answerSet The [DbAnswerSet] that has received its verdict.
     * @return The [AnswerSetId]s of the [DbAnswerSet]s that are no longer to be judged (see [dequeue]).
     */
    private fun applyRules(answerSet: DbAnswerSet): List<AnswerSetId> {
        val withdrawn = mutableListOf<AnswerSetId>()
        val status = answerSet.status
        if (this.ignoreRepeatedItems && status == DbVerdictStatus.CORRECT) {
            withdrawn.addAll(RepeatedItemRule.ignoreOtherPending(answerSet))
        }
        val limit = this.memberLimit
        if (limit != null && MemberLimitRule.counts(status)) {
            withdrawn.addAll(MemberLimitRule.dropPendingIfReached(answerSet, limit))
        }
        return withdrawn
    }

    /**
     * Removes the given [AnswerSetId]s from the queue of this [BasicJudgementValidator], so that they are not presented
     * to a judge. An item range that is currently presented to a judge remains with that judge; the verdict is then
     * applied to the remaining answer sets for that item range.
     *
     * The caller must hold the write lock.
     *
     * @param answerSetIds The [AnswerSetId]s to remove.
     */
    private fun dequeue(answerSetIds: Collection<AnswerSetId>) {
        if (answerSetIds.isEmpty()) return
        val remove = answerSetIds.toSet()
        val presented = this.waiting.values.map { it.second }.toSet()
        val iterator = this.queuedItemRanges.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val range = entry.key
            val remaining = entry.value
            if (!remaining.removeAll(remove)) continue
            if (range in presented) continue
            val index = this.queue.indexOfFirst { it.second == range }
            if (remaining.isEmpty()) {
                iterator.remove()
                if (index >= 0) {
                    this.queue.removeAt(index)
                }
            } else if (index >= 0 && this.queue[index].first in remove) {
                this.queue[index] = remaining.first() to range
            }
        }
    }


    /**
     * Clears this [JudgementValidator] and all the associated queues and maps.
     */
    fun clear() = this.updateLock.write {
        this.waiting.clear()
        this.holders.clear()
        this.queue.clear()
        this.returned.clear()
    }

    /**
     *
     */
    private fun checkTimeOuts() = this.updateLock.write {
        val now = System.currentTimeMillis()
        val due = timeouts.filter { it.first <= now }
        due.forEach {
            val submission = waiting.remove(it.second)
            holders.remove(it.second)
            if (submission != null) {
                queue.offer(submission)
                this.returned.add(submission.second)
                this.note(JudgementRecordType.RETURNED, this.queuedItemRanges[submission.second] ?: listOf(submission.first))
            }
        }
        timeouts.removeAll(due)
    }
}
