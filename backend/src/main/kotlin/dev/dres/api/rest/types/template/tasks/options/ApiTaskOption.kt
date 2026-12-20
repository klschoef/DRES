package dev.dres.api.rest.types.template.tasks.options

import dev.dres.data.model.template.task.options.DbTaskOption

/**
 * A RESTful API representation of [DbTaskOption].
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
enum class ApiTaskOption {
    HIDDEN_RESULTS, MAP_TO_SEGMENT, PROLONG_ON_SUBMISSION, IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER;

    /**
     * Converts this [ApiTaskOption] to a [DbTaskOption] representation. Requires an ongoing transaction.
     *
     * @return [DbTaskOption]
     */
    fun toDb(): DbTaskOption = when(this) {
        HIDDEN_RESULTS -> DbTaskOption.HIDDEN_RESULTS
        MAP_TO_SEGMENT -> DbTaskOption.MAP_TO_SEGMENT
        PROLONG_ON_SUBMISSION -> DbTaskOption.PROLONG_ON_SUBMISSION
        IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER -> DbTaskOption.IGNORE_ITEM_AFTER_CORRECT_PER_MEMBER
    }
}
