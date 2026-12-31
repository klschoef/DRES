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
     * The number of logins a user of this evaluation (a member of one of its teams) can have at the same time: 1 to
     * [MAX_LOGINS_PER_USER], or [UNLIMITED_LOGINS] (0) for any number. When such a user logs in and has more logins
     * than that, the sessions of the earliest ones are ended, so that the most recent logins are the ones that count;
     * a client that was logged in before has to log in again (which in turn ends another one). Administrators are not
     * affected, nor are judges and viewers, who are not members of teams.
     *
     * The server always states the value. A request that leaves it out does not change it (see [judgementOverlap]);
     * an evaluation that is created without it allows one login per user.
     */
    val loginsPerUser: Int? = null
) {
    companion object {
        /** The value of [loginsPerUser] that stands for any number of logins. */
        const val UNLIMITED_LOGINS = 0

        /** The largest number of logins per user that can be set (apart from any number). */
        const val MAX_LOGINS_PER_USER = 99

        /** True, if the given value can be set as [loginsPerUser]. */
        fun validLogins(value: Int?): Boolean = value == null || value in UNLIMITED_LOGINS..MAX_LOGINS_PER_USER

        /** The given [loginsPerUser] as it is stored with an evaluation: any number of logins is -1, since 0 is what an evaluation has that was never set. */
        fun storedLogins(value: Int): Int = if (value <= UNLIMITED_LOGINS) -1 else value.coerceAtMost(MAX_LOGINS_PER_USER)

        /** The smallest overlap (in percent) that can be set for automatic rating. */
        const val MIN_JUDGEMENT_OVERLAP = 50
    }
}
