package dres.api

import dev.dres.api.rest.util.ByteRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * Tests for [ByteRange], which resolves the `Range` header of requests for media files.
 */
class ByteRangeTest {

    @Test
    fun `no header means the whole file`() {
        assertNull(ByteRange.resolve(null, 1000))
    }

    @Test
    fun `an open range reaches to the end of the file`() {
        val range = ByteRange.resolve("bytes=0-", 1000)
        assertEquals(ByteRange(0, 999), range)
        assertEquals(1000L, range!!.length)
        assertEquals(ByteRange(400, 999), ByteRange.resolve("bytes=400-", 1000))
        assertEquals(ByteRange(999, 999), ByteRange.resolve("bytes=999-", 1000))
    }

    @Test
    fun `a closed range is taken as it is and cut off at the end of the file`() {
        assertEquals(ByteRange(0, 1), ByteRange.resolve("bytes=0-1", 1000))
        assertEquals(ByteRange(100, 199), ByteRange.resolve("bytes=100-199", 1000))
        assertEquals(ByteRange(900, 999), ByteRange.resolve("bytes=900-5000", 1000))
        assertEquals(ByteRange(900, 999), ByteRange.resolve("bytes=900-99999999999999999999999", 1000))
        assertEquals(100L, ByteRange.resolve(" Bytes = 100 - 199 ", 1000)!!.length)
    }

    @Test
    fun `a suffix range is the end of the file`() {
        assertEquals(ByteRange(900, 999), ByteRange.resolve("bytes=-100", 1000))
        assertEquals(ByteRange(0, 999), ByteRange.resolve("bytes=-5000", 1000))
    }

    @Test
    fun `files of more than 2 GB are handled`() {
        val size = 5_000_000_000L
        assertEquals(ByteRange(4_000_000_000L, size - 1), ByteRange.resolve("bytes=4000000000-", size))
        assertEquals(1_000_000_000L, ByteRange.resolve("bytes=4000000000-", size)!!.length)
    }

    @Test
    fun `a range outside of the file cannot be satisfied`() {
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=1000-", 1000) }
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=999999999999-", 1000) }
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=99999999999999999999999-", 1000) }
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=2000-3000", 1000) }
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=-0", 1000) }
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=0-", 0) }
        assertThrows(ByteRange.UnsatisfiableException::class.java) { ByteRange.resolve("bytes=-10", 0) }
    }

    @Test
    fun `a header that is not a single range of bytes is ignored`() {
        assertNull(ByteRange.resolve("bytes=0-10,20-30", 1000))
        assertNull(ByteRange.resolve("items=0-10", 1000))
        assertNull(ByteRange.resolve("bytes=-", 1000))
        assertNull(ByteRange.resolve("bytes=abc-", 1000))
        assertNull(ByteRange.resolve("bytes=500-100", 1000))
        assertNull(ByteRange.resolve("", 1000))
    }
}
