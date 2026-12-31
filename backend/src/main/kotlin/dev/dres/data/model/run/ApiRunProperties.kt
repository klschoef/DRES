package dev.dres.data.model.run

import kotlinx.serialization.Serializable

/**
 *
 */
@Serializable
data class ApiRunProperties (
    val participantCanView: Boolean = true,
    val shuffleTasks: Boolean = false, //is only used for asynchronous runs
    val allowRepeatedTasks: Boolean = false,
    val limitSubmissionPreviews: Int = -1,
    /**
     * Whether participants get the hint (query) of a task while the task runs, so that their own viewer can display it.
     * This is the case unless it is switched off. If false, participants only get the hint of a task once the task is
     * over, i.e., they have to look at the main screen; meant for a competition, since whatever a viewer of a
     * participant can display, the participant can also request directly from the API.
     */
    val participantCanSeeHints: Boolean = true,
    /**
     * Automatic rating of submissions that wait for a judge: the overlap (in percent) with a judged segment of the
     * same video from which a waiting submission receives the verdict of that segment. The overlap is the part two
     * segments have in common as a share of the longer one. 100: only equal segments, which is the case unless
     * something else is set.
     *
     * The server always states the value. A request that leaves it out does not change it, so that a client that
     * does not know the setting (or has an outdated copy of the properties) cannot reset it by accident.
     */
    val judgementOverlap: Int? = null,
    /**
     * Whether the viewers show the winner animation when a task has ended: the best users (or teams) of the task and
     * how their scores developed in the course of the task. This is the case unless it is switched off.
     *
     * The server always states the value. A request that leaves it out does not change it (see [judgementOverlap]);
     * an evaluation that is created without it shows the animation.
     */
    val winnerAnimation: Boolean? = null,
    /**
     * Whether a user of this evaluation (a member of one of its teams) can be logged in once only. This is the case
     * unless it is switched off: when such a user logs in, the sessions of the earlier logins of that user are ended,
     * so that the most recent login is the one that counts, and a client that was logged in before has to log in
     * again (which in turn ends this one). Administrators are not affected, nor are judges and viewers, who are not
     * members of teams. Switched off, a user can be logged in from any number of clients at the same time.
     *
     * The server always states the value. A request that leaves it out does not change it (see [judgementOverlap]);
     * an evaluation that is created without it allows one login per user.
     */
    val singleLogin: Boolean? = null
) {
    companion object {
        /** The smallest overlap (in percent) that can be set for automatic rating. */
        const val MIN_JUDGEMENT_OVERLAP = 50
    }
}
