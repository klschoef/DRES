package dev.dres.run.validation.judged

import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.submissions.Answer
import dev.dres.data.model.submissions.AnswerType
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerType

/**
 * Helper class to store submission information independent of source.
 *
 * @author Luca Rossetto
 * @version 2.0.0
 */
data class ItemRange(val element: String, val start: Long, val end: Long) {
    constructor(item: DbMediaItem): this(item.id, 0, 0)
    constructor(item: DbMediaItem, start: Long, end: Long): this(item.id, start, end)
    constructor(answer: Answer): this(when (answer.type()){
            AnswerType.ITEM,
            AnswerType.TEMPORAL -> answer.item!!.mediaItemId
            AnswerType.TEXT  -> answer.text!!
        }, answer.start ?: 0, answer.end ?: 0)

    /** The length of this [ItemRange]; zero for a point in time, an image or a text. */
    val length: Long
        get() = this.end - this.start

    /**
     * Determines how much this [ItemRange] and another one overlap: the part both have in common as a share of the
     * longer of the two. A value of 0.9 hence means that each of the two lies to at least 90 % within the other.
     *
     * @param other The [ItemRange] to compare to.
     * @return A value between 0.0 (nothing in common, or not the same item) and 1.0 (equal). Ranges without a length only overlap if they are equal.
     */
    fun overlap(other: ItemRange): Double {
        if (this == other) return 1.0
        if (this.element != other.element || this.length <= 0L || other.length <= 0L) return 0.0
        val common = minOf(this.end, other.end) - maxOf(this.start, other.start)
        return if (common <= 0L) 0.0 else common.toDouble() / maxOf(this.length, other.length).toDouble()
    }
}
