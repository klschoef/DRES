package dev.dres.run.validation.judged

import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.data.model.submissions.*
import dev.dres.run.audit.AuditLogger
import dev.dres.run.exceptions.JudgementTimeoutException
import dev.dres.run.validation.MemberLimitRule
import dev.dres.run.validation.RepeatedItemRule
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.run.validation.interfaces.AnswerSetValidator
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.*
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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
) : AnswerSetValidator, JudgementValidator {

    companion object {
        private val counter = AtomicInteger()
        private const val judgementTimeout = 60_000 //ms until a request is re-scheduled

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

    /** Internal map of known [ItemRange]s to associated [DbVerdictStatus]. */
    private val cache: MutableMap<ItemRange, DbVerdictStatus> = ConcurrentHashMap()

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
        knownCorrectRanges.forEach { this.cache[it] = DbVerdictStatus.CORRECT }
        knownWrongRanges.forEach { this.cache[it] = DbVerdictStatus.WRONG }
    }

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
    override fun validate(answerSet: DbAnswerSet) {
        this.store.transactional {
            //only validate submissions which are not already validated
            if (answerSet.status != DbVerdictStatus.INDETERMINATE) {
                return@transactional
            }

            //check cache first — ConcurrentHashMap, safe without lock
            val itemRange = ItemRange(answerSet.answers.first()) //TODO reason about semantics
            val cachedStatus = this.cache[itemRange]
            if (cachedStatus != null) {
                answerSet.status = cachedStatus
                /* A verdict that is known right away can also be the one a rule waits for (see applyRules). */
                val withdrawn = this.applyRules(answerSet)
                if (withdrawn.isNotEmpty()) {
                    this.updateLock.write { this.dequeue(withdrawn) }
                }
                return@transactional
            }

            // Everything below mutates queue/queuedItemRanges — needs write lock
            this.updateLock.write {
                if (itemRange !in this.queuedItemRanges.keys) {
                    if (this.lifo) {
                        this.queue.offerFirst(answerSet.id to itemRange)
                    } else {
                        this.queue.offerLast(answerSet.id to itemRange)
                    }
                    this.queuedItemRanges[itemRange] = mutableListOf(answerSet.id)
                } else {
                    this.queuedItemRanges[itemRange]!!.add(answerSet.id)
                }
            }
        }
    }

    /**
     * Retrieves and returns the next element that requires a verdict from this [JudgementValidator]'s internal queue.
     *
     * If such an element exists, then the [ApiAnswerSet] is returned alongside a unique token, that can be used to update
     * the [ApiAnswerSet]'s [VerdictStatus].
     *
     * @return [Pair] containing a string token and the [ApiAnswerSet] that should be judged. Can be null!
     */
    override fun next(): Pair<String, ApiAnswerSet>? = this.updateLock.write {
        checkTimeOuts()
        var polled = this.queue.poll() ?: return@write null
        /* Skip entries all answer sets of which have been withdrawn from judgement in the meantime (see dequeue()). */
        while (this.queuedItemRanges[polled.second]?.isEmpty() == true) {
            this.queuedItemRanges.remove(polled.second)
            polled = this.queue.poll() ?: return@write null
        }
        val next = polled
        return@write this.store.transactional(true) {
            val answerSet = DbAnswerSet.query(DbAnswerSet::id eq next.first).singleOrNull() ?: return@transactional null
            val token = UUID.randomUUID().toString()
            this.waiting[token] = next
            this.timeouts.add((System.currentTimeMillis() + judgementTimeout) to token)
            AuditLogger.prepareJudgement(answerSet.toApi(), this, token)
            token to answerSet.toApi()
        }
    }

    /**
     * Places a verdict for the [Submission] identified by the given token.
     *
     * @param token The token used to identify the [Submission].
     * @param verdict The verdict of the judge.
     */
    override fun judge(token: String, verdict: ApiVerdictStatus) {
        this.updateLock.write {
            this.judgeInternal(token, verdict)
        }
    }

    /**
     * Internal implementation for re-use of the judgement logic for re-use.
     *
     * @param token The token used to identify the [DbSubmission].
     * @param verdict The verdict of the judge.
     */
    protected fun judgeInternal(token: String, verdict: ApiVerdictStatus): AnswerSetId = this.updateLock.write {
        val next = this.waiting.remove(token)
            ?: throw JudgementTimeoutException("This JudgementValidator does not contain a submission for the token '$token'.") //submission with token not found TODO: this should be logged

        /* Remove from queue set. */
        val otherSubmissions = this.queuedItemRanges.remove(next.second) ?: emptyList()
        val ignored = this.store.transactional {
            val dbVerdict = verdict.toDb()
            val rules = this.ignoreRepeatedItems || this.memberLimit != null
            val withdrawn = mutableListOf<AnswerSetId>()
            val unjudged = mutableListOf<DbAnswerSet>()
            for ((i, answerSetId) in (otherSubmissions + next.first).distinct().withIndex()) {
                val answerSet = DbAnswerSet.query(DbAnswerSet::id eq answerSetId).singleOrNull()
                if (answerSet != null) {
                    if (i == 0) {
                        this.cache[ItemRange(answerSet.answers.first())] = dbVerdict //TODO reason about semantics
                    }
                    if (!rules) {
                        answerSet.status = dbVerdict
                    } else if (answerSet.status == DbVerdictStatus.INDETERMINATE) {
                        /* With the rules below, an answer set that has been withdrawn from judgement in the meantime keeps its status. */
                        unjudged.add(answerSet)
                    }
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
                val limit = this.memberLimit
                if (limit != null && MemberLimitRule.counts(dbVerdict) && MemberLimitRule.reached(answerSet, limit)) {
                    answerSet.status = DbVerdictStatus.UNDECIDABLE /* The member has reached the limit already. */
                    continue
                }
                if (this.ignoreRepeatedItems && dbVerdict == DbVerdictStatus.CORRECT && RepeatedItemRule.hasCorrect(answerSet)) {
                    answerSet.status = DbVerdictStatus.UNDECIDABLE /* The member has a correct submission for the item already. */
                    continue
                }
                answerSet.status = dbVerdict
                withdrawn.addAll(this.applyRules(answerSet))
            }
            withdrawn
        }
        this.dequeue(ignored)
        next.first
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
        this.queue.clear()
    }

    /**
     *
     */
    private fun checkTimeOuts() = this.updateLock.write {
        val now = System.currentTimeMillis()
        val due = timeouts.filter { it.first <= now }
        due.forEach {
            val submission = waiting.remove(it.second)
            if (submission != null) {
                queue.offer(submission)
            }
        }
        timeouts.removeAll(due)
    }
}
