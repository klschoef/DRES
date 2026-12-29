package dres.mgmt

import dev.dres.mgmt.map.MediaMapBuilder
import dev.dres.mgmt.map.MediaMapItem
import dev.dres.mgmt.map.MediaMapLayout
import dev.dres.mgmt.map.MediaMapRenderer
import dev.dres.mgmt.map.StoredMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.io.path.name

/**
 * Tests for [MediaMapBuilder], which makes the thumbnails, the image pyramid and the index of the map of a media
 * collection. The thumbnails come from a stand-in here; no FFmpeg is needed.
 */
class MediaMapBuilderTest {

    /** Stands in for FFmpeg: writes a plain picture and remembers for which items it was asked. */
    private class Thumbnails(val failing: Set<String> = emptySet()) : (MediaMapItem, Path) -> Unit {
        val made: MutableList<String> = Collections.synchronizedList(ArrayList())

        override fun invoke(item: MediaMapItem, target: Path) {
            this.made.add(item.name)
            if (item.name in this.failing) throw IOException("No picture in ${item.name}.")
            val image = BufferedImage(MediaMapLayout.CELL_WIDTH, MediaMapLayout.CELL_HEIGHT, BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            graphics.color = Color(item.name.hashCode() or 0x404040)
            graphics.fillRect(0, 0, image.width, image.height)
            graphics.dispose()
            ImageIO.write(image, "jpg", target.toFile())
        }
    }

    private class Recorder : MediaMapBuilder.Listener {
        val phases = Collections.synchronizedList(ArrayList<Pair<MediaMapBuilder.Phase, Int>>())
        val failed: MutableList<String> = Collections.synchronizedList(ArrayList())
        val last = AtomicInteger(0)
        override fun phase(phase: MediaMapBuilder.Phase, steps: Int) {
            this.phases.add(phase to steps)
            this.last.set(0)
        }
        override fun progress(done: Int) { this.last.updateAndGet { maxOf(it, done) } }
        override fun failed(item: MediaMapItem, problem: String) { this.failed.add("${item.name}: $problem") }
    }

    private fun items(vararg names: String) = names.map { MediaMapItem("id-$it", it, true, Path.of("/videos/$it.mp4"), 60_000L) }

    private fun cells(folder: Path): Set<String> =
        Files.newDirectoryStream(folder.resolve(MediaMapBuilder.CELLS_FOLDER)).use { files -> files.map { it.name }.toSet() }

    private fun versions(folder: Path): Set<String> =
        Files.newDirectoryStream(folder).use { entries -> entries.filter { Files.isDirectory(it) && it.name != MediaMapBuilder.CELLS_FOLDER }.map { it.name }.toSet() }

    @Test
    fun `a build makes thumbnails, pyramid and index, with the items in the order of their names`(@TempDir folder: Path) {
        val thumbnails = Thumbnails()
        val recorder = Recorder()
        val stored = MediaMapBuilder(folder, thumbnails, threads = 3).build("col", items("v10", "v2", "v1", "v33", "v4"), fresh = false, listener = recorder)

        assertEquals(listOf("v1", "v2", "v4", "v10", "v33"), stored.names)
        assertEquals(listOf("id-v1", "id-v2", "id-v4", "id-v10", "id-v33"), stored.ids)
        assertEquals("col", stored.collectionId)
        assertEquals(0, stored.missing)
        assertEquals(3, stored.columns)
        assertEquals(2, stored.rows)
        assertEquals(setOf("v1", "v2", "v4", "v10", "v33"), thumbnails.made.toSet())
        assertEquals(5, thumbnails.made.size)
        assertEquals(setOf("id-v1.jpg", "id-v2.jpg", "id-v4.jpg", "id-v10.jpg", "id-v33.jpg"), cells(folder))

        /* What the listener has seen: both phases with their steps, all of them done. */
        val layout = stored.layout()!!
        assertEquals(listOf(MediaMapBuilder.Phase.THUMBNAILS to 5, MediaMapBuilder.Phase.TILES to layout.tiles + 1), recorder.phases.toList())
        assertEquals(layout.tiles + 1, recorder.last.get())
        assertTrue(recorder.failed.isEmpty())

        /* What is on disk is what a later start of the server reads. */
        assertEquals(stored, MediaMapBuilder.read(folder))
        assertEquals(setOf(stored.version), versions(folder))
        val overview = ImageIO.read(folder.resolve(stored.version).resolve(MediaMapRenderer.OVERVIEW_FILE).toFile())
        assertEquals(layout.overview.width, overview.width)
        assertEquals(layout.overview.height, overview.height)
        assertTrue(Files.isRegularFile(folder.resolve(stored.version).resolve(MediaMapRenderer.tilePath(0, 0, 0))))
        assertFalse(Files.list(folder).use { stream -> stream.anyMatch { it.name.endsWith(".tmp") } }, "No temporary files are left")
    }

    @Test
    fun `an update keeps the thumbnails that exist, adds the new ones and drops those of removed items`(@TempDir folder: Path) {
        val first = MediaMapBuilder(folder, Thumbnails(), threads = 2).build("col", items("a", "b", "c"), fresh = false)

        val thumbnails = Thumbnails()
        val second = MediaMapBuilder(folder, thumbnails, threads = 2).build("col", items("a", "c", "d"), fresh = false)
        assertEquals(listOf("d"), thumbnails.made.toList(), "Only the new item needs a thumbnail")
        assertEquals(setOf("id-a.jpg", "id-c.jpg", "id-d.jpg"), cells(folder))
        assertEquals(listOf("a", "c", "d"), second.names)
        assertNotEquals(first.version, second.version)
        assertEquals(setOf(second.version), versions(folder), "The images of the map before are removed")
        assertEquals(second, MediaMapBuilder.read(folder))
    }

    @Test
    fun `a fresh build makes all thumbnails anew`(@TempDir folder: Path) {
        MediaMapBuilder(folder, Thumbnails(), threads = 2).build("col", items("a", "b", "c"), fresh = false)
        val thumbnails = Thumbnails()
        MediaMapBuilder(folder, thumbnails, threads = 2).build("col", items("a", "b", "c"), fresh = true)
        assertEquals(setOf("a", "b", "c"), thumbnails.made.toSet())
        assertEquals(3, thumbnails.made.size)
    }

    @Test
    fun `items without picture are reported and counted, and tried again by the next build`(@TempDir folder: Path) {
        val recorder = Recorder()
        val stored = MediaMapBuilder(folder, Thumbnails(failing = setOf("b", "d")), threads = 2).build("col", items("a", "b", "c", "d"), fresh = false, listener = recorder)
        assertEquals(2, stored.missing)
        assertEquals(listOf("a", "b", "c", "d"), stored.names, "Items without picture keep their cell")
        assertEquals(setOf("b: No picture in b.", "d: No picture in d."), recorder.failed.toSet())
        assertEquals(setOf("id-a.jpg", "id-c.jpg"), cells(folder))

        val thumbnails = Thumbnails()
        val next = MediaMapBuilder(folder, thumbnails, threads = 2).build("col", items("a", "b", "c", "d"), fresh = false)
        assertEquals(setOf("b", "d"), thumbnails.made.toSet())
        assertEquals(0, next.missing)
    }

    @Test
    fun `a thumbnail that is not a picture counts as missing and is made again by the next build`(@TempDir folder: Path) {
        val broken: (MediaMapItem, Path) -> Unit = { item, target ->
            if (item.name == "b") Files.writeString(target, "this is not a JPEG") else Thumbnails().invoke(item, target)
        }
        val recorder = Recorder()
        val stored = MediaMapBuilder(folder, broken, threads = 1).build("col", items("a", "b"), fresh = false, listener = recorder)
        assertEquals(1, stored.missing)
        assertEquals(1, recorder.failed.size)
        assertEquals(setOf("id-a.jpg"), cells(folder))

        /* A thumbnail that has become unreadable later, e.g. because the disk was full. */
        Files.writeString(folder.resolve(MediaMapBuilder.CELLS_FOLDER).resolve("id-a.jpg"), "damaged")
        Files.writeString(folder.resolve(MediaMapBuilder.CELLS_FOLDER).resolve("id-b.jpg"), "damaged")
        val damaged = MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", items("a", "b"), fresh = false)
        assertEquals(2, damaged.missing, "Existing thumbnails are not made again, but those that cannot be read are counted")
        assertEquals(emptySet<String>(), cells(folder), "... and removed")
        val repaired = MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", items("a", "b"), fresh = false)
        assertEquals(0, repaired.missing)
    }

    @Test
    fun `a build without any thumbnail fails and names a problem`(@TempDir folder: Path) {
        val error = assertThrows(IOException::class.java) {
            MediaMapBuilder(folder, Thumbnails(failing = setOf("a", "b")), threads = 1).build("col", items("a", "b"), fresh = false)
        }
        assertTrue(error.message!!.contains("No thumbnail could be made for any of the 2 items"), error.message)
        assertTrue(error.message!!.contains("No picture in"), error.message)
        assertNull(MediaMapBuilder.read(folder))
        assertEquals(emptySet<String>(), versions(folder))
    }

    @Test
    fun `a cancelled build keeps its thumbnails and the map that was there before`(@TempDir folder: Path) {
        val before = MediaMapBuilder(folder, Thumbnails(), threads = 2).build("col", items("a", "b"), fresh = false)

        /* Cancelled while the thumbnails are made. */
        val names = (1..40).map { "n$it" }.toTypedArray()
        val made = AtomicInteger(0)
        val counting: (MediaMapItem, Path) -> Unit = { item, target ->
            Thumbnails().invoke(item, target)
            made.incrementAndGet()
        }
        assertThrows(MediaMapBuilder.CancelledException::class.java) {
            MediaMapBuilder(folder, counting, threads = 1).build("col", items("a", "b", *names), fresh = false, cancelled = { made.get() >= 10 })
        }
        assertEquals(before, MediaMapBuilder.read(folder), "The map before is still the map")
        assertEquals(setOf(before.version), versions(folder))
        val kept = cells(folder).size
        assertTrue(kept in 11..12, "The thumbnails made so far are kept: $kept")
        assertFalse(cells(folder).any { it.startsWith(".tmp") }, "No temporary file is left")

        /* Cancelled while the pyramid is rendered: nothing of the new version is left. */
        val recorder = Recorder()
        assertThrows(MediaMapBuilder.CancelledException::class.java) {
            MediaMapBuilder(folder, Thumbnails(), threads = 2).build("col", items("a", "b", *names), fresh = false, listener = recorder,
                cancelled = { recorder.phases.size == 2 && recorder.last.get() >= 1 })
        }
        assertEquals(before, MediaMapBuilder.read(folder))
        assertEquals(setOf(before.version), versions(folder))
        assertEquals(42, cells(folder).size)

        /* The next build has nothing to do but the pyramid. */
        val thumbnails = Thumbnails()
        val after = MediaMapBuilder(folder, thumbnails, threads = 2).build("col", items("a", "b", *names), fresh = false)
        assertTrue(thumbnails.made.isEmpty())
        assertEquals(42, after.names.size)
        assertEquals(setOf(after.version), versions(folder))
    }

    @Test
    fun `what an interrupted build has left behind is removed by the next one`(@TempDir folder: Path) {
        val before = MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", items("a"), fresh = false)
        Files.createDirectories(folder.resolve("vleftover").resolve("tiles"))
        Files.writeString(folder.resolve("vleftover").resolve("tiles").resolve("x.jpg"), "x")
        Files.createDirectories(folder.resolve("Something Else"))
        val after = MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", items("a", "b"), fresh = false)
        assertEquals(setOf(after.version, "Something Else"), versions(folder), "Only folders of versions are removed")
        assertNotEquals(before.version, after.version)
    }

    @Test
    fun `an ID that cannot be a file name gets no thumbnail and no file outside of the folder`(@TempDir parent: Path) {
        val folder = parent.resolve("map")
        val recorder = Recorder()
        val evil = MediaMapItem("../../evil", "evil", true, Path.of("/videos/evil.mp4"), 1000L)
        val stored = MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", items("a") + evil, fresh = false, listener = recorder)
        assertEquals(1, stored.missing)
        assertEquals(1, recorder.failed.size)
        assertEquals(setOf("map"), Files.list(parent).use { stream -> stream.map { it.name }.toList().toSet() })
        assertEquals(setOf("id-a.jpg"), cells(folder))
    }

    @Test
    fun `an index that does not describe a usable map is not a map`(@TempDir folder: Path) {
        assertNull(MediaMapBuilder.read(folder.resolve("nothing-here")))
        assertNull(MediaMapBuilder.read(folder))

        val stored = MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", items("a", "b", "c"), fresh = false)
        assertNotNull(MediaMapBuilder.read(folder))
        val index = folder.resolve(MediaMapBuilder.INDEX_FILE)
        val text = Files.readString(index)

        Files.writeString(index, "{ this is not JSON")
        assertNull(MediaMapBuilder.read(folder))

        Files.writeString(index, text.replace("\"columns\":2", "\"columns\":3"))
        assertNull(MediaMapBuilder.read(folder), "A geometry this version would not produce")

        Files.writeString(index, text.replace(stored.version, "../" + stored.version))
        assertNull(MediaMapBuilder.read(folder), "A version that is not the name of a version folder")

        Files.writeString(index, text)
        assertEquals(stored, MediaMapBuilder.read(folder))
        MediaMapBuilder.deleteRecursively(folder.resolve(stored.version))
        assertNull(MediaMapBuilder.read(folder), "The images are gone")

        assertNull(StoredMap().layout())
        assertNull(stored.copy(names = listOf("a")).layout(), "As many names as IDs")
    }

    @Test
    fun `a map needs at least one item`(@TempDir folder: Path) {
        assertThrows(IllegalArgumentException::class.java) {
            MediaMapBuilder(folder, Thumbnails(), threads = 1).build("col", emptyList(), fresh = false)
        }
    }
}
