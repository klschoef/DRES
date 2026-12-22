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
     * Meant for test runs. If false, participants only get the hint of a task once the task is over, i.e., they have to
     * look at the main screen during a competition. Whatever a viewer of a participant can display, the participant
     * can also request directly from the API, which is why this is off unless it is switched on.
     */
    val participantCanSeeHints: Boolean = false
)
