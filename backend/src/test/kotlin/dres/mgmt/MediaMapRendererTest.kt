package dres.mgmt

import dev.dres.mgmt.map.MediaMapLayout
import dev.dres.mgmt.map.MediaMapRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * Tests for [MediaMapRenderer]: the tiles and the overview show every item where the [MediaMapLayout] puts it.
 */
class MediaMapRendererTest {

    /** A colour per item that is easy to tell from the others, also after JPEG compression. */
    private fun colourOf(index: Int) = Color(40 + (index * 53) % 200, 40 + (index * 97) % 200, 40 + (index * 31) % 200)

    private fun thumbnail(index: Int, width: Int = 32, height: Int = 18): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = colourOf(index)
        graphics.fillRect(0, 0, width, height)
        graphics.dispose()
        return image
    }

    private fun assertColour(expected: Color, image: BufferedImage, x: Int, y: Int, what: String, tolerance: Int = 14) {
        val actual = Color(image.getRGB(x, y))
        val distance = maxOf(abs(expected.red - actual.red), abs(expected.green - actual.green), abs(expected.blue - actual.blue))
        assertTrue(distance <= tolerance, "$what: expected $expected at $x/$y but found $actual")
    }

    /** Puts the tiles of a level together, to compare the whole level with the layout. */
    private fun assemble(folder: Path, level: MediaMapLayout.Level): BufferedImage {
        val image = BufferedImage(level.width, level.height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        for (y in 0 until level.tilesY) {
            for (x in 0 until level.tilesX) {
                val tile = ImageIO.read(folder.resolve(MediaMapRenderer.tilePath(level.level, x, y)).toFile())
                assertEquals(level.tileWidth(x), tile.width, "Width of tile $x/$y of level ${level.level}")
                assertEquals(level.tileHeight(y), tile.height, "Height of tile $x/$y of level ${level.level}")
                graphics.drawImage(tile, x * level.tileSize, y * level.tileSize, null)
            }
        }
        graphics.dispose()
        return image
    }

    @Test
    fun `every item is shown in its cell on every level`(@TempDir folder: Path) {
        /* 23 items: 5 columns, 5 rows, three items in the top row. Cells of 32 x 18 give a map of 160 x 90; tiles of 64. */
        val count = 23
        val layout = MediaMapLayout(count, cellWidth = 32, cellHeight = 18, tileSize = 64, maxOverview = 50)
        assertEquals(3, layout.levels.size)        /* 160 x 90 -> 80 x 45 -> 40 x 23 */
        val missing = setOf(7, 22)                  /* Items without thumbnail. */
        val steps = ArrayList<Int>()
        val renderer = MediaMapRenderer(layout, { index -> if (index in missing) null else thumbnail(index) }, quality = 0.95f)
        renderer.render(folder, { steps.add(it) })

        assertEquals((1..renderer.steps).toList(), steps, "One report per step")
        assertEquals(layout.tiles + 1, renderer.steps)

        for (level in layout.levels) {
            val image = assemble(folder, level)
            val scale = 1 shl level.level
            for (index in 0 until count) {
                val x = (layout.xOf(index) + layout.cellWidth / 2) / scale
                val y = (layout.yOf(index) + layout.cellHeight / 2) / scale
                val expected = if (index in missing) MediaMapRenderer.MISSING_FILL else colourOf(index)
                assertColour(expected, image, x, y, "Item $index on level ${level.level}", tolerance = if (level.level == 0) 14 else 30)
            }
            /* The end of the top row is empty. */
            assertColour(MediaMapRenderer.BACKGROUND, image, (layout.width - layout.cellWidth / 2) / scale, (layout.cellHeight / 2) / scale, "Empty cell on level ${level.level}", 30)
        }

        /* The first item is at the bottom left, the last one in the top row. */
        val full = assemble(folder, layout.levels[0])
        assertColour(colourOf(0), full, 4, layout.height - 4, "First item at the bottom left")
        assertColour(colourOf(4), full, layout.width - 4, layout.height - 4, "End of the bottom row at the bottom right")
        assertColour(colourOf(20), full, 4, 4, "First item of the top row at the top left")

        /* The overview is the last level as one image. */
        val overview = ImageIO.read(folder.resolve(MediaMapRenderer.OVERVIEW_FILE).toFile())
        assertEquals(layout.overview.width, overview.width)
        assertEquals(layout.overview.height, overview.height)
        val scale = 1 shl layout.overview.level
        assertColour(colourOf(0), overview, (layout.cellWidth / 2) / scale, (layout.height - layout.cellHeight / 2) / scale, "First item in the overview", 40)
        assertColour(colourOf(12), overview, (layout.xOf(12) + layout.cellWidth / 2) / scale, (layout.yOf(12) + layout.cellHeight / 2) / scale, "Item 12 in the overview", 40)

        /* Exactly the files of the pyramid, nothing else. */
        val files = Files.walk(folder).use { stream -> stream.filter { Files.isRegularFile(it) }.map { folder.relativize(it).toString().replace('\\', '/') }.toList().toSet() }
        val expected = layout.levels.flatMap { level -> (0 until level.tilesY).flatMap { y -> (0 until level.tilesX).map { x -> MediaMapRenderer.tilePath(level.level, x, y) } } }.toSet() + MediaMapRenderer.OVERVIEW_FILE
        assertEquals(expected, files)
    }

    @Test
    fun `thumbnails of another size fill their cell`(@TempDir folder: Path) {
        val layout = MediaMapLayout(4, cellWidth = 32, cellHeight = 18, tileSize = 64)
        MediaMapRenderer(layout, { index -> thumbnail(index, width = 100 + index * 7, height = 30) }, quality = 0.95f).render(folder)
        val tile = ImageIO.read(folder.resolve(MediaMapRenderer.tilePath(0, 0, 0)).toFile())
        assertEquals(64, tile.width)
        assertEquals(36, tile.height)
        for (index in 0 until 4) {
            for ((dx, dy) in listOf(3 to 3, 28 to 3, 3 to 14, 28 to 14)) {
                assertColour(colourOf(index), tile, layout.xOf(index) + dx, layout.yOf(index) + dy, "Corner $dx/$dy of item $index", 20)
            }
        }
    }

    @Test
    fun `a single item makes a map of one cell`(@TempDir folder: Path) {
        val layout = MediaMapLayout(1, cellWidth = 32, cellHeight = 18, tileSize = 64)
        MediaMapRenderer(layout, { thumbnail(0) }).render(folder)
        val overview = ImageIO.read(folder.resolve(MediaMapRenderer.OVERVIEW_FILE).toFile())
        assertEquals(32, overview.width)
        assertEquals(18, overview.height)
        assertColour(colourOf(0), overview, 16, 9, "The only item")
    }

    @Test
    fun `rendering stops when it is cancelled`(@TempDir folder: Path) {
        val layout = MediaMapLayout(200, cellWidth = 32, cellHeight = 18, tileSize = 64, maxOverview = 100)
        var steps = 0
        assertThrows(MediaMapRenderer.CancelledException::class.java) {
            MediaMapRenderer(layout, { thumbnail(it) }).render(folder, { steps = it }, { steps >= 5 })
        }
        assertEquals(5, steps)
        assertFalse(Files.exists(folder.resolve(MediaMapRenderer.OVERVIEW_FILE)), "No overview of half a map")
    }
}
