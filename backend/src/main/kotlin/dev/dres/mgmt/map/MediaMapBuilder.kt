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
 * A map can exist in a second arrangement, in which the items are not in the order of their names but arranged by
 * the colours of their thumbnails (see [GridSorter]). It has the same geometry and images of its own.
 *
 * @param version Identifies this rendition of the map; the name of the folder that holds its images.
 * @param missing The number of items that have no thumbnail (their cells are empty frames).
 * @param ids The IDs of the items in the order of their cells.
 * @param names The names of the items in the order of their cells.
 * @param colorOrder The arrangement by colour: for every cell, the position in [ids] of the item that is shown
 * there; null if the map does not exist in that arrangement.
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
    val names: List<String> = emptyList(),
    val colorOrder: List<Int>? = null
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

    /** True if [colorOrder] puts every item of the map into exactly one cell. */
    fun hasColorOrder(): Boolean = this.colorOrder?.let { MediaMapBuilder.isRearrangement(it, this.ids.size) } ?: false
}

/**
 * Arranges the items of a map by vectors that describe them, so that similar items are close to each other.
 */
fun interface MediaMapArranger {
    /**
     * @param layout The grid of the map; the cells 0 until layout.count are filled.
     * @param vectors The vectors of the items, one after the other.
     * @param dimensions The number of values of a vector.
     * @param seed The same seed gives the same arrangement for the same vectors.
     * @param progress Called now and then with how much of the work is done, as a part of a total.
     * @param cancelled Asked now and then; the work ends with a [MediaMapBuilder.CancelledException] soon after it returns true.
     * @return For every cell, the number of the item that goes there.
     */
    fun arrange(layout: MediaMapLayout, vectors: FloatArray, dimensions: Int, seed: Long, progress: (done: Int, total: Int) -> Unit, cancelled: () -> Boolean): IntArray
}

/**
 * Builds the map of a media collection in a folder of its own:
 *
 *     cells/<id of media item>.jpg       the thumbnail of every item; kept, so that an update only needs the new items
 *     <version>/overview.jpg             the map as one image
 *     <version>/tiles/<level>/...        the image pyramid (see [MediaMapRenderer])
 *     <version>/color/overview.jpg, ...  the same for the arrangement by colour
 *     map.json                           the index (see [StoredMap]); written last, it names the version that is in use
 *
 * A build that is interrupted leaves the thumbnails it has made, so the next one carries on from there, and it
 * leaves the map that was there before as it was.
 *
 * @param folder The folder of the map.
 * @param extractor Writes the thumbnail of an item to the given file, as a JPEG; throws if it cannot.
 * @param threads The number of thumbnails that are made at the same time.
 * @param arranger Makes the second arrangement of the map, by the colours of the thumbnails; null for a map
 * without it.
 */
class MediaMapBuilder(
    private val folder: Path,
    private val extractor: (MediaMapItem, Path) -> Unit,
    private val threads: Int = defaultThreads(),
    private val arranger: MediaMapArranger? = BY_COLOR
) {
    companion object {
        const val INDEX_FILE = "map.json"
        const val CELLS_FOLDER = "cells"

        /** The folder of the images of the arrangement by colour, within the folder of a version. */
        const val COLOR_FOLDER = "color"

        /**
         * Arranges the items by colour with [GridSorter]. The radius shrinks more slowly than in the paper and
         * every item is moved twice per pass: a better order for a few seconds more.
         */
        val BY_COLOR = MediaMapArranger { layout, vectors, dimensions, seed, progress, cancelled ->
            val sorter = GridSorter(layout.columns, layout.rows, layout.count, dimensions, vectors, seed, candidates = 9, decay = 0.97, samples = 2.0)
            val passes = sorter.passes
            try {
                sorter.sort({ progress(it, passes) }, cancelled)
            } catch (e: GridSorter.CancelledException) {
                throw CancelledException()
            }
        }

        /** True if the given list names every number below count exactly once. */
        fun isRearrangement(order: List<Int>, count: Int): Boolean {
            if (order.size != count) return false
            val seen = BooleanArray(count)
            for (value in order) {
                if (value < 0 || value >= count || seen[value]) return false
                seen[value] = true
            }
            return true
        }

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
                if (stored.layout() == null || !VERSION_FOLDER.matches(stored.version)
                    || !Files.isRegularFile(folder.resolve(stored.version).resolve(MediaMapRenderer.OVERVIEW_FILE))) {
                    null
                } else if (stored.colorOrder != null && !(stored.hasColorOrder()
                            && Files.isRegularFile(folder.resolve(stored.version).resolve(COLOR_FOLDER).resolve(MediaMapRenderer.OVERVIEW_FILE)))) {
                    stored.copy(colorOrder = null) /* The map as such is fine; it is shown without the arrangement by colour. */
                } else {
                    stored
                }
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

    /** The phases of a build: the thumbnails, the arrangement by colour, the images of the map. */
    enum class Phase { THUMBNAILS, COLORS, TILES }

    /** Follows a build. The methods are called from several threads. */
    interface Listener {
        /** A phase begins; it has the given number of steps. */
        fun phase(phase: Phase, steps: Int) {}

        /** The given number of steps of the current phase are done. */
        fun progress(done: Int) {}

        /** No thumbnail could be made for an item. */
        fun failed(item: MediaMapItem, problem: String) {}

        /** Something has gone wrong that does not keep the map from being built, but leaves it without a part. */
        fun note(message: String) {}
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

        /* 2. The second arrangement of the items: by the colours of their thumbnails. Without it, the map is still a map. */
        var colorOrder: IntArray? = null
        if (this.arranger != null) {
            listener.phase(Phase.COLORS, 2 * ordered.size)
            try {
                colorOrder = arrangeByColor(this.arranger, ordered, cells, layout, collectionId, listener, cancelled)
            } catch (e: CancelledException) {
                throw e
            } catch (e: Throwable) {
                if (cancelled()) throw CancelledException()
                listener.note("The arrangement by colour could not be made (${e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName}); the map only exists in the order of the names.")
            }
        }

        /* 3. The image pyramids, in a folder of their own. */
        val version = newVersion()
        val target = this.folder.resolve(version)
        val missing = HashSet<Int>()
        val renderer = MediaMapRenderer(layout, { index ->
            val picture = readCell(cells, ordered[index])
            if (picture == null) missing.add(index)
            picture
        })
        val colorRenderer = colorOrder?.let { order -> MediaMapRenderer(layout, { cell -> readCell(cells, ordered[order[cell]]) }) }
        listener.phase(Phase.TILES, renderer.steps + (colorRenderer?.steps ?: 0))
        try {
            renderer.render(target, { listener.progress(it) }, cancelled)
            colorRenderer?.render(target.resolve(COLOR_FOLDER), { listener.progress(renderer.steps + it) }, cancelled)
        } catch (e: MediaMapRenderer.CancelledException) {
            deleteRecursively(target)
            throw CancelledException()
        } catch (e: Throwable) {
            deleteRecursively(target)
            throw e
        }

        /* 4. The index; from the moment it is in place, the new version is the map. */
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
            names = ordered.map { it.name },
            colorOrder = colorOrder?.toList()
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
        val done = AtomicInteger(0)
        val problem = AtomicReference<String?>(null)
        inParallel(items.size, cancelled) { worker, index ->
            val temporary = cells.resolve(".tmp-$worker.jpg")
            val item = items[index]
            try {
                if (!SAFE_ID.matches(item.id)) throw IOException("The ID of the item cannot be used as a file name.")
                val cell = cells.resolve("${item.id}.jpg")
                if (!Files.isRegularFile(cell) || Files.size(cell) == 0L) {
                    Files.deleteIfExists(temporary)
                    this.extractor(item, temporary)
                    if (cancelled()) return@inParallel
                    if (!Files.isRegularFile(temporary) || readImage(temporary) == null) throw IOException("No picture could be read from the file.")
                    Files.move(temporary, cell, StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (e: Exception) {
                if (cancelled()) return@inParallel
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
        return problem.get()
    }

    /**
     * Arranges the items by the colours of their thumbnails (see [MediaMapColors]). Items without thumbnail count
     * as having the colour of the empty frame that is drawn for them, so they end up together.
     *
     * @return For every cell, the position of the item that goes there.
     */
    private fun arrangeByColor(arranger: MediaMapArranger, items: List<MediaMapItem>, cells: Path, layout: MediaMapLayout, collectionId: String, listener: Listener, cancelled: () -> Boolean): IntArray {
        val dimensions = MediaMapColors.DIMENSIONS
        val vectors = FloatArray(items.size * dimensions)
        val done = AtomicInteger(0)
        inParallel(items.size, cancelled) { _, index ->
            val picture = readCell(cells, items[index])
            if (picture != null) {
                MediaMapColors.describe(picture, vectors, index * dimensions)
            } else {
                MediaMapColors.describe(MediaMapRenderer.MISSING_FILL, vectors, index * dimensions)
            }
            listener.progress(done.incrementAndGet())
        }
        if (cancelled()) throw CancelledException()
        /* The same collection with the same thumbnails is always arranged in the same way. */
        val order = arranger.arrange(layout, vectors, dimensions, collectionId.hashCode().toLong(), { part, total ->
            listener.progress(items.size + (items.size.toLong() * part.coerceIn(0, total) / total.coerceAtLeast(1)).toInt())
        }, cancelled)
        check(isRearrangement(order.asList(), items.size)) { "the arrangement does not hold every item once" }
        return order
    }

    /**
     * Runs the given action for every number below [size], [threads] at a time. No further actions are started
     * once the work has been cancelled. An exception of an action ends the work and is thrown.
     *
     * @param action Receives the number of the worker that runs it (each worker runs one action at a time) and the number to work on.
     */
    private fun inParallel(size: Int, cancelled: () -> Boolean, action: (worker: Int, index: Int) -> Unit) {
        val next = AtomicInteger(0)
        val count = this.threads.coerceIn(1, size.coerceAtLeast(1))
        val pool = Executors.newFixedThreadPool(count) { runnable -> Thread(runnable, "media-map-builder").apply { isDaemon = true } }
        try {
            val workers = (0 until count).map { worker ->
                pool.submit {
                    while (!cancelled()) {
                        val index = next.getAndIncrement()
                        if (index >= size) break
                        action(worker, index)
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
