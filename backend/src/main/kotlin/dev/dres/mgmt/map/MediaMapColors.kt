package dev.dres.mgmt.map

import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.awt.image.DataBufferInt
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Describes the colours of a picture by a vector, so that pictures with similar colours have vectors that are close
 * to each other (see [GridSorter], which arranges the thumbnails of a map by these vectors).
 *
 * The vector holds the average colour of the whole picture and the average colours of the parts of a coarse grid
 * of [GRID_X] by [GRID_Y] parts, so that not only the colours count but also roughly where they are: two pictures
 * with a blue upper half and a green lower half are closer to each other than to one that is green above and blue
 * below, and all three are closer to each other than to a red picture.
 *
 * Colours are averaged as light (linear RGB) and compared in the CIE L*a*b* colour space, in which equal distances
 * are about equally large differences to the eye. The colourfulness (a*, b*) counts [CHROMA_WEIGHT] times as much
 * as the lightness: most frames of videos differ far more in how light they are than in their hue, and a map sorted
 * by plain L*a*b* distances would be little more than a map from dark to light.
 */
object MediaMapColors {
    /** The parts of the grid, across and down. */
    const val GRID_X = 4
    const val GRID_Y = 3

    /** The number of values of a vector: L*, a*, b* of the whole picture and of every part. */
    const val DIMENSIONS = 3 * (1 + GRID_X * GRID_Y)

    /** How much more a difference of colourfulness counts than the same difference of lightness. */
    const val CHROMA_WEIGHT = 2.0

    /** The squared distance of two vectors is the squared difference of the whole pictures plus the mean squared difference of the parts. */
    private val PART_WEIGHT = 1.0 / sqrt((GRID_X * GRID_Y).toDouble())

    /** The light of the 256 values of a colour channel (sRGB to linear RGB). */
    private val LIGHT = DoubleArray(256) { value ->
        val c = value / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    /**
     * Writes the vector of the given picture.
     *
     * @param picture The picture; any size.
     * @param target The array that receives the [DIMENSIONS] values.
     * @param offset Where in the array the values begin.
     */
    fun describe(picture: BufferedImage, target: FloatArray, offset: Int) {
        val width = picture.width
        val height = picture.height
        val sums = DoubleArray(GRID_X * GRID_Y * 3)
        val counts = IntArray(GRID_X * GRID_Y)
        val partOfColumn = IntArray(width) { (it.toLong() * GRID_X / width).toInt() }

        val raster = picture.raster
        val buffer = raster.dataBuffer
        val bytes = (buffer as? DataBufferByte)?.data
        val ints = (buffer as? DataBufferInt)?.data
        val plain = raster.width == width && raster.height == height && raster.sampleModelTranslateX == 0 && raster.sampleModelTranslateY == 0 && buffer.numBanks == 1
        when {
            plain && picture.type == BufferedImage.TYPE_3BYTE_BGR && bytes != null && bytes.size >= width * height * 3 -> {
                var position = buffer.offset
                for (y in 0 until height) {
                    val row = (y.toLong() * GRID_Y / height).toInt() * GRID_X
                    for (x in 0 until width) {
                        val part = (row + partOfColumn[x]) * 3
                        sums[part + 2] += LIGHT[bytes[position].toInt() and 0xff]
                        sums[part + 1] += LIGHT[bytes[position + 1].toInt() and 0xff]
                        sums[part] += LIGHT[bytes[position + 2].toInt() and 0xff]
                        position += 3
                    }
                }
            }
            plain && (picture.type == BufferedImage.TYPE_INT_RGB || picture.type == BufferedImage.TYPE_INT_ARGB) && ints != null && ints.size >= width * height -> {
                var position = buffer.offset
                for (y in 0 until height) {
                    val row = (y.toLong() * GRID_Y / height).toInt() * GRID_X
                    for (x in 0 until width) {
                        val part = (row + partOfColumn[x]) * 3
                        val rgb = ints[position++]
                        sums[part] += LIGHT[(rgb shr 16) and 0xff]
                        sums[part + 1] += LIGHT[(rgb shr 8) and 0xff]
                        sums[part + 2] += LIGHT[rgb and 0xff]
                    }
                }
            }
            plain && picture.type == BufferedImage.TYPE_BYTE_GRAY && bytes != null && bytes.size >= width * height -> {
                /*
                 * The grey levels as they are, which is how such a picture is drawn onto the map. (Asked for
                 * colours, a grey picture answers with lighter ones than it shows.)
                 */
                var position = buffer.offset
                for (y in 0 until height) {
                    val row = (y.toLong() * GRID_Y / height).toInt() * GRID_X
                    for (x in 0 until width) {
                        val part = (row + partOfColumn[x]) * 3
                        val light = LIGHT[bytes[position++].toInt() and 0xff]
                        sums[part] += light
                        sums[part + 1] += light
                        sums[part + 2] += light
                    }
                }
            }
            else -> {
                /* Any other kind of picture: the slow way, row by row. */
                val line = IntArray(width)
                for (y in 0 until height) {
                    val row = (y.toLong() * GRID_Y / height).toInt() * GRID_X
                    picture.getRGB(0, y, width, 1, line, 0, width)
                    for (x in 0 until width) {
                        val part = (row + partOfColumn[x]) * 3
                        val rgb = line[x]
                        sums[part] += LIGHT[(rgb shr 16) and 0xff]
                        sums[part + 1] += LIGHT[(rgb shr 8) and 0xff]
                        sums[part + 2] += LIGHT[rgb and 0xff]
                    }
                }
            }
        }
        /* The number of pixels of every part. */
        val columnsOfPart = IntArray(GRID_X)
        for (x in 0 until width) columnsOfPart[partOfColumn[x]]++
        for (y in 0 until height) {
            val row = (y.toLong() * GRID_Y / height).toInt() * GRID_X
            for (part in 0 until GRID_X) counts[row + part] += columnsOfPart[part]
        }

        var red = 0.0
        var green = 0.0
        var blue = 0.0
        var pixels = 0
        for (part in 0 until GRID_X * GRID_Y) {
            red += sums[part * 3]
            green += sums[part * 3 + 1]
            blue += sums[part * 3 + 2]
            pixels += counts[part]
        }
        val all = pixels.coerceAtLeast(1).toDouble()
        write(red / all, green / all, blue / all, 1.0, target, offset)
        for (part in 0 until GRID_X * GRID_Y) {
            if (counts[part] > 0) {
                val count = counts[part].toDouble()
                write(sums[part * 3] / count, sums[part * 3 + 1] / count, sums[part * 3 + 2] / count, PART_WEIGHT, target, offset + 3 * (part + 1))
            } else {
                /* A picture with fewer pixels than parts: the part has the colour of the whole. */
                write(red / all, green / all, blue / all, PART_WEIGHT, target, offset + 3 * (part + 1))
            }
        }
    }

    /** Writes the vector of a picture that has the given colour all over. */
    fun describe(color: Color, target: FloatArray, offset: Int) {
        val red = LIGHT[color.red]
        val green = LIGHT[color.green]
        val blue = LIGHT[color.blue]
        write(red, green, blue, 1.0, target, offset)
        for (part in 0 until GRID_X * GRID_Y) {
            write(red, green, blue, PART_WEIGHT, target, offset + 3 * (part + 1))
        }
    }

    /** Writes L*, a* and b* of the given light (linear RGB, 0 to 1), weighted. */
    private fun write(red: Double, green: Double, blue: Double, weight: Double, target: FloatArray, offset: Int) {
        /* Linear sRGB to CIE XYZ, relative to the white of daylight (D65). */
        val x = lightness((0.4124564 * red + 0.3575761 * green + 0.1804375 * blue) / 0.95047)
        val y = lightness(0.2126729 * red + 0.7151522 * green + 0.0721750 * blue)
        val z = lightness((0.0193339 * red + 0.1191920 * green + 0.9503041 * blue) / 1.08883)
        target[offset] = (weight * (116.0 * y - 16.0)).toFloat()
        target[offset + 1] = (weight * CHROMA_WEIGHT * 500.0 * (x - y)).toFloat()
        target[offset + 2] = (weight * CHROMA_WEIGHT * 200.0 * (y - z)).toFloat()
    }

    private fun lightness(t: Double): Double = if (t > 0.008856) cbrt(t) else 7.787 * t + 16.0 / 116.0
}
