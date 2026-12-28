package dev.dres.api.rest.util

/**
 * The part of a file that a request asks for with a `Range` header (RFC 9110, section 14), with both positions
 * inclusive.
 *
 * @version 1.0.0
 */
data class ByteRange(val from: Long, val to: Long) {

    /** The number of bytes in this [ByteRange]. */
    val length: Long
        get() = this.to - this.from + 1

    /** Signals a `Range` header that asks for a part that lies outside of the file (HTTP status 416). */
    class UnsatisfiableException(val size: Long) : Exception("The requested range is outside of the file ($size bytes).")

    companion object {

        /** A single range of bytes: "bytes=FROM-TO", "bytes=FROM-" or "bytes=-LAST". */
        private val SINGLE_RANGE = Regex("^\\s*bytes\\s*=\\s*(\\d*)\\s*-\\s*(\\d*)\\s*$", RegexOption.IGNORE_CASE)

        /**
         * Resolves the value of a `Range` header for a file of the given size.
         *
         * A header that is not a single, well-formed range of bytes is ignored, as the RFC allows: the whole file is
         * then sent. An end position beyond the end of the file is cut off.
         *
         * @param header The value of the `Range` header; null if the request has none.
         * @param size The size of the file in bytes.
         * @return The [ByteRange] to send, or null if the whole file is to be sent.
         * @throws UnsatisfiableException If the range starts beyond the end of the file or contains no bytes.
         */
        fun resolve(header: String?, size: Long): ByteRange? {
            if (header == null) return null
            val match = SINGLE_RANGE.matchEntire(header) ?: return null
            val first = match.groupValues[1]
            val last = match.groupValues[2]
            if (first.isEmpty()) {
                /* "bytes=-N": the last N bytes of the file. */
                if (last.isEmpty()) return null
                val count = last.toLongOrNull() ?: Long.MAX_VALUE
                if (count == 0L || size == 0L) throw UnsatisfiableException(size)
                return ByteRange(maxOf(0L, size - count), size - 1)
            }
            val from = first.toLongOrNull() ?: throw UnsatisfiableException(size)
            val to = if (last.isEmpty()) {
                size - 1
            } else {
                val requested = last.toLongOrNull() ?: Long.MAX_VALUE
                if (requested < from) return null /* Not a valid range: the header is ignored. */
                minOf(requested, size - 1)
            }
            if (from >= size) throw UnsatisfiableException(size)
            return ByteRange(from, to)
        }
    }
}
