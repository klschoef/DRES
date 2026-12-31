package dev.dres.run.score

import dev.dres.data.model.submissions.Submission
import dev.dres.data.model.submissions.VerdictStatus
import dev.dres.data.model.template.team.TeamId
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Traces how the scores of a task developed in the course of the task.
 *
 * The submissions of the task are put in the order in which they arrived, and the scores are calculated for those
 * that had arrived by a moment of the task: with the scorer of the task, so that the trace follows whatever rules the
 * task is scored by, and with the verdicts the submissions have now, i.e., as if every submission had been judged the
 * moment it arrived. The last moment is the one at which all submissions had arrived; its scores are those of the task.
 *
 * Used for the winner animation the viewers show at the end of a task and, on request, while a task is running.
 *
 * @version 1.1.0
 */
object ScoreProgress {

    /**
     * The scores are calculated for at most this many moments of a task. With more submissions than that (at
     * different times), several of them in a row are taken in one step.
     */
    const val MAX_MOMENTS = 240

    /**
     * What a contestant had from a moment of a task on.
     *
     * @param time The moment, in milliseconds since the start of the task.
     * @param score The score of the contestant.
     * @param correct The number of correct submissions of the contestant so far.
     * @param wrong The number of wrong submissions of the contestant so far.
     */
    data class Step(val time: Long, val score: Double, val correct: Int, val wrong: Int)

    /**
     * A contestant of a task (a team, or a group of teams that is scored together) and how its score developed.
     *
     * @param id The [TeamId] of the team, or of the team that stands for its group.
     * @param rank The rank of the contestant in the task; contestants with the same score share a rank (1, 2, 2, 4).
     * @param score The score of the contestant in the task.
     * @param steps The changes of score and of the number of submissions, in the order of time. Before the first
     * step, the contestant had no submission and a score of zero.
     */
    data class Contestant(val id: TeamId, val rank: Int, val score: Double, val steps: List<Step>)

    /**
     * How the scores of a task developed.
     *
     * @param pending The number of submissions that have no verdict yet; while there are any, the trace is not final.
     * @param scored The number of contestants that have a score above zero.
     * @param contestants The best contestants, the best first; only contestants with a score above zero.
     */
    data class Trace(val pending: Int, val scored: Int, val contestants: List<Contestant>)

    /**
     * Traces how the scores of a task developed.
     *
     * @param submissions The submissions of the task, in any order.
     * @param contestants The [TeamId]s the scores are traced for: the teams of the task, or the teams that stand for
     * their groups. Contestants with the same score that reached it at the same time are listed in this order.
     * @param contestantOf Returns the contestant the submissions of a team count for (null: for none).
     * @param start The timestamp of the start of the task.
     * @param end The timestamp of the end of the task.
     * @param limit The number of contestants to return at most.
     * @param maxMoments The number of moments to calculate the scores for at most.
     * @param scores Calculates the scores of the contestants for the given submissions (those that had arrived by a
     * moment of the task, in the order of time), like the scorer of the task does for all of its submissions.
     * @return The [Trace]
     */
    fun trace(
        submissions: Collection<Submission>,
        contestants: List<TeamId>,
        contestantOf: (TeamId) -> TeamId?,
        start: Long,
        end: Long,
        limit: Int,
        maxMoments: Int = MAX_MOMENTS,
        scores: (List<Submission>) -> Map<TeamId, Double>
    ): Trace {
        val ordered = submissions.sortedBy { it.timestamp }
        val duration = max(0L, end - start)
        val tallies = LinkedHashMap<TeamId, Tally>()
        contestants.forEach { tallies.getOrPut(it) { Tally() } }

        var counted = 0
        for (length in moments(ordered, maxMoments)) {
            /* The submissions that are new at this moment. */
            while (counted < length) {
                val submission = ordered[counted++]
                val tally = contestantOf(submission.teamId)?.let { tallies[it] } ?: continue
                when (verdict(submission)) {
                    VerdictStatus.CORRECT -> tally.correct++
                    VerdictStatus.WRONG -> tally.wrong++
                    else -> { /* Neither counts for nor against the contestant. */ }
                }
            }
            val time = (ordered[length - 1].timestamp - start).coerceIn(0L, duration)
            val current = scores(ordered.subList(0, length))
            for ((id, tally) in tallies) {
                tally.record(time, sane(current[id]))
            }
        }

        /* The best first. Whoever has had the score for longer comes first among contestants with the same score. */
        val ranked = tallies.entries
            .filter { points(it.value.score) > 0 }
            .sortedWith(compareByDescending<Map.Entry<TeamId, Tally>> { points(it.value.score) }.thenBy { it.value.since })
        val ranks = ArrayList<Int>(ranked.size)
        ranked.forEachIndexed { index, entry ->
            ranks.add(if (index > 0 && points(ranked[index - 1].value.score) == points(entry.value.score)) ranks[index - 1] else index + 1)
        }

        return Trace(
            ordered.count { verdict(it) == VerdictStatus.INDETERMINATE },
            ranked.size,
            ranked.take(max(0, limit)).mapIndexed { index, (id, tally) -> Contestant(id, ranks[index], tally.score, tally.steps.toList()) }
        )
    }

    /**
     * Returns where the contestants of a task stand with the given scores, without how they got there: what [trace]
     * returns without the steps. Much less work than a trace, and enough to tell whether there is anybody to list;
     * used while a task is running, when the scores are at hand anyway.
     *
     * @param submissions The submissions of the task, in any order.
     * @param contestants The [TeamId]s that are ranked. Contestants with the same score are listed in this order
     * (a trace lists the one first that has had the score for longer).
     * @param scores The scores of the contestants.
     * @param limit The number of contestants to return at most.
     * @return The [Trace]; its contestants have no steps.
     */
    fun standings(submissions: Collection<Submission>, contestants: List<TeamId>, scores: Map<TeamId, Double>, limit: Int): Trace {
        val ranked = contestants.distinct()
            .map { it to sane(scores[it]) }
            .filter { points(it.second) > 0 }
            .sortedByDescending { points(it.second) }
        val ranks = ArrayList<Int>(ranked.size)
        ranked.forEachIndexed { index, entry ->
            ranks.add(if (index > 0 && points(ranked[index - 1].second) == points(entry.second)) ranks[index - 1] else index + 1)
        }
        return Trace(
            submissions.count { verdict(it) == VerdictStatus.INDETERMINATE },
            ranked.size,
            ranked.take(max(0, limit)).mapIndexed { index, (id, score) -> Contestant(id, ranks[index], score, emptyList()) }
        )
    }

    /**
     * Returns the moments of a task the scores are calculated for, as the number of submissions that had arrived by
     * each of them: the moments at which submissions arrived, or, with more than [max] of those, [max] of them at
     * even distances. The last moment is always the one at which all submissions had arrived.
     *
     * @param ordered The submissions of the task in the order of time.
     * @param max The number of moments to return at most.
     * @return The numbers of submissions, in ascending order. Empty without submissions.
     */
    internal fun moments(ordered: List<Submission>, max: Int): List<Int> {
        val size = ordered.size
        /* Submissions that arrived at the same time belong to the same moment. */
        val all = (1..size).filter { it == size || ordered[it - 1].timestamp != ordered[it].timestamp }
        if (max < 1 || all.size <= max) {
            return all
        }
        return (1..max).map { all[(it.toLong() * all.size / max).toInt() - 1] }
    }

    /**
     * The verdict of a submission as a whole: correct, if any of its answers is; otherwise wrong, if any of its answers
     * is; otherwise not judged yet, if any of its answers is not; otherwise undecidable.
     */
    internal fun verdict(submission: Submission): VerdictStatus {
        val statuses = submission.answerSets().map { it.status() }.toSet()
        return when {
            VerdictStatus.CORRECT in statuses -> VerdictStatus.CORRECT
            VerdictStatus.WRONG in statuses -> VerdictStatus.WRONG
            VerdictStatus.INDETERMINATE in statuses -> VerdictStatus.INDETERMINATE
            else -> VerdictStatus.UNDECIDABLE
        }
    }

    /** The score as it is displayed, i.e., in whole points: what contestants are ranked by. */
    private fun points(score: Double): Long = score.roundToLong()

    /** A score that can be displayed: zero instead of nothing, of a negative number and of what is not a number. */
    private fun sane(score: Double?): Double = if (score == null || !score.isFinite() || score < 0.0) 0.0 else score

    /** What is known about a contestant while the task is traced. */
    private class Tally {
        var correct = 0
        var wrong = 0
        var score = 0.0

        /** The moment since which the contestant has had its score. */
        var since = 0L
        val steps = ArrayList<Step>()

        /** Records what the contestant has at the given moment, if it differs from what it had before. */
        fun record(time: Long, score: Double) {
            val last = this.steps.lastOrNull()
            if (score != this.score) {
                this.score = score
                this.since = time
            }
            if (last == null && score == 0.0 && this.correct == 0 && this.wrong == 0) {
                return /* Nothing yet. */
            }
            if (last != null && last.score == score && last.correct == this.correct && last.wrong == this.wrong) {
                return /* Nothing new. */
            }
            val step = Step(time, score, this.correct, this.wrong)
            if (last != null && last.time == time) {
                this.steps[this.steps.size - 1] = step /* Two moments that are displayed as one. */
            } else {
                this.steps.add(step)
            }
        }
    }
}
