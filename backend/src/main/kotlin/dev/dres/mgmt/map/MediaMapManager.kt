package dev.dres.mgmt.map

import dev.dres.api.rest.types.collection.*
import dev.dres.data.model.media.CollectionId
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.media.DbMediaType
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.and
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.or
import kotlinx.dnq.query.query
import kotlinx.dnq.query.size
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KProperty1

/**
 * The ways the items of a map are arranged: in the order of their names, or by the colours of their thumbnails.
 */
enum class MediaMapArrangement {
    NAME, COLOR;

    companion object {
        /** The arrangement with the given name (as in the address of an image); the order of the names if there is none; null for a name that is not known. */
        fun parse(name: String?): MediaMapArrangement? = when (name?.trim()?.lowercase()) {
            null, "", "name" -> NAME
            "color", "colour" -> COLOR
            else -> null
        }
    }
}

/**
 * A map of a media collection that can be shown: its index and where its images are.
 */
class MediaMap(val stored: StoredMap, val layout: MediaMapLayout, private val folder: Path) {

    /** The position of every item on the map (the index of its cell), by the ID of the item. */
    private val positions: Map<String, Int> = HashMap<String, Int>(stored.ids.size * 2).apply {
        stored.ids.forEachIndexed { index, id -> put(id, index) }
    }

    /** The cell of every item in the arrangement by colour, by its cell in the order of the names; null if the map has no such arrangement. */
    private val colorCells: IntArray? = stored.colorOrder?.takeIf { stored.hasColorOrder() }?.let { order ->
        IntArray(order.size).also { cells -> order.forEachIndexed { cell, item -> cells[item] = cell } }
    }

    val collectionId: CollectionId get() = this.stored.collectionId
    val version: String get() = this.stored.version

    /** True if the map also exists arranged by colour. */
    val hasColor: Boolean get() = this.colorCells != null

    /** The index of the cell of the media item with the given ID, or null if the item is not on the map. */
    fun indexOf(mediaItemId: String): Int? = this.positions[mediaItemId]

    /** The index of the cell of the media item with the given ID in the arrangement by colour; null if the item is not on the map or the map has no such arrangement. */
    fun colorIndexOf(mediaItemId: String): Int? {
        val cells = this.colorCells ?: return null
        return this.positions[mediaItemId]?.let { cells[it] }
    }

    /** The folder with the images of the given arrangement; null if the map does not exist in that arrangement. */
    private fun images(arrangement: MediaMapArrangement): Path? = when (arrangement) {
        MediaMapArrangement.NAME -> this.folder.resolve(this.stored.version)
        MediaMapArrangement.COLOR -> if (this.hasColor) this.folder.resolve(this.stored.version).resolve(MediaMapBuilder.COLOR_FOLDER) else null
    }

    /** The file of the overview image; null if the map does not exist in the given arrangement. */
    fun overview(arrangement: MediaMapArrangement = MediaMapArrangement.NAME): Path? = images(arrangement)?.resolve(MediaMapRenderer.OVERVIEW_FILE)

    /** The file of a tile, or null if the map has no such tile. */
    fun tile(arrangement: MediaMapArrangement, level: Int, x: Int, y: Int): Path? {
        val entry = this.layout.levels.getOrNull(level) ?: return null
        if (!entry.contains(x, y)) return null
        return images(arrangement)?.resolve(MediaMapRenderer.tilePath(level, x, y))
    }

    fun toApi() = ApiMediaMapInfo(
        collectionId = this.stored.collectionId,
        version = this.stored.version,
        created = this.stored.created,
        items = this.stored.ids.size,
        missing = this.stored.missing,
        columns = this.layout.columns,
        rows = this.layout.rows,
        cellWidth = this.layout.cellWidth,
        cellHeight = this.layout.cellHeight,
        width = this.layout.width,
        height = this.layout.height,
        tileSize = this.layout.tileSize,
        levels = this.layout.levels.map { ApiMediaMapLevel(it.level, it.width, it.height, it.tilesX, it.tilesY) },
        color = this.hasColor
    )
}

/**
 * Manages the maps of the media collections: a map is a grid with one thumbnail per video or image of a collection,
 * stored as an image pyramid (see [MediaMapLayout], [MediaMapBuilder]). Generating a map takes a while, since a
 * frame has to be read from every video; it runs in the background, one map at a time.
 */
object MediaMapManager {

    private val logger = LoggerFactory.getLogger(this.javaClass)

    /** At most this many items without thumbnail are listed by name (the total is always reported). */
    private const val MAX_ISSUES = 100

    private lateinit var store: TransientEntityStore

    /** The folder that holds the maps, one folder per collection. */
    private lateinit var root: Path

    /** Provides what makes the thumbnails for a generation; it is asked whether the generation has been cancelled. */
    private lateinit var thumbnails: (cancelled: () -> Boolean) -> ThumbnailSource

    /** The maps that have been read from disk, by collection. */
    private val maps = ConcurrentHashMap<CollectionId, MediaMap>()

    /** The most recent generation per collection (running or finished). */
    private val jobs = ConcurrentHashMap<CollectionId, Job>()

    /** The generation that is running, if any. Guarded by [lock]. */
    private var running: Job? = null

    private val lock = Any()

    /**
     * @param store The [TransientEntityStore] with the media collections.
     * @param root The folder that holds the maps.
     * @param ffmpegPath Provides the folder that contains the FFmpeg binary.
     * @param thumbnails Makes the thumbnails; by default with FFmpeg (replaced in tests).
     */
    fun init(
        store: TransientEntityStore,
        root: Path,
        ffmpegPath: () -> Path,
        thumbnails: (cancelled: () -> Boolean) -> ThumbnailSource = { cancelled -> FfmpegThumbnailExtractor(ffmpegPath(), cancelled = cancelled) }
    ) {
        this.store = store
        this.root = root
        this.thumbnails = thumbnails
        this.maps.clear()
        this.jobs.clear()
    }

    /** Mutable state of a generation; read through [toApi]. */
    private class Job(val collectionId: CollectionId, val collectionName: String) : MediaMapBuilder.Listener {
        @Volatile var state = ApiMediaMapJobState.RUNNING
        @Volatile var phase = ApiMediaMapJobPhase.THUMBNAILS
        @Volatile var done = 0
        @Volatile var total = 0
        @Volatile var message: String? = null
        @Volatile var note: String? = null
        @Volatile var cancelled = false
        @Volatile var finished: Long? = null
        val started = System.currentTimeMillis()
        val failed = AtomicInteger(0)
        val issues: MutableList<ApiCollectionIssue> = Collections.synchronizedList(ArrayList())

        override fun phase(phase: MediaMapBuilder.Phase, steps: Int) {
            this.done = 0
            this.total = steps
            this.phase = when (phase) {
                MediaMapBuilder.Phase.THUMBNAILS -> ApiMediaMapJobPhase.THUMBNAILS
                MediaMapBuilder.Phase.COLORS -> ApiMediaMapJobPhase.COLORS
                MediaMapBuilder.Phase.TILES -> ApiMediaMapJobPhase.TILES
            }
        }

        override fun note(message: String) {
            this.note = message
        }

        override fun progress(done: Int) {
            if (done > this.done) this.done = done /* Reports of several threads may arrive out of order. */
        }

        override fun failed(item: MediaMapItem, problem: String) {
            this.failed.incrementAndGet()
            synchronized(this.issues) {
                if (this.issues.size < MAX_ISSUES) this.issues.add(ApiCollectionIssue(item.name, item.file.toString(), problem))
            }
        }

        fun toApi() = ApiMediaMapJob(
            collectionId = this.collectionId,
            state = this.state,
            phase = this.phase,
            done = this.done,
            total = this.total,
            failed = this.failed.get(),
            issues = synchronized(this.issues) { this.issues.toList() },
            message = this.message,
            started = this.started,
            finished = this.finished
        )
    }

    /** The folder of the map of a collection, or null if the ID cannot be used as the name of a folder. */
    private fun folder(collectionId: CollectionId): Path? =
        if (MediaMapBuilder.SAFE_ID.matches(collectionId)) this.root.resolve(collectionId) else null

    /** The map of the given collection, or null if it has none. */
    fun map(collectionId: CollectionId): MediaMap? = this.maps.compute(collectionId) { id, known ->
        known ?: run {
            val folder = folder(id)
            val stored = folder?.let { MediaMapBuilder.read(it) }
            val layout = stored?.layout()
            if (folder != null && stored != null && layout != null && stored.collectionId == id) MediaMap(stored, layout, folder) else null
        }
    }

    /** True while the map of the given collection is being generated. */
    fun isGenerating(collectionId: CollectionId): Boolean = this.jobs[collectionId]?.state == ApiMediaMapJobState.RUNNING

    /**
     * Returns the map of the given collection and the state of its generation.
     *
     * @return [ApiMediaMapStatus] or null, if the collection does not exist.
     */
    fun status(collectionId: CollectionId): ApiMediaMapStatus? {
        val items = this.store.transactional(true) {
            val collection = DbMediaCollection.query(DbMediaCollection::id eq collectionId).firstOrNull() ?: return@transactional null
            /* The type that is expected tells the property from the method of the same name. */
            val type: KProperty1<DbMediaItem, DbMediaType> = DbMediaItem::type
            DbMediaItem.query(
                (DbMediaItem::collection eq collection) and ((type eq DbMediaType.VIDEO) or (type eq DbMediaType.IMAGE))
            ).size()
        } ?: return null
        return status(collectionId, items)
    }

    private fun status(collectionId: CollectionId, items: Int): ApiMediaMapStatus {
        val other = synchronized(this.lock) { this.running }?.takeIf { it.collectionId != collectionId }
        return ApiMediaMapStatus(
            collectionId = collectionId,
            items = items,
            map = map(collectionId)?.toApi(),
            job = this.jobs[collectionId]?.toApi(),
            busy = other?.collectionName
        )
    }

    /**
     * Starts generating the map of the given collection in the background. Progress can be followed with [status].
     *
     * @param fresh True to make all thumbnails anew; false to keep the existing ones and only add what is missing.
     * @throws IllegalArgumentException If the collection does not exist or has no videos or images.
     * @throws IllegalStateException If a map is being generated already.
     */
    fun generate(collectionId: CollectionId, fresh: Boolean): ApiMediaMapStatus {
        val folder = folder(collectionId) ?: throw IllegalArgumentException("Collection $collectionId not found.")
        var name = ""
        val items = this.store.transactional(true) {
            val collection = DbMediaCollection.query(DbMediaCollection::id eq collectionId).firstOrNull() ?: return@transactional null
            name = collection.name
            val base = collection.path
            collection.items.asSequence().mapNotNull { item ->
                val video = item.type == DbMediaType.VIDEO
                if (video || item.type == DbMediaType.IMAGE) {
                    MediaMapItem(item.id, item.name, video, Paths.get(base, item.location), item.durationMs)
                } else {
                    null
                }
            }.toList()
        } ?: throw IllegalArgumentException("Collection $collectionId not found.")
        require(items.isNotEmpty()) { "The collection has no videos or images." }
        require(items.size <= MediaMapLayout.MAX_ITEMS) { "The collection has too many items for a map." }

        val job = Job(collectionId, name)
        synchronized(this.lock) {
            val current = this.running
            check(current == null) {
                if (current?.collectionId == collectionId) "The map of this collection is being generated already."
                else "The map of collection '${current?.collectionName}' is being generated; only one map can be generated at a time."
            }
            this.running = job
            this.jobs[collectionId] = job
        }

        Thread({
            var result = ApiMediaMapJobState.FAILED
            var extractor: ThumbnailSource? = null
            try {
                extractor = this.thumbnails { job.cancelled }
                MediaMapBuilder(folder, extractor::extract).build(collectionId, items, fresh, job) { job.cancelled }
                job.note?.let {
                    logger.warn("Map of collection $collectionId: $it")
                    job.message = it
                }
                result = ApiMediaMapJobState.DONE
            } catch (e: MediaMapBuilder.CancelledException) {
                job.message = "The generation has been cancelled. The thumbnails that have been made are kept."
                result = ApiMediaMapJobState.CANCELLED
            } catch (e: Throwable) {
                logger.error("The map of collection $collectionId could not be generated.", e)
                job.message = "The map could not be generated: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                extractor?.close()
                this.maps.remove(collectionId) /* Read again when it is asked for. */
                job.finished = System.currentTimeMillis()
                synchronized(this.lock) {
                    if (this.running === job) this.running = null
                }
                job.state = result /* Last, so that whoever sees the end also sees the new map and can start again. */
            }
        }, "media-map-$collectionId").apply { isDaemon = true }.start()

        return status(collectionId, items.size)
    }

    /**
     * Asks the generation of the map of the given collection to stop.
     *
     * @return True if a generation was running.
     */
    fun cancel(collectionId: CollectionId): Boolean {
        val job = this.jobs[collectionId] ?: return false
        if (job.state != ApiMediaMapJobState.RUNNING) return false
        job.cancelled = true
        return true
    }

    /**
     * Deletes the map of the given collection with its thumbnails.
     *
     * @return True if there was something to delete.
     * @throws IllegalStateException If the map is being generated.
     */
    fun delete(collectionId: CollectionId): Boolean {
        val folder = folder(collectionId) ?: return false
        synchronized(this.lock) {
            check(this.running?.collectionId != collectionId) { "The map is being generated. Cancel the generation first." }
            val existed = Files.exists(folder)
            MediaMapBuilder.deleteRecursively(folder)
            this.maps.remove(collectionId)
            this.jobs.remove(collectionId)
            return existed
        }
    }

    /**
     * To be called when a collection has been deleted: stops the generation of its map and removes the map.
     */
    fun collectionDeleted(collectionId: CollectionId) {
        if (!this::root.isInitialized) return
        val job = this.jobs[collectionId]
        if (job != null && job.state == ApiMediaMapJobState.RUNNING) {
            job.cancelled = true
            val deadline = System.currentTimeMillis() + 10_000L
            while (job.state == ApiMediaMapJobState.RUNNING && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
        }
        try {
            delete(collectionId)
        } catch (e: Exception) {
            logger.warn("The map of the deleted collection $collectionId could not be removed.", e)
        }
    }
}
