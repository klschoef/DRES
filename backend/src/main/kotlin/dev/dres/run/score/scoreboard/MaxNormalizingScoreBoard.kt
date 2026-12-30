package dev.dres.run.score.scoreboard

import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.team.TeamId
import dev.dres.data.model.run.interfaces.EvaluationRun
import dev.dres.data.model.template.TemplateId
import dev.dres.run.eventstream.EventStreamProcessor
import dev.dres.run.eventstream.ScoreUpdateEvent
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.max

/**
 * A [Scoreboard] that keeps track of the maximum score per [DbTaskTemplate] as identified by it [TemplateId].
 *
 * @author Luca Rossetto
 * @author Ralph Gasser
 * @version 2.0.0
 */
class MaxNormalizingScoreBoard(override val name: String, override val run: EvaluationRun, private val teamIds: List<TeamId>, private val taskFilter: (ApiTaskTemplate) -> Boolean, private val taskGroupName: String? = null, private val maxScoreNormalized: Double = 1000.0) : Scoreboard {

    /** A [ReentrantReadWriteLock] to synchronise access to this [MaxNormalizingScoreBoard]. */
    private val lock = ReentrantReadWriteLock()

    /** Tracks the score per [TeamId]. */
    @Volatile
    private var scores: Map<TeamId,Double> = emptyMap()

    /** Tracks the team score per [TeamId], i.e., the score of the group of teams a team belongs to. */
    @Volatile
    private var teamScores: Map<TeamId,Double> = emptyMap()

    /** Flag indicating, that this [MaxNormalizingScoreBoard] is dirty and needs re-calculation. */
    @Volatile
    override var dirty: Boolean = true
        private set

    /**
     * Returns all overall [Score]s tracked by this [MaxNormalizingScoreBoard].
     *
     * @return List of [Score] for this [MaxNormalizingScoreBoard].
     */
    override fun scores(): List<Score> {
        this.lock.read {
            this.bringUpToDate()
            val scores = this.scores
            return this.teamIds.map { Score(it, scores[it] ?: 0.0) }
        }
    }

    /**
     * Calculates the scores anew, if they are outdated. The caller must hold the read lock: whoever asks for scores
     * while they are being calculated waits for the result.
     */
    private fun bringUpToDate() {
        if (this.dirty) {
            this.lock.write {
                /* Many may have noticed at the same time that the scores are outdated; only the first one calculates them. */
                if (this.dirty) {
                    /*
                     * The flag is cleared before the scores of the tasks are read: a change that is reported while
                     * the scores are being calculated sets it again, and they are calculated anew with the next request.
                     */
                    this.dirty = false
                    try {
                        this.recalculate()
                    } catch (e: Throwable) {
                        this.dirty = true
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Retrieves and returns the score of the given [TeamId]
     *
     * @param teamId The [TeamId] to retrieve the score for.
     * @return The score for the given [TeamId].
     */
    override fun score(teamId: TeamId): Double {
        this.lock.read {
            this.bringUpToDate()
            return this.scores[teamId] ?: 0.0
        }
    }

    /**
     * Returns a summary of all current scores in this [MaxNormalizingScoreBoard]
     */
    override fun overview(): ScoreOverview = ScoreOverview(this.name, this.taskGroupName, this.scores())

    /**
     * Returns a summary of all current team scores in this [MaxNormalizingScoreBoard]: every team is assigned the
     * score of the group of teams it belongs to.
     */
    override fun teamOverview(): ScoreOverview {
        this.lock.read {
            this.bringUpToDate()
            val scores = this.teamScores
            return ScoreOverview(this.name, this.taskGroupName, this.teamIds.map { Score(it, scores[it] ?: 0.0) })
        }
    }

    /**
     * Invalidates the content held by this [MaxNormalizingScoreBoard]. Does not wait for a calculation that is in
     * progress: this is called whenever a submission or a verdict is stored, which must not be held up by somebody
     * who asks for scores.
     */
    override fun invalidate() {
        this.dirty = true
    }

    /**
     * Internal function; calculates the overall score per team.
     */
    private fun recalculate() {
        val scorers = this.run.taskRuns.filter { this.taskFilter(it.template) && (it.started != null) }.map { it.scorer }
        val scores = scorers.associate { scorer ->
            scorer.scoreable.taskId to scorer.scores().groupBy { s -> s.first }.mapValues {
                it.value.maxByOrNull { s -> s.third }?.third ?: 0.0
            }
        }

        val scoreSums = scores.values
            .flatMap {it.entries} //all team to score pairs independent of task
            .groupBy { it.key } //individual scores per team
            .mapValues {
                it.value.sumOf { i -> i.value }
            }

        if (scoreSums.isEmpty()) {
            /* No task of this scoreboard has been started yet. */
            this.scores = emptyMap()
            this.teamScores = emptyMap()
            return
        }
        val maxScore = max(1.0, scoreSums.values.maxOrNull() ?: 0.0)

        /* The team scores are summed up and normalised in the same way. */
        val teamScoreSums = scorers.flatMap { it.teamScoreMap().entries }.groupBy { it.key }.mapValues {
            it.value.sumOf { i -> i.value }
        }
        val maxTeamScore = max(1.0, teamScoreSums.values.maxOrNull() ?: 0.0)

        /* Update local score map. The caller holds the write lock and has cleared the flag. */
        this.scores = scoreSums.mapValues { it.value * maxScoreNormalized / maxScore }
        this.teamScores = teamScoreSums.mapValues { it.value * maxScoreNormalized / maxTeamScore }

        /* Emit event */
        EventStreamProcessor.event(ScoreUpdateEvent(this.run.id, this.name, this.scores))
    }
}