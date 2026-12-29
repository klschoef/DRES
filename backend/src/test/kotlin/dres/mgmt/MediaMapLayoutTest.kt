package dres.mgmt

import dev.dres.mgmt.map.MediaMapLayout
import dev.dres.mgmt.map.NaturalOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests for [MediaMapLayout], the geometry of the map of a media collection, and for [NaturalOrder], the order of
 * the items on it.
 */
class MediaMapLayoutTest {

    @Test
    fun `the grid has about as many rows as columns`() {
        fun grid(count: Int) = MediaMapLayout(count).let { it.columns to it.rows }
        assertEquals(1 to 1, grid(0))
        assertEquals(1 to 1, grid(1))
        assertEquals(2 to 1, grid(2))
        assertEquals(2 to 2, grid(3))
        assertEquals(2 to 2, grid(4))
        assertEquals(3 to 2, grid(5))
        assertEquals(3 to 3, grid(9))
        assertEquals(4 to 3, grid(10))
        assertEquals(165 to 164, grid(27_000))
        for (count in 1..2000) {
            val layout = MediaMapLayout(count)
            assertTrue(layout.columns * layout.rows >= count, "$count items fit")
            assertTrue(layout.columns * (layout.rows - 1) < count, "$count items need the top row")
            assertTrue(layout.rows <= layout.columns && layout.columns - layout.rows <= 1, "$count items: ${layout.columns} x ${layout.rows}")
        }
    }

    @Test
    fun `the first item is at the bottom left and the last one in the top row`() {
        val layout = MediaMapLayout(10, cellWidth = 160, cellHeight = 90)   /* 4 columns, 3 rows; the top row holds two items. */
        assertEquals(640, layout.width)
        assertEquals(270, layout.height)

        assertEquals(0, layout.xOf(0))
        assertEquals(180, layout.yOf(0), "The bottom row is the last line of the image")
        assertEquals(480, layout.xOf(3))
        assertEquals(180, layout.yOf(3))
        assertEquals(0, layout.xOf(4), "The next row starts at the left again")
        assertEquals(90, layout.yOf(4))
        assertEquals(160, layout.xOf(9))
        assertEquals(0, layout.yOf(9), "The last item is in the top row")
        assertEquals(1, layout.columnOf(9))
        assertEquals(2, layout.rowOf(9))
    }

    @Test
    fun `every level has half the size of the one before it, down to the overview`() {
        val layout = MediaMapLayout(27_000)
        assertEquals(165 * MediaMapLayout.CELL_WIDTH, layout.width)
        assertEquals(164 * MediaMapLayout.CELL_HEIGHT, layout.height)
        assertEquals(0, layout.levels.first().level)
        assertEquals(layout.width, layout.levels.first().width)
        layout.levels.zipWithNext { a, b ->
            assertEquals(a.level + 1, b.level)
            assertEquals((a.width + 1) / 2, b.width)
            assertEquals((a.height + 1) / 2, b.height)
            assertTrue(a.width > MediaMapLayout.MAX_OVERVIEW || a.height > MediaMapLayout.MAX_OVERVIEW, "Only levels that are too large are reduced")
        }
        val overview = layout.overview
        assertTrue(overview.width <= MediaMapLayout.MAX_OVERVIEW && overview.height <= MediaMapLayout.MAX_OVERVIEW)
        assertEquals(layout.levels.sumOf { it.tilesX * it.tilesY }, layout.tiles)

        /* A small map is its own overview. */
        val small = MediaMapLayout(3)
        assertEquals(1, small.levels.size)
        assertEquals(small.width, small.overview.width)
    }

    @Test
    fun `tiles at the right and bottom edge are smaller`() {
        val layout = MediaMapLayout(10, cellWidth = 160, cellHeight = 90, tileSize = 256, maxOverview = 300)   /* 640 x 270 */
        val level = layout.levels[0]
        assertEquals(3, level.tilesX)
        assertEquals(2, level.tilesY)
        assertEquals(256, level.tileWidth(0))
        assertEquals(128, level.tileWidth(2))
        assertEquals(256, level.tileHeight(0))
        assertEquals(14, level.tileHeight(1))
        assertTrue(level.contains(2, 1))
        assertTrue(!level.contains(3, 0) && !level.contains(0, 2) && !level.contains(-1, 0))

        assertEquals(3, layout.levels.size)        /* 640 x 270 -> 320 x 135 -> 160 x 68 */
        assertEquals(160, layout.overview.width)
        assertEquals(68, layout.overview.height)
        assertEquals(1, layout.overview.tiles)
    }

    @Test
    fun `the cells of a rectangle are found, without the empty ones at the end of the top row`() {
        val layout = MediaMapLayout(10, cellWidth = 160, cellHeight = 90)   /* 4 x 3; indexes 8 and 9 in the top row */
        assertEquals(listOf(8, 9, 4, 5, 6, 7, 0, 1, 2, 3), layout.cellsIn(0, 0, layout.width, layout.height))
        assertEquals(listOf(8, 9), layout.cellsIn(0, 0, 640, 90))
        assertEquals(listOf(9, 5), layout.cellsIn(160, 89, 1, 2), "One pixel of each of two cells")
        assertEquals(emptyList<Int>(), layout.cellsIn(320, 0, 320, 90), "No items at the end of the top row")
        assertEquals(listOf(3), layout.cellsIn(630, 260, 500, 500), "A rectangle that reaches beyond the map")
        assertEquals(emptyList<Int>(), layout.cellsIn(0, 0, 0, 10))
    }

    @Test
    fun `sizes that make no sense are refused`() {
        assertThrows(IllegalArgumentException::class.java) { MediaMapLayout(-1) }
        assertThrows(IllegalArgumentException::class.java) { MediaMapLayout(MediaMapLayout.MAX_ITEMS + 1) }
        assertThrows(IllegalArgumentException::class.java) { MediaMapLayout(10, cellWidth = 0) }
        assertThrows(IllegalArgumentException::class.java) { MediaMapLayout(10, tileSize = 0) }
    }

    @Test
    fun `names are ordered the way people read them`() {
        val names = listOf("v10", "V2", "v1", "v02", "v2", "10", "9", "a", "v", "v2b", "v2a", "v100", "")
        val sorted = names.sortedWith(NaturalOrder)
        assertEquals(listOf("", "9", "10", "a", "v", "v1", "V2", "v02", "v2", "v2a", "v2b", "v10", "v100"), sorted)

        /* However the list was ordered before, the result is the same. */
        repeat(20) {
            assertEquals(sorted, names.shuffled(java.util.Random(it.toLong())).sortedWith(NaturalOrder))
        }

        assertTrue(NaturalOrder.compare("00042", "00100") < 0)
        assertTrue(NaturalOrder.compare("video_9_part_2", "video_10_part_1") < 0)
        assertTrue(NaturalOrder.compare("99999999999999999999999998", "99999999999999999999999999") < 0, "Numbers of any length")
        assertEquals(0, NaturalOrder.compare("same", "same"))
        assertTrue(NaturalOrder.compare("a1", "a01") != 0, "Different names are never equal")
    }
}
