package dres.mgmt

import dev.dres.mgmt.map.MediaMapColors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Tests for [MediaMapColors], which describes the colours of a thumbnail by a vector.
 */
class MediaMapColorsTest {

    private fun picture(type: Int = BufferedImage.TYPE_INT_RGB, width: Int = 256, height: Int = 144, paint: (java.awt.Graphics2D, Int, Int) -> Unit): BufferedImage {
        val image = BufferedImage(width, height, type)
        val graphics = image.createGraphics()
        paint(graphics, width, height)
        graphics.dispose()
        return image
    }

    private fun plain(color: Color, type: Int = BufferedImage.TYPE_INT_RGB, width: Int = 256, height: Int = 144) = picture(type, width, height) { g, w, h ->
        g.color = color
        g.fillRect(0, 0, w, h)
    }

    /** Upper half in one colour, lower half in another. */
    private fun halves(upper: Color, lower: Color) = picture { g, w, h ->
        g.color = upper
        g.fillRect(0, 0, w, h / 2)
        g.color = lower
        g.fillRect(0, h / 2, w, h - h / 2)
    }

    private fun describe(image: BufferedImage) = FloatArray(MediaMapColors.DIMENSIONS).also { MediaMapColors.describe(image, it, 0) }

    private fun distance(a: FloatArray, b: FloatArray): Double = sqrt(a.indices.sumOf { ((a[it] - b[it]) * (a[it] - b[it])).toDouble() })

    @Test
    fun `a vector has the colour of the whole picture and of its twelve parts`() {
        assertEquals(39, MediaMapColors.DIMENSIONS)
        val white = describe(plain(Color.WHITE))
        val black = describe(plain(Color.BLACK))
        /* L*a*b* of white is (100, 0, 0), of black (0, 0, 0). */
        assertEquals(100.0, white[0].toDouble(), 0.01)
        assertEquals(0.0, white[1].toDouble(), 0.01)
        assertEquals(0.0, white[2].toDouble(), 0.01)
        assertTrue(black.all { abs(it) < 0.01 })
        /* The parts together count as much as the whole. */
        assertEquals(100.0 * sqrt(2.0), distance(white, black), 0.01)

        /* A picture in one colour is described like that colour. */
        val colour = Color(40, 130, 200)
        val fromColour = FloatArray(MediaMapColors.DIMENSIONS).also { MediaMapColors.describe(colour, it, 0) }
        assertTrue(distance(describe(plain(colour)), fromColour) < 0.01)

        /* The vector is written where it is asked to be. */
        val target = FloatArray(3 * MediaMapColors.DIMENSIONS) { 7f }
        MediaMapColors.describe(plain(Color.WHITE), target, MediaMapColors.DIMENSIONS)
        assertTrue(target.take(MediaMapColors.DIMENSIONS).all { it == 7f } && target.takeLast(MediaMapColors.DIMENSIONS).all { it == 7f })
        assertEquals(white.toList(), target.slice(MediaMapColors.DIMENSIONS until 2 * MediaMapColors.DIMENSIONS))
    }

    @Test
    fun `similar colours are close, different colours are far apart`() {
        val red = describe(plain(Color(200, 30, 30)))
        val darkerRed = describe(plain(Color(170, 30, 30)))
        val orange = describe(plain(Color(210, 110, 30)))
        val green = describe(plain(Color(30, 160, 60)))
        val blue = describe(plain(Color(30, 60, 200)))
        assertTrue(distance(red, darkerRed) < distance(red, orange))
        assertTrue(distance(red, orange) < distance(red, green))
        assertTrue(distance(red, orange) < distance(red, blue))
        assertEquals(0.0, distance(red, describe(plain(Color(200, 30, 30)))), 1e-6)

        /* Colourfulness counts more than lightness: a grey is closer to a much lighter grey than to a colour that is as light as itself. */
        val grey = describe(plain(Color(119, 119, 119)))
        val lightGrey = describe(plain(Color(190, 190, 190)))
        assertTrue(abs(grey[0] - green[0]) < 12, "about as light: ${grey[0]} and ${green[0]}")
        assertTrue(distance(grey, lightGrey) < distance(grey, green))
    }

    @Test
    fun `where the colours are counts, but less than which colours there are`() {
        val skyOverGrass = describe(halves(Color(90, 150, 230), Color(60, 140, 50)))
        val grassOverSky = describe(halves(Color(60, 140, 50), Color(90, 150, 230)))
        val again = describe(halves(Color(95, 150, 225), Color(60, 145, 55)))
        val red = describe(plain(Color(200, 30, 30)))
        assertTrue(distance(skyOverGrass, grassOverSky) > 20, "The same colours the other way round are another picture")
        assertTrue(distance(skyOverGrass, again) < distance(skyOverGrass, grassOverSky) / 5)
        assertTrue(distance(skyOverGrass, grassOverSky) < distance(skyOverGrass, red), "... but still closer than other colours")
        /* The colour of the whole is the same for both. */
        assertEquals(skyOverGrass[0].toDouble(), grassOverSky[0].toDouble(), 0.3)
        assertEquals(skyOverGrass[1].toDouble(), grassOverSky[1].toDouble(), 0.3)
    }

    @Test
    fun `pictures of every kind and size are described alike`() {
        val paint: (java.awt.Graphics2D, Int, Int) -> Unit = { g, w, h ->
            g.color = Color(200, 60, 40)
            g.fillRect(0, 0, w, h)
            g.color = Color(30, 90, 190)
            g.fillRect(0, 0, w / 2, h / 2)
            g.color = Color(240, 220, 60)
            g.fillRect(w / 2, h / 2, w - w / 2, h - h / 2)
        }
        val reference = describe(picture(BufferedImage.TYPE_INT_RGB, 256, 144, paint))
        for (type in listOf(BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_BGR, BufferedImage.TYPE_4BYTE_ABGR, BufferedImage.TYPE_USHORT_565_RGB)) {
            val difference = distance(reference, describe(picture(type, 256, 144, paint)))
            /* A picture with 65,536 colours cannot hold the colours exactly. */
            assertTrue(difference < (if (type == BufferedImage.TYPE_USHORT_565_RGB) 8.0 else 0.01), "type $type differs by $difference")
        }
        /* A part of a larger picture (as a decoder may hand it out) is read correctly, too. */
        val large = picture(BufferedImage.TYPE_3BYTE_BGR, 300, 200) { g, _, _ ->
            g.color = Color.GREEN
            g.fillRect(0, 0, 300, 200)
            g.translate(20, 30)
            paint(g, 256, 144)
        }
        assertTrue(distance(reference, describe(large.getSubimage(20, 30, 256, 144))) < 0.01)
        /* Other sizes, down to pictures with fewer pixels than parts. */
        assertTrue(distance(reference, describe(picture(BufferedImage.TYPE_INT_RGB, 128, 72, paint))) < 0.01)
        assertTrue(distance(reference, describe(picture(BufferedImage.TYPE_3BYTE_BGR, 640, 360, paint))) < 0.01)
        val tiny = describe(plain(Color(200, 60, 40), BufferedImage.TYPE_INT_RGB, 2, 1))
        assertTrue(distance(tiny, describe(plain(Color(200, 60, 40)))) < 0.01)
        assertTrue(describe(plain(Color(10, 20, 30), BufferedImage.TYPE_3BYTE_BGR, 1, 1)).all { it.isFinite() })
    }

    @Test
    fun `a grey picture has no colourfulness`() {
        val grey = describe(plain(Color(128, 128, 128), BufferedImage.TYPE_BYTE_GRAY))
        for (part in 0 until MediaMapColors.DIMENSIONS / 3) {
            assertEquals(0.0, grey[part * 3 + 1].toDouble(), 0.05)
            assertEquals(0.0, grey[part * 3 + 2].toDouble(), 0.05)
        }
        assertEquals(53.6, grey[0].toDouble(), 0.5, "L* of a middle grey")
        /* Drawn onto a picture with colours, as the map is drawn, it is the same grey. */
        val drawn = picture { g, _, _ -> g.drawImage(plain(Color(128, 128, 128), BufferedImage.TYPE_BYTE_GRAY), 0, 0, null) }
        assertEquals(grey[0].toDouble(), describe(drawn)[0].toDouble(), 0.5)
    }
}
