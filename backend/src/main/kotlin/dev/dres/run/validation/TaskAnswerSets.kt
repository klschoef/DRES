package dev.dres.run.validation

import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.TaskSubmissions
import dev.dres.data.model.submissions.DbAnswerSet
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.filter
import kotlinx.dnq.util.findById

/**
 * Finds the answer sets a team or a member of a team has submitted for a task.
 *
 * Every new submission is checked against them (duplicates, limits, repeated items), and so is every verdict. The
 * database cannot answer this question without going through the answer sets of all tasks of all evaluations, which
 * takes longer with every submission that is stored. For the tasks of a running interactive evaluation, the answer
 * sets are therefore taken from the submissions the task keeps in memory ([TaskSubmissions]), and each of them is
 * then looked up in the database directly, in the transaction of the caller: its verdict is as that transaction
 * sees it, including what the transaction has changed itself.
 *
 * What is found are the answer sets that have been committed. An answer set the transaction of the caller has
 * just created is not among them.
 *
 * All functions require an ongoing transaction.
 *
 * @version 1.0.0
 */
object TaskAnswerSets {

    /**
     * Returns the [DbAnswerSet]s the given team has submitted for the given [DbTask], in the order of submission.
     *
     * @param task The [DbTask].
     * @param teamId The ID of the team.
     */
    fun ofTeam(task: DbTask, teamId: String): Sequence<DbAnswerSet> {
        val known = TaskSubmissions.of(task.id)
        return if (known != null) {
            known.ofTeam(teamId).asSequence().mapNotNull { this.load(it.xdId) }
        } else {
            task.answerSets.filter { it.submission.team.id eq teamId }.asSequence()
        }
    }

    /**
     * Returns the [DbAnswerSet]s the given member of the given team has submitted for the given [DbTask], in the
     * order of submission.
     *
     * @param task The [DbTask].
     * @param teamId The ID of the team of the member.
     * @param userId The ID of the member.
     */
    fun ofMember(task: DbTask, teamId: String, userId: String): Sequence<DbAnswerSet> {
        val known = TaskSubmissions.of(task.id)
        return if (known != null) {
            known.ofMember(teamId, userId).asSequence().mapNotNull { this.load(it.xdId) }
        } else {
            /*
             * The database is only asked for the answer sets of the team, which belongs to this evaluation; the
             * member is picked from those here. Asking the database for the member as well makes it go through all
             * submissions that user has ever made, in all evaluations.
             */
            task.answerSets.filter { it.submission.team.id eq teamId }.asSequence().filter { it.submission.user.id == userId }
        }
    }

    /** Looks an answer set up by the ID of its entity; null if it does not exist (anymore). */
    private fun load(xdId: String): DbAnswerSet? = try {
        DbAnswerSet.findById(xdId).takeUnless { it.isRemoved }
    } catch (e: Exception) {
        null
    }
}
