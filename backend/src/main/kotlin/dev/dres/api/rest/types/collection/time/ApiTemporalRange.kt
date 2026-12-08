package dev.dres.api.rest.types.collection.time

import dev.dres.data.model.media.time.TemporalRange
import kotlinx.serialization.Serializable

/**
 * RESTful API representation of a [TemporalRange].
 *
 * @version 1.0.0
 * @author Ralph Gasser
 */
@Serializable
data class ApiTemporalRange(val start: ApiTemporalPoint, val end: ApiTemporalPoint) {
    constructor(range: TemporalRange) : this(ApiTemporalPoint.fromTemporalPoint(range.start), ApiTemporalPoint.fromTemporalPoint(range.end))
    fun toTemporalRange(fps: Float): TemporalRange = TemporalRange(start.toTemporalPoint(fps), end.toTemporalPoint(fps))

    /**
     * Returns true, if this range ends before it starts. Only ranges given in milliseconds (or seconds) are checked;
     * for other units, the frame rate of the media item would be required.
     */
    fun endsBeforeStart(): Boolean {
        val units = setOf(ApiTemporalUnit.MILLISECONDS, ApiTemporalUnit.SECONDS)
        if (this.start.unit !in units || this.end.unit !in units) return false
        return try {
            this.start.toTemporalPoint(0.0f).toMilliseconds() > this.end.toTemporalPoint(0.0f).toMilliseconds()
        } catch (e: NumberFormatException) {
            false
        }
    }

    companion object {
        /**
         * Creates an [ApiTemporalRange] from start and end in milliseconds, as stored in the database.
         *
         * Unlike [TemporalRange], this does not require start to lie before end: stored values are reproduced as they
         * are, so that a template with an invalid range can still be opened, exported and corrected.
         */
        fun ofMilliseconds(startMs: Long, endMs: Long) = ApiTemporalRange(
            ApiTemporalPoint(startMs.toString(), ApiTemporalUnit.MILLISECONDS),
            ApiTemporalPoint(endMs.toString(), ApiTemporalUnit.MILLISECONDS)
        )

        /**
         * Checks that a range given in milliseconds does not end before it starts.
         *
         * @param startMs Start of the range in milliseconds, or null if there is no range.
         * @param endMs End of the range in milliseconds, or null if there is no range.
         * @param what Description of the range used in the error message, e.g., "target of task 'A'".
         * @throws IllegalArgumentException If the range ends before it starts.
         */
        fun requireOrdered(startMs: Long?, endMs: Long?, what: String) {
            if (startMs != null && endMs != null) {
                require(startMs <= endMs) {
                    "The time range of the $what ends before it starts (start: $startMs ms, end: $endMs ms)."
                }
            }
        }
    }
}