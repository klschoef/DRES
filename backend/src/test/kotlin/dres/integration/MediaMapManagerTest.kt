package dres.integration

import dev.dres.api.rest.types.collection.ApiMediaItem
import dev.dres.api.rest.types.collection.ApiMediaMapJobPhase
import dev.dres.api.rest.types.collection.ApiMediaMapJobState
import dev.dres.api.rest.types.collection.ApiMediaMapStatus
import dev.dres.api.rest.types.collection.ApiMediaType
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.mgmt.MediaCollectionManager
import dev.dres.mgmt.map.MediaMapArrangement
import dev.dres.mgmt.map.MediaMapItem
import dev.dres.mgmt.map.MediaMapLayout
import dev.dres.mgmt.map.MediaMapManager
import dev.dres.mgmt.map.ThumbnailSource
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.first
import kotlinx.dnq.query.query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * Tests for [MediaMapManager]: the generation of the map of a media collection in the background, its state, and
 * what happens to a map when it or its collection is deleted. The thumbnails come from a stand-in; no FFmpeg is needed.
 */
class MediaMapManagerTest : AbstractDresIntegrationTest() {

    private lateinit var root: Path

    /** Names of items for which the stand-in finds no picture. */
    private val failing: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** While set, the stand-in waits for it before every thumbnail. */
    @Volatile
    private var gate: CountDownLatch? = null

    /** The number of thumbnails the stand-in has been asked for. */
    private val asked = java.util.concurrent.atomic.AtomicInteger(0)

    @BeforeAll
    fun initManagers() {
        MediaCollectionManager.init(store)
        this.root = Files.createTempDirectory("dres-maps-test-")
        initMapManager()
    }

    /** Starts the manager the way the start of the server does: with nothing in memory. */
    private fun initMapManager() {
        MediaMapManager.init(store, this.root, { Paths.get("/nonexistent-ffmpeg") }) { cancelled ->
            object : ThumbnailSource {
                override fun extract(item: MediaMapItem, target: Path) {
                    asked.incrementAndGet()
                    val latch = gate
                    while (latch != null && !latch.await(20, TimeUnit.MILLISECONDS)) {
                        if (cancelled()) throw IOException("Cancelled.")
                    }
                    if (item.name in failing) throw IOException("No picture in ${item.name}.")
                    val image = BufferedImage(MediaMapLayout.CELL_WIDTH, MediaMapLayout.CELL_HEIGHT, BufferedImage.TYPE_INT_RGB)
                    val graphics = image.createGraphics()
                    graphics.color = Color(item.name.hashCode() or 0x303030)
                    graphics.fillRect(0, 0, image.width, image.height)
                    graphics.dispose()
                    ImageIO.write(image, "jpg", target.toFile())
                }
            }
        }
    }

    @BeforeEach
    fun reset() {
        this.failing.clear()
        this.gate = null
        this.asked.set(0)
    }

    /** Creates a collection with a video per name. */
    private fun collection(vararg names: String): String {
        val collection = MediaCollectionManager.createCollection("map-${UUID.randomUUID()}", null, "/videos/${UUID.randomUUID()}")!!
        for (name in names) {
            MediaCollectionManager.addMediaItem(ApiMediaItem("", name, ApiMediaType.VIDEO, collection.id!!, "$name.mp4", 60_000L, 25f))
        }
        return collection.id!!
    }

    private fun itemIds(collectionId: String): Map<String, String> = store.transactional(true) {
        DbMediaCollection.query(DbMediaCollection::id eq collectionId).first().items.asSequence().associate { it.name to it.id }
    }

    /** Waits for the generation of the map of the given collection to end. */
    private fun finished(collectionId: String): ApiMediaMapStatus {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            val status = MediaMapManager.status(collectionId)!!
            if (status.job != null && status.job!!.state != ApiMediaMapJobState.RUNNING) return status
            Thread.sleep(20)
        }
        throw AssertionError("The generation has not ended.")
    }

    @Test
    fun `a collection without map has none, and the status counts its videos and images`() {
        val id = collection("a", "b")
        MediaCollectionManager.addMediaItem(ApiMediaItem("", "picture", ApiMediaType.IMAGE, id, "picture.jpg"))
        MediaCollectionManager.addMediaItem(ApiMediaItem("", "notes", ApiMediaType.TEXT, id, "notes.txt"))

        val status = MediaMapManager.status(id)!!
        assertEquals(id, status.collectionId)
        assertEquals(3, status.items, "Texts have no place on a map")
        assertNull(status.map)
        assertNull(status.job)
        assertNull(status.busy)
        assertNull(MediaMapManager.map(id))
        assertFalse(MediaMapManager.isGenerating(id))
        assertFalse(MediaMapManager.cancel(id))
        assertFalse(MediaMapManager.delete(id))

        val unknown = UUID.randomUUID().toString()
        assertNull(MediaMapManager.status(unknown))
        assertNull(MediaMapManager.map(unknown))
        assertNull(MediaMapManager.map("../somewhere"))
        assertFalse(MediaMapManager.delete("../somewhere"))
        assertThrows(IllegalArgumentException::class.java) { MediaMapManager.generate(unknown, false) }
        assertThrows(IllegalArgumentException::class.java) { MediaMapManager.generate("../somewhere", false) }
        assertThrows(IllegalArgumentException::class.java) { MediaMapManager.generate(collection(), false) }
    }

    @Test
    fun `a map is generated in the background and can be used afterwards`() {
        val id = collection("v10", "v9", "v1", "v2", "v3")
        MediaCollectionManager.addMediaItem(ApiMediaItem("", "notes", ApiMediaType.TEXT, id, "notes.txt"))
        val ids = itemIds(id)

        val started = MediaMapManager.generate(id, false)
        assertEquals(5, started.items)
        assertEquals(ApiMediaMapJobState.RUNNING, started.job!!.state)

        val status = finished(id)
        assertEquals(ApiMediaMapJobState.DONE, status.job!!.state)
        assertEquals(ApiMediaMapJobPhase.TILES, status.job!!.phase)
        assertEquals(status.job!!.total, status.job!!.done)
        assertEquals(0, status.job!!.failed)
        assertNotNull(status.job!!.finished)
        assertNull(status.busy)
        assertEquals(5, this.asked.get())

        val info = status.map!!
        assertEquals(id, info.collectionId)
        assertEquals(5, info.items)
        assertEquals(0, info.missing)
        assertEquals(3, info.columns)
        assertEquals(2, info.rows)
        assertEquals(3 * MediaMapLayout.CELL_WIDTH, info.width)
        assertEquals(2 * MediaMapLayout.CELL_HEIGHT, info.height)
        assertEquals(1, info.levels.size)

        val map = MediaMapManager.map(id)!!
        assertEquals(info.version, map.version)
        assertEquals(listOf("v1", "v2", "v3", "v9", "v10"), map.stored.names)
        assertEquals(0, map.indexOf(ids.getValue("v1")))
        assertEquals(3, map.indexOf(ids.getValue("v9")))
        assertEquals(4, map.indexOf(ids.getValue("v10")))
        assertNull(map.indexOf(ids.getValue("notes")), "Texts are not on the map")
        assertNull(map.indexOf("something-else"))
        assertTrue(Files.isRegularFile(map.overview()!!))
        assertTrue(Files.isRegularFile(map.tile(MediaMapArrangement.NAME, 0, 0, 0)!!))
        assertNull(map.tile(MediaMapArrangement.NAME, 0, 5, 0))
        assertNull(map.tile(MediaMapArrangement.NAME, 1, 0, 0))
        assertNull(map.tile(MediaMapArrangement.NAME, -1, 0, 0))

        /* The map also exists arranged by colour: every item has a cell there, and the images are files of their own. */
        assertTrue(info.color)
        assertTrue(map.hasColor)
        val colourCells = listOf("v1", "v2", "v3", "v9", "v10").map { map.colorIndexOf(ids.getValue(it))!! }
        assertEquals(setOf(0, 1, 2, 3, 4), colourCells.toSet())
        assertEquals(colourCells, (0 until 5).map { item -> map.stored.colorOrder!!.indexOf(item) }, "The cell of an item is where the arrangement puts it")
        assertNull(map.colorIndexOf(ids.getValue("notes")))
        assertNull(map.colorIndexOf("something-else"))
        assertTrue(Files.isRegularFile(map.overview(MediaMapArrangement.COLOR)!!))
        assertNotEquals(map.overview(), map.overview(MediaMapArrangement.COLOR))
        assertTrue(Files.isRegularFile(map.tile(MediaMapArrangement.COLOR, 0, 0, 0)!!))
        assertNull(map.tile(MediaMapArrangement.COLOR, 0, 5, 0))
        assertEquals(MediaMapArrangement.NAME, MediaMapArrangement.parse(null))
        assertEquals(MediaMapArrangement.NAME, MediaMapArrangement.parse("name"))
        assertEquals(MediaMapArrangement.COLOR, MediaMapArrangement.parse("Color"))
        assertEquals(MediaMapArrangement.COLOR, MediaMapArrangement.parse("colour"))
        assertNull(MediaMapArrangement.parse("size"))

        /* An update after a video has been added: only that one needs a thumbnail, and the map is a new version. */
        MediaCollectionManager.addMediaItem(ApiMediaItem("", "v4", ApiMediaType.VIDEO, id, "v4.mp4", 60_000L, 25f))
        assertEquals(6, MediaMapManager.status(id)!!.items)
        assertEquals(5, MediaMapManager.status(id)!!.map!!.items, "The map is the one from before until it is generated again")
        MediaMapManager.generate(id, false)
        val updated = finished(id)
        assertEquals(6, this.asked.get())
        assertEquals(6, updated.map!!.items)
        assertNotEquals(info.version, updated.map!!.version)
        assertEquals(listOf("v1", "v2", "v3", "v4", "v9", "v10"), MediaMapManager.map(id)!!.stored.names)
        assertFalse(Files.exists(map.overview()!!), "The images of the map before are removed")

        /* From scratch: all thumbnails are made again. */
        MediaMapManager.generate(id, true)
        assertEquals(ApiMediaMapJobState.DONE, finished(id).job!!.state)
        assertEquals(12, this.asked.get())
    }

    @Test
    fun `items without picture are reported, and a collection without any picture gets no map`() {
        val id = collection("a", "b", "c")
        this.failing.add("b")
        MediaMapManager.generate(id, false)
        val status = finished(id)
        assertEquals(ApiMediaMapJobState.DONE, status.job!!.state)
        assertEquals(1, status.job!!.failed)
        assertEquals("b", status.job!!.issues.single().name)
        assertEquals("No picture in b.", status.job!!.issues.single().problem)
        assertEquals(1, status.map!!.missing)
        assertEquals(3, status.map!!.items)

        val none = collection("x", "y")
        this.failing.addAll(listOf("x", "y"))
        MediaMapManager.generate(none, false)
        val failed = finished(none)
        assertEquals(ApiMediaMapJobState.FAILED, failed.job!!.state)
        assertTrue(failed.job!!.message!!.contains("No thumbnail could be made"), failed.job!!.message)
        assertEquals(2, failed.job!!.failed)
        assertNull(failed.map)
        assertNull(MediaMapManager.map(none))

        /* After a failure, the next generation can start. */
        this.failing.clear()
        MediaMapManager.generate(none, false)
        assertEquals(ApiMediaMapJobState.DONE, finished(none).job!!.state)
    }

    @Test
    fun `only one map is generated at a time, and a generation can be cancelled`() {
        val first = collection("a", "b", "c", "d")
        val second = collection("x")
        val firstName = MediaCollectionManager.getCollection(first)!!.name
        this.gate = CountDownLatch(1)

        MediaMapManager.generate(first, false)
        assertTrue(MediaMapManager.isGenerating(first))
        val same = assertThrows(IllegalStateException::class.java) { MediaMapManager.generate(first, false) }
        assertEquals("The map of this collection is being generated already.", same.message)
        val other = assertThrows(IllegalStateException::class.java) { MediaMapManager.generate(second, false) }
        assertTrue(other.message!!.contains(firstName), other.message)
        assertEquals(firstName, MediaMapManager.status(second)!!.busy)
        assertNull(MediaMapManager.status(first)!!.busy)
        assertThrows(IllegalStateException::class.java) { MediaMapManager.delete(first) }
        assertFalse(MediaMapManager.delete(second), "Another collection is not affected")

        assertTrue(MediaMapManager.cancel(first))
        val status = finished(first)
        assertEquals(ApiMediaMapJobState.CANCELLED, status.job!!.state)
        assertEquals(0, status.job!!.failed, "What is interrupted has not failed")
        assertNull(status.map)
        assertFalse(MediaMapManager.isGenerating(first))
        assertFalse(MediaMapManager.cancel(first), "Nothing to cancel any more")

        /* Now the other collection can have its map. */
        this.gate = null
        MediaMapManager.generate(second, false)
        assertEquals(ApiMediaMapJobState.DONE, finished(second).job!!.state)
        assertNull(MediaMapManager.status(first)!!.busy)
    }

    @Test
    fun `a deleted map is gone with its files`() {
        val id = collection("a", "b")
        MediaMapManager.generate(id, false)
        assertEquals(ApiMediaMapJobState.DONE, finished(id).job!!.state)
        assertTrue(Files.isDirectory(this.root.resolve(id)))

        assertTrue(MediaMapManager.delete(id))
        assertFalse(Files.exists(this.root.resolve(id)))
        val status = MediaMapManager.status(id)!!
        assertNull(status.map)
        assertNull(status.job)
        assertNull(MediaMapManager.map(id))
        assertFalse(MediaMapManager.delete(id))
    }

    @Test
    fun `the map of a collection is removed with the collection, also while it is being generated`() {
        val done = collection("a", "b")
        MediaMapManager.generate(done, false)
        assertEquals(ApiMediaMapJobState.DONE, finished(done).job!!.state)
        assertNotNull(MediaCollectionManager.deleteCollection(done))
        assertFalse(Files.exists(this.root.resolve(done)))
        assertNull(MediaMapManager.map(done))
        assertNull(MediaMapManager.status(done))

        val running = collection("a", "b", "c")
        this.gate = CountDownLatch(1)
        MediaMapManager.generate(running, false)
        assertTrue(MediaMapManager.isGenerating(running))
        assertNotNull(MediaCollectionManager.deleteCollection(running))
        assertFalse(MediaMapManager.isGenerating(running))
        assertFalse(Files.exists(this.root.resolve(running)))

        /* Nothing is left that would keep the next generation from starting. */
        this.gate = null
        val next = collection("z")
        MediaMapManager.generate(next, false)
        assertEquals(ApiMediaMapJobState.DONE, finished(next).job!!.state)
    }

    @Test
    fun `a map on disk is found again after a restart`() {
        val id = collection("a", "b", "c")
        MediaMapManager.generate(id, false)
        val before = finished(id).map!!

        initMapManager()
        val status = MediaMapManager.status(id)!!
        assertEquals(before, status.map)
        assertNull(status.job, "The generation is not remembered")
        assertEquals(before.version, MediaMapManager.map(id)!!.version)
        assertEquals(0, this.asked.get() - 3, "Nothing is generated again")
    }
}
