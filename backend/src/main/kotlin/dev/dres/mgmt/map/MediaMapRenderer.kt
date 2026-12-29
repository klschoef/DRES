package dev.dres.mgmt.map

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.FileImageOutputStream

/**
 * Renders the image pyramid of the map of a media collection from the thumbnails of its items (see [MediaMapLayout]).
 *
 * Level 0 is drawn from the thumbnails, tile by tile. Every further level is put together from the tiles of the
 * level before it, four tiles at half their size making one new tile. The overview is the last level as one image.
 * Only a few tiles are held in memory at any time, whatever the size of the map.
 *
 * @param layout The [MediaMapLayout] of the map.
 * @param thumbnail Provides the thumbnail of the item with the given index, or null if there is none (the cell is
 * then drawn as an empty frame). Called from the thread that renders; a thumbnail may be asked for more than once.
 * @param quality The quality of the JPEG files, between 0 and 1.
 */
class MediaMapRenderer(
    private val layout: MediaMapLayout,
    private val thumbnail: (Int) -> BufferedImage?,
    private val quality: Float = 0.85f
) {
    companion object {
        const val OVERVIEW_FILE = "overview.jpg"
        const val TILES_FOLDER = "tiles"

        /** The colour of the map where there is no item. */
        val BACKGROUND = Color(0x10, 0x10, 0x10)

        /** The colours of a cell whose item has no thumbnail (e.g., a file that could not be read). */
        val MISSING_FILL = Color(0x26, 0x26, 0x26)
        val MISSING_FRAME = Color(0x4a, 0x4a, 0x4a)

        /** The number of decoded thumbnails that are kept for the tiles that need them next. */
        private const val THUMBNAIL_CACHE = 256

        /** The path of a tile relative to the folder of a map. */
        fun tilePath(level: Int, x: Int, y: Int): String = "$TILES_FOLDER/$level/${x}_$y.jpg"
    }

    /** Thrown by [render] when rendering has been cancelled. */
    class CancelledException : RuntimeException("Rendering has been cancelled.")

    /** The number of steps [render] reports: one per tile and one for the overview. */
    val steps: Int = this.layout.tiles + 1

    /** The most recently used thumbnails; a null value stands for an item without thumbnail. */
    private val cache = object : LinkedHashMap<Int, BufferedImage?>(THUMBNAIL_CACHE * 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, BufferedImage?>): Boolean = this.size > THUMBNAIL_CACHE
    }

    /**
     * Renders all tiles and the overview into the given folder.
     *
     * @param target The folder to write to. It is created if it does not exist.
     * @param progress Called after every step with the number of steps done so far.
     * @param cancelled Asked before every step; rendering stops with a [CancelledException] once it returns true.
     */
    fun render(target: Path, progress: (Int) -> Unit = {}, cancelled: () -> Boolean = { false }) {
        var done = 0
        val step = {
            progress(++done)
        }
        for (level in this.layout.levels) {
            Files.createDirectories(target.resolve(TILES_FOLDER).resolve(level.level.toString()))
            for (y in 0 until level.tilesY) {
                for (x in 0 until level.tilesX) {
                    if (cancelled()) throw CancelledException()
                    val tile = if (level.level == 0) drawTile(level, x, y) else reduceTiles(target, this.layout.levels[level.level - 1], level, x, y)
                    write(tile, target.resolve(tilePath(level.level, x, y)))
                    step()
                }
            }
        }
        if (cancelled()) throw CancelledException()
        write(stitch(target, this.layout.overview), target.resolve(OVERVIEW_FILE))
        this.cache.clear()
        step()
    }

    /** Draws a tile of level 0 from the thumbnails of the items whose cells overlap it. */
    private fun drawTile(level: MediaMapLayout.Level, x: Int, y: Int): BufferedImage {
        val left = x * level.tileSize
        val top = y * level.tileSize
        val image = BufferedImage(level.tileWidth(x), level.tileHeight(y), BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = BACKGROUND
            graphics.fillRect(0, 0, image.width, image.height)
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            for (index in this.layout.cellsIn(left, top, image.width, image.height)) {
                val cellX = this.layout.xOf(index) - left
                val cellY = this.layout.yOf(index) - top
                val picture = this.cache.getOrPut(index) { this.thumbnail(index) }
                if (picture != null) {
                    graphics.drawImage(picture, cellX, cellY, this.layout.cellWidth, this.layout.cellHeight, null)
                } else {
                    graphics.color = MISSING_FILL
                    graphics.fillRect(cellX, cellY, this.layout.cellWidth, this.layout.cellHeight)
                    graphics.color = MISSING_FRAME
                    graphics.drawRect(cellX, cellY, this.layout.cellWidth - 1, this.layout.cellHeight - 1)
                }
            }
        } finally {
            graphics.dispose()
        }
        return image
    }

    /** Puts a tile together from the (up to four) tiles of the level before it that cover the same area, at half their size. */
    private fun reduceTiles(target: Path, source: MediaMapLayout.Level, level: MediaMapLayout.Level, x: Int, y: Int): BufferedImage {
        val image = BufferedImage(level.tileWidth(x), level.tileHeight(y), BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = BACKGROUND
            graphics.fillRect(0, 0, image.width, image.height)
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            val half = level.tileSize / 2
            for (dy in 0..1) {
                for (dx in 0..1) {
                    val sourceX = 2 * x + dx
                    val sourceY = 2 * y + dy
                    if (!source.contains(sourceX, sourceY)) continue
                    val part = ImageIO.read(target.resolve(tilePath(source.level, sourceX, sourceY)).toFile())
                        ?: throw IllegalStateException("Tile $sourceX/$sourceY of level ${source.level} could not be read.")
                    /* Half the size, rounded up, as the level itself is. */
                    graphics.drawImage(part, dx * half, dy * half, (part.width + 1) / 2, (part.height + 1) / 2, null)
                }
            }
        } finally {
            graphics.dispose()
        }
        return image
    }

    /** Puts all tiles of a level together to one image. */
    private fun stitch(target: Path, level: MediaMapLayout.Level): BufferedImage {
        val image = BufferedImage(level.width, level.height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            for (y in 0 until level.tilesY) {
                for (x in 0 until level.tilesX) {
                    val part = ImageIO.read(target.resolve(tilePath(level.level, x, y)).toFile())
                        ?: throw IllegalStateException("Tile $x/$y of level ${level.level} could not be read.")
                    graphics.drawImage(part, x * level.tileSize, y * level.tileSize, null)
                }
            }
        } finally {
            graphics.dispose()
        }
        return image
    }

    /** Writes an image as a JPEG file of the [quality] of this renderer. */
    private fun write(image: BufferedImage, file: Path) {
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        try {
            val parameters = writer.defaultWriteParam
            parameters.compressionMode = ImageWriteParam.MODE_EXPLICIT
            parameters.compressionQuality = this.quality
            Files.deleteIfExists(file)
            FileImageOutputStream(file.toFile()).use { output ->
                writer.output = output
                writer.write(null, IIOImage(image, null, null), parameters)
            }
        } finally {
            writer.dispose()
        }
    }
}
