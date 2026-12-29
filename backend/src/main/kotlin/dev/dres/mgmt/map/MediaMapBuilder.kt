package dev.dres.mgmt.map

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/**
 * A media item that gets a cell on the map of its collection.
 *
 * @param id The ID of the media item.
 * @param name The name of the media item.
 * @param video True for a video, false for an image.
 * @param file The file of the media item.
 * @param durationMs The duration of a video in milliseconds, if known.
 */
data class MediaMapItem(val id: String, val name: String, val video: Boolean, val file: Path, val durationMs: Long?)

/** What the index file of a map holds about a level of the image pyramid. */
data class StoredMapLevel(val level: Int = 0, val width: Int = 0, val height: Int = 0)

/**
 * The index file of a map: its geometry (see [MediaMapLayout]) and its items in the order of their cells.
 *
 * @param version Identifies this rendition of the map; the name of the folder that holds its images.
 * @param missing The number of items that have no thumbnail (their cells are empty frames).
 * @param ids The IDs of the items in the order of their cells.
 * @param names The names of the items in the order of their cells.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class StoredMap(
    val version: String = "",
    val created: Long = 0,
    val collectionId: String = "",
    val cellWidth: Int = 0,
    val cellHeight: Int = 0,
    val tileSize: Int = 0,
    val maxOverview: Int = 0,
    val columns: Int = 0,
    val rows: Int = 0,
    val levels: List<StoredMapLevel> = emptyList(),
    val missing: Int = 0,
    val ids: List<String> = emptyList(),
    val names: List<String> = emptyList()
) {
    /** The [MediaMapLayout] of this map, or null if this index does not describe a map this version can show. */
    fun layout(): MediaMapLayout? = try {
        if (this.ids.isEmpty() || this.ids.size != this.names.size) {
            null
        } else {
            MediaMapLayout(this.ids.size, this.cellWidth, this.cellHeight, this.tileSize, this.maxOverview).takeIf { layout ->
                layout.columns == this.columns && layout.rows == this.rows
                        && layout.levels.map { StoredMapLevel(it.level, it.width, it.height) } == this.levels
            }
        }
    } catch (e: IllegalArgumentException) {
        null
    }
}

/**
 * Builds the map of a media collection in a folder of its own:
 *
 *     cells/<id of media item>.jpg     the thumbnail of every item; kept, so that an update only needs the new items
 *     <version>/overview.jpg           the map as one image
 *     <version>/tiles/<level>/...      the image pyramid (see [MediaMapRenderer])
 *     map.json                         the index (see [StoredMap]); written last, it names the version that is in use
 *
 * A build that is interrupted leaves the thumbnails it has made, so the next one carries on from there, and it
 * leaves the map that was there before as it was.
 *
 * @param folder The folder of the map.
 * @param extractor Writes the thumbnail of an item to the given file, as a JPEG; throws if it cannot.
 * @param threads The number of thumbnails that are made at the same time.
 */
class MediaMapBuilder(
    private val folder: Path,
    private val extractor: (MediaMapItem, Path) -> Unit,
    private val threads: Int = defaultThreads()
) {
    companion object {
        const val INDEX_FILE = "map.json"
        const val CELLS_FOLDER = "cells"

        /** IDs are used as file names; anything that is not a plain ID is refused. */
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,80}")

        /** The names of the folders that hold the images of a version of a map. */
        private val VERSION_FOLDER = Regex("v[0-9a-z]{1,20}")

        private val mapper = jacksonObjectMapper()

        /** The order of the items on a map: by name, the way people read names; the ID only decides between equal names. */
        val ORDER: Comparator<MediaMapItem> = Comparator<MediaMapItem> { a, b -> NaturalOrder.compare(a.name, b.name) }.thenBy { it.id }

        /** Half of the processors, so that the server stays responsive while a map is built; eight at most. */
        fun defaultThreads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 8)

        /** Reads the index of the map in the given folder; null if there is no (usable) map. */
        fun read(folder: Path): StoredMap? {
            val file = folder.resolve(INDEX_FILE)
            if (!Files.isRegularFile(file)) return null
            return try {
                val stored = mapper.readValue(file.toFile(), StoredMap::class.java)
                if (stored.layout() != null && VERSION_FOLDER.matches(stored.version)
                    && Files.isRegularFile(folder.resolve(stored.version).resolve(MediaMapRenderer.OVERVIEW_FILE))) stored else null
            } catch (e: IOException) {
                null
            }
        }

        /** Deletes a file or a folder with everything in it. Does nothing if it does not exist. */
        fun deleteRecursively(path: Path) {
            if (!Files.exists(path)) return
            Files.walk(path).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    /** The phases of a build. */
    enum class Phase { THUMBNAILS, TILES }

    /** Follows a build. The methods are called from several threads. */
    interface Listener {
        /** A phase begins; it has the given number of steps. */
        fun phase(phase: Phase, steps: Int) {}

        /** The given number of steps of the current phase are done. */
        fun progress(done: Int) {}

        /** No thumbnail could be made for an item. */
        fun failed(item: MediaMapItem, problem: String) {}
    }

    /** Thrown by [build] when the build has been cancelled. */
    class CancelledException : RuntimeException("The build has been cancelled.")

    /**
     * Builds the map and puts it in the place of the map that was there before.
     *
     * @param collectionId The ID of the collection, for the index.
     * @param items The items of the collection that get a cell, in any order.
     * @param fresh True to make all thumbnails anew (of videos: at another random position); false to keep those
     * that exist and only make the missing ones.
     * @param listener Follows the build.
     * @param cancelled Asked regularly; the build ends with a [CancelledException] soon after it returns true.
     * @return The index of the new map.
     */
    fun build(collectionId: String, items: Collection<MediaMapItem>, fresh: Boolean, listener: Listener = object : Listener {}, cancelled: () -> Boolean = { false }): StoredMap {
        require(items.isNotEmpty()) { "A map needs at least one item." }
        val ordered = items.sortedWith(ORDER)
        val layout = MediaMapLayout(ordered.size)

        Files.createDirectories(this.folder)
        val cells = this.folder.resolve(CELLS_FOLDER)
        if (fresh) deleteRecursively(cells)
        Files.createDirectories(cells)
        val current = read(this.folder)?.version
        removeVersions(keep = current)                      /* What an interrupted build has left behind. */

        /* 1. One thumbnail per item. */
        listener.phase(Phase.THUMBNAILS, ordered.size)
        val problem = makeThumbnails(ordered, cells, listener, cancelled)
        if (cancelled()) throw CancelledException()
        removeCellsExcept(cells, ordered)
        if (ordered.none { Files.isRegularFile(cells.resolve("${it.id}.jpg")) }) {
            /* E.g., FFmpeg is missing or the folder of the collection is wrong; a map of empty frames helps nobody. */
            throw IOException("No thumbnail could be made for any of the ${ordered.size} items" + (problem?.let { " ($it)" } ?: "") + ".")
        }

        /* 2. The image pyramid, in a folder of its own. */
        val version = newVersion()
        val target = this.folder.resolve(version)
        val missing = HashSet<Int>()
        val renderer = MediaMapRenderer(layout, { index ->
            val picture = readCell(cells, ordered[index])
            if (picture == null) missing.add(index)
            picture
        })
        listener.phase(Phase.TILES, renderer.steps)
        try {
            renderer.render(target, { listener.progress(it) }, cancelled)
        } catch (e: MediaMapRenderer.CancelledException) {
            deleteRecursively(target)
            throw CancelledException()
        } catch (e: Throwable) {
            deleteRecursively(target)
            throw e
        }

        /* 3. The index; from the moment it is in place, the new version is the map. */
        val stored = StoredMap(
            version = version,
            created = System.currentTimeMillis(),
            collectionId = collectionId,
            cellWidth = layout.cellWidth,
            cellHeight = layout.cellHeight,
            tileSize = layout.tileSize,
            maxOverview = MediaMapLayout.MAX_OVERVIEW,
            columns = layout.columns,
            rows = layout.rows,
            levels = layout.levels.map { StoredMapLevel(it.level, it.width, it.height) },
            missing = missing.size,
            ids = ordered.map { it.id },
            names = ordered.map { it.name }
        )
        val temporary = this.folder.resolve("$INDEX_FILE.tmp")
        mapper.writeValue(temporary.toFile(), stored)
        try {
            Files.move(temporary, this.folder.resolve(INDEX_FILE), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, this.folder.resolve(INDEX_FILE), StandardCopyOption.REPLACE_EXISTING)
        }
        removeVersions(keep = version)
        return stored
    }

    /**
     * Makes the thumbnails that do not exist yet, [threads] at a time.
     *
     * @return The problem with one of the items for which no thumbnail could be made, if there was any.
     */
    private fun makeThumbnails(items: List<MediaMapItem>, cells: Path, listener: Listener, cancelled: () -> Boolean): String? {
        val next = AtomicInteger(0)
        val done = AtomicInteger(0)
        val problem = AtomicReference<String?>(null)
        val count = this.threads.coerceIn(1, items.size)
        val pool = Executors.newFixedThreadPool(count) { runnable -> Thread(runnable, "media-map-thumbnails").apply { isDaemon = true } }
        try {
            val workers = (0 until count).map { worker ->
                pool.submit {
                    val temporary = cells.resolve(".tmp-$worker.jpg")
                    while (!cancelled()) {
                        val index = next.getAndIncrement()
                        if (index >= items.size) break
                        val item = items[index]
                        try {
                            if (!SAFE_ID.matches(item.id)) throw IOException("The ID of the item cannot be used as a file name.")
                            val cell = cells.resolve("${item.id}.jpg")
                            if (!Files.isRegularFile(cell) || Files.size(cell) == 0L) {
                                Files.deleteIfExists(temporary)
                                this.extractor(item, temporary)
                                if (cancelled()) break
                                if (!Files.isRegularFile(temporary) || readImage(temporary) == null) throw IOException("No picture could be read from the file.")
                                Files.move(temporary, cell, StandardCopyOption.REPLACE_EXISTING)
                            }
                        } catch (e: Exception) {
                            if (cancelled()) break
                            val message = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                            problem.compareAndSet(null, "${item.name}: $message")
                            listener.failed(item, message)
                        } finally {
                            try {
                                Files.deleteIfExists(temporary)
                            } catch (e: IOException) {
                                /* Left for the next build to overwrite. */
                            }
                        }
                        listener.progress(done.incrementAndGet())
                    }
                }
            }
            for (worker in workers) {
                try {
                    worker.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return problem.get()
    }

    /** Removes the thumbnails of items that are no longer part of the collection. */
    private fun removeCellsExcept(cells: Path, items: List<MediaMapItem>) {
        val wanted = items.mapTo(HashSet(items.size * 2)) { "${it.id}.jpg" }
        Files.newDirectoryStream(cells).use { files ->
            for (file in files) {
                if (file.name !in wanted) deleteRecursively(file)
            }
        }
    }

    /** The thumbnail of an item, or null if there is none. A thumbnail that cannot be read is removed, so that the next build makes it again. */
    private fun readCell(cells: Path, item: MediaMapItem): BufferedImage? {
        if (!SAFE_ID.matches(item.id)) return null
        val cell = cells.resolve("${item.id}.jpg")
        if (!Files.isRegularFile(cell)) return null
        val picture = readImage(cell)
        if (picture == null) Files.deleteIfExists(cell)
        return picture
    }

    private fun readImage(file: Path): BufferedImage? = try {
        ImageIO.read(file.toFile())?.takeIf { it.width > 0 && it.height > 0 }
    } catch (e: IOException) {
        null
    }

    /** Removes the folders of all versions but the given one. */
    private fun removeVersions(keep: String?) {
        Files.newDirectoryStream(this.folder).use { entries ->
            for (entry in entries) {
                if (entry.isDirectory() && VERSION_FOLDER.matches(entry.name) && entry.name != keep) deleteRecursively(entry)
            }
        }
    }

    /** A name for a new version that is not in use. */
    private fun newVersion(): String {
        var stamp = System.currentTimeMillis()
        while (true) {
            val name = "v" + java.lang.Long.toString(stamp, 36)
            if (!Files.exists(this.folder.resolve(name))) return name
            stamp++
        }
    }
}
