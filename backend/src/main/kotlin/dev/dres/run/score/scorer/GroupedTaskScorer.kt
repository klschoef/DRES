package dev.dres.run.score.scorer

import dev.dres.data.model.submissions.AnswerSet
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.Submission
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.score.Scoreable
import dev.dres.run.score.TeamGrouping
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.mapDistinct

/**
 * A [TaskScorer] that scores groups of teams (see [TeamGrouping]) as if each group were a single team: the submissions
 * of all teams of a group are scored together by the wrapped scorer. Every team is assigned the score of its group.
 *
 * @param scorer The scorer used to score the groups. Its [Scoreable] must be the one returned by [groupScoreable].
 * @param representatives Map of [TeamId] to the [TeamId] that represents its group (see [TeamGrouping.representatives]).
 * @param store The [TransientEntityStore] to read the submissions from. Nullable for unit tests.
 *
 * @version 1.0.0
 */
class GroupedTaskScorer(
    private val scorer: AbstractTaskScorer,
    private val representatives: Map<TeamId, TeamId>,
    private val store: TransientEntityStore?
) : TaskScorer {

    companion object {
        /**
         * Returns a [Scoreable] for the given [Scoreable], the teams of which are the representatives of the groups.
         *
         * @param scoreable The [Scoreable] of the task.
         * @param representatives Map of [TeamId] to the [TeamId] that represents its group.
         */
        fun groupScoreable(scoreable: Scoreable, representatives: Map<TeamId, TeamId>): Scoreable
            = GroupScoreable(scoreable, representatives.values.distinct())
    }

    /** The [Scoreable] of the wrapped scorer. */
    override val scoreable: Scoreable
        get() = this.scorer.scoreable

    /**
     * Returns a map of [TeamId] to the score of the group the team belongs to.
     */
    override fun scoreMap(): Map<TeamId, Double> = this.store!!.transactional(true) {
        val sequence = DbAnswerSet.filter { (it.task.id eq this@GroupedTaskScorer.scoreable.taskId) }.mapDistinct { it.submission }.asSequence()
        this.calculateScores(sequence)
    }

    /**
     * Computes the scores of the groups based on a [Sequence] of [Submission]s.
     *
     * @param submissions A [Sequence] of [Submission]s to obtain scores for.
     * @return A [Map] of [TeamId] to the score of the group the team belongs to.
     */
    fun calculateScores(submissions: Sequence<Submission>): Map<TeamId, Double> {
        val groupScores = this.scorer.calculateScores(submissions.map { GroupSubmission(it, this.representatives[it.teamId] ?: it.teamId) })
        return this.representatives.mapValues { groupScores[it.value] ?: 0.0 }
    }

    /** A [Scoreable] with the representatives of the groups as teams. */
    private class GroupScoreable(private val inner: Scoreable, override val teams: List<TeamId>) : Scoreable by inner

    /** A [Submission] that is attributed to the representative of the group of its team. */
    private class GroupSubmission(private val inner: Submission, override val teamId: TeamId) : Submission by inner {
        override fun answerSets(): Sequence<AnswerSet> = this.inner.answerSets().map { GroupAnswerSet(it, this) }
    }

    /** An [AnswerSet] that refers to its [GroupSubmission]. */
    private class GroupAnswerSet(private val inner: AnswerSet, override val submission: Submission) : AnswerSet by inner
}
