package dev.dres.data.model.run

import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.EvaluationRun
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.run.interfaces.Run
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.util.findById

/**
 * An abstract [Run] implementation that can be used by different subtypes.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
abstract class AbstractEvaluation(protected val store: TransientEntityStore, evaluation: DbEvaluation): EvaluationRun {

    /** The internal [xdId] of this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is kept in memory.
     */
    private val xdId = this.store.transactional (true) { evaluation.xdId }

    /** The [EvaluationId] of this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is kept in memory.
     */
    override val id: EvaluationId = this.store.transactional (true) { evaluation.id }

    /**
     * A lock for everything that decides on submissions of this [AbstractEvaluation] by looking at the submissions
     * that are there: the processing of a new submission (filters such as limits, rules, validation) and the
     * verdicts that are given in judgement, with the rules that follow from them.
     *
     * Each of these reads the stored submissions and writes within a transaction of its own. Two of them at the
     * same time would not see each other's changes and could, between them, break a rule (e.g., two correct
     * submissions of a member for the same item, where the second one is to be ignored). They take turns instead.
     */
    val submissionLock = Any()

    /** The name of this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is kept in memory. *
     */
    override val name: String = this.store.transactional (true) {  evaluation.name }

    /** The [DbEvaluationTemplate] used by this [AbstractEvaluation].
     *
     * Since this cannot change during the lifetime of an evaluation, it is stored in memory.
     */
    override val template: ApiEvaluationTemplate = this.store.transactional (true) { evaluation.template.toApi() }

    /**
     * Accessor for the [DbEvaluation] underpinning this [AbstractEvaluation]
     */
    internal val dbEvaluation: DbEvaluation
        get() = DbEvaluation.findById(this.xdId)

    /** Timestamp of when this [AbstractEvaluation] was started. */
    override var started: Long?
        get() = this.store.transactional (true) { this.dbEvaluation.started }
        protected set(value) {
            this.dbEvaluation.started = value
        }

    /** Timestamp of when this [AbstractEvaluation] was ended. */
    override var ended: Long?
        get() = this.store.transactional (true) { this.dbEvaluation.ended }
        protected set(value) {
            this.dbEvaluation.ended = value
        }

    /** Flag indicating that participants can also use the viewer for this [DbEvaluation]. */
    override var participantCanView: Boolean
        get() = this.store.transactional (true) { this.dbEvaluation.participantCanView }
        internal set(value) { this.dbEvaluation.participantCanView = value}


    /** Flag indicating that participants get the hints of tasks while the tasks run (see ApiRunProperties); true unless switched off. */
    var participantCanSeeHints: Boolean
        get() = this.store.transactional (true) { !this.dbEvaluation.hideHintsFromParticipants }
        internal set(value) { this.dbEvaluation.hideHintsFromParticipants = !value }

    /**
     * The overlap (in percent) from which a submission that waits for a judge receives the verdict of a judged
     * submission automatically (see ApiRunProperties); 100 means that only equal segments do.
     */
    var judgementOverlap: Int
        get() = this.store.transactional (true) { (this.dbEvaluation.judgementOverlap ?: 100).coerceIn(ApiRunProperties.MIN_JUDGEMENT_OVERLAP, 100) }
        internal set(value) { this.dbEvaluation.judgementOverlap = value.coerceIn(ApiRunProperties.MIN_JUDGEMENT_OVERLAP, 100) }

    /** Flag indicating that the viewers show the winner animation at the end of a task (see ApiRunProperties); true unless switched off. */
    var winnerAnimation: Boolean
        get() = this.store.transactional (true) { !this.dbEvaluation.hideWinnerAnimation }
        internal set(value) { this.dbEvaluation.hideWinnerAnimation = !value }


    /**
     * The number of logins a user of this evaluation can have at the same time; 0 for any number (see
     * ApiRunProperties.loginsPerUser). One login, unless set otherwise.
     */
    var loginsPerUser: Int
        get() = this.store.transactional (true) {
            val stored = this.dbEvaluation.maxLoginsPerUser
            when {
                stored > 0 -> stored
                stored < 0 -> ApiRunProperties.UNLIMITED_LOGINS
                this.dbEvaluation.allowMultipleLogins -> ApiRunProperties.UNLIMITED_LOGINS /* Set with the switch of the version before. */
                else -> 1
            }
        }
        internal set(value) { this.dbEvaluation.maxLoginsPerUser = ApiRunProperties.storedLogins(value) }

    /** Flag indicating that tasks can be repeated.*/
    override var allowRepeatedTasks: Boolean
        get() = this.store.transactional (true) { this.dbEvaluation.allowRepeatedTasks }
        internal set(value) { this.dbEvaluation.allowRepeatedTasks = value}


    /** A fixed limit on submission previews. */
    override var limitSubmissionPreviews: Int
        get() = this.store.transactional (true) { this.dbEvaluation.limitSubmissionPreviews }
        internal set(value) {this.dbEvaluation.limitSubmissionPreviews = value}


    /**
     * Starts this [AbstractEvaluation].
     */
    override fun start() {
        if (this.hasStarted) {
            throw IllegalStateException("Run has already been started.")
        }
        this.store.transactional {
            this.started = System.currentTimeMillis()
        }
    }

    /**
     * Ends this [AbstractEvaluation].
     */
    override fun end() {
        this.store.transactional {
            if (!this.isRunning) {
                this.started = System.currentTimeMillis()
            }
            this.ended = System.currentTimeMillis()
        }
    }

    /**
     * Re-activates this [AbstractEvaluation]
     */
    override fun reactivate() {
        this.store.transactional {
            if (this.ended == null) {
                throw IllegalStateException("Run has not yet ended.")
            }
            this.ended = null
        }
    }
}