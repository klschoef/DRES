package dev.dres.mgmt.map

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The geometry of the map of a media collection.
 *
 * The map is a grid with one cell per media item. The items are placed in their order row by row, starting at the
 * bottom left: the first item is the leftmost cell of the bottom row, the last item is in the top row. The grid has
 * about as many rows as columns, so that the map has the proportions of a cell.
 *
 * The map is stored as an image pyramid. Level 0 is the map in full resolution, every further level has half the
 * width and height of the one before it. Each level is cut into tiles. The pyramid ends with the first level that
 * is small enough to serve as a single image, the overview.
 *
 * Positions are in pixels of level 0, with the origin at the top left and y pointing down, as in an image.
 *
 * @param count The number of media items.
 * @param cellWidth Width of a cell in pixels at level 0.
 * @param cellHeight Height of a cell in pixels at level 0.
 * @param tileSize Width and height of a tile in pixels; tiles at the right and bottom edge of a level are smaller.
 * @param maxOverview The largest width and height the overview may have, in pixels.
 */
class MediaMapLayout(
    val count: Int,
    val cellWidth: Int = CELL_WIDTH,
    val cellHeight: Int = CELL_HEIGHT,
    val tileSize: Int = TILE_SIZE,
    maxOverview: Int = MAX_OVERVIEW
) {
    companion object {
        /*
         * 16:9, and both a multiple of 16: the blocks of a JPEG are 16 pixels wide and high, so no block of a tile of
         * level 0 mixes the colours of two thumbnails. Two cells are as wide as a tile.
         */
        const val CELL_WIDTH = 256
        const val CELL_HEIGHT = 144
        const val TILE_SIZE = 512
        const val MAX_OVERVIEW = 4096

        /** The largest number of items a map can hold (a limit on the size of level 0, far beyond any collection in use). */
        const val MAX_ITEMS = 1_000_000
    }

    /** A level of the pyramid. */
    data class Level(val level: Int, val width: Int, val height: Int, val tileSize: Int) {
        val tilesX: Int get() = (this.width + this.tileSize - 1) / this.tileSize
        val tilesY: Int get() = (this.height + this.tileSize - 1) / this.tileSize
        val tiles: Int get() = this.tilesX * this.tilesY

        /** Width of the tile in column [x]. */
        fun tileWidth(x: Int): Int = min(this.tileSize, this.width - x * this.tileSize)

        /** Height of the tile in row [y]. */
        fun tileHeight(y: Int): Int = min(this.tileSize, this.height - y * this.tileSize)

        fun contains(x: Int, y: Int): Boolean = x in 0 until this.tilesX && y in 0 until this.tilesY
    }

    init {
        require(this.count in 0..MAX_ITEMS) { "A map can hold between 0 and $MAX_ITEMS items." }
        require(this.cellWidth > 0 && this.cellHeight > 0 && this.tileSize > 0 && maxOverview > 0) { "Sizes must be positive." }
        require(this.tileSize % 2 == 0) { "The size of a tile must be even, so that two tiles at half their size make one." }
    }

    /** Number of columns of the grid. */
    val columns: Int = max(1, ceil(sqrt(this.count.toDouble())).toInt())

    /** Number of rows of the grid; the top row may be filled only in part. */
    val rows: Int = max(1, (this.count + this.columns - 1) / this.columns)

    /** Width of the map at level 0. */
    val width: Int = this.columns * this.cellWidth

    /** Height of the map at level 0. */
    val height: Int = this.rows * this.cellHeight

    /** The levels of the pyramid, from full resolution to the overview. */
    val levels: List<Level> = buildList {
        var level = Level(0, this@MediaMapLayout.width, this@MediaMapLayout.height, this@MediaMapLayout.tileSize)
        add(level)
        while (level.width > maxOverview || level.height > maxOverview) {
            level = Level(level.level + 1, (level.width + 1) / 2, (level.height + 1) / 2, this@MediaMapLayout.tileSize)
            add(level)
        }
    }

    /** The level that is small enough to be used as a single image. */
    val overview: Level get() = this.levels.last()

    /** The number of tiles of all levels. */
    val tiles: Int get() = this.levels.sumOf { it.tiles }

    /** The column of the item with the given index (0 = leftmost). */
    fun columnOf(index: Int): Int = index % this.columns

    /** The row of the item with the given index (0 = bottom row). */
    fun rowOf(index: Int): Int = index / this.columns

    /** Left edge of the cell of the item with the given index. */
    fun xOf(index: Int): Int = columnOf(index) * this.cellWidth

    /** Top edge of the cell of the item with the given index. */
    fun yOf(index: Int): Int = (this.rows - 1 - rowOf(index)) * this.cellHeight

    /**
     * The indexes of the items whose cells overlap the given rectangle of level 0, row by row from the top.
     * Cells of the grid without an item (at the end of the top row) are left out.
     */
    fun cellsIn(x: Int, y: Int, width: Int, height: Int): List<Int> {
        if (width <= 0 || height <= 0) return emptyList()
        val firstColumn = max(0, x / this.cellWidth)
        val lastColumn = min(this.columns - 1, (x + width - 1) / this.cellWidth)
        val firstLine = max(0, y / this.cellHeight)                      /* Lines are counted from the top. */
        val lastLine = min(this.rows - 1, (y + height - 1) / this.cellHeight)
        val result = ArrayList<Int>()
        for (line in firstLine..lastLine) {
            val row = this.rows - 1 - line
            for (column in firstColumn..lastColumn) {
                val index = row * this.columns + column
                if (index < this.count) result.add(index)
            }
        }
        return result
    }
}

/**
 * Compares names the way people read them: runs of digits are compared as numbers, so that "video2" comes before
 * "video10". Names that are equal in that sense (e.g., "a1" and "a01") are ordered as plain strings, so that the
 * order is always well defined.
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isAsciiDigit() && cb.isAsciiDigit()) {
                /* Two numbers: without leading zeros, the longer one is larger; with the same length, the digits decide. */
                var endA = i
                while (endA < a.length && a[endA].isAsciiDigit()) endA++
                var endB = j
                while (endB < b.length && b[endB].isAsciiDigit()) endB++
                var startA = i
                while (startA < endA - 1 && a[startA] == '0') startA++
                var startB = j
                while (startB < endB - 1 && b[startB] == '0') startB++
                val lengths = (endA - startA).compareTo(endB - startB)
                if (lengths != 0) return lengths
                for (k in 0 until endA - startA) {
                    val digits = a[startA + k].compareTo(b[startB + k])
                    if (digits != 0) return digits
                }
                i = endA
                j = endB
            } else {
                val letters = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (letters != 0) return letters
                i++
                j++
            }
        }
        val rest = (a.length - i).compareTo(b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'
}
