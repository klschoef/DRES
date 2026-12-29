package dev.dres.api.rest.types.collection

import kotlinx.serialization.Serializable

/** A level of the image pyramid of the map of a media collection. Level 0 has the full resolution; every further level has half the width and height. */
@Serializable
data class ApiMediaMapLevel(
    val level: Int,
    /** Width of the map at this level in pixels. */
    val width: Int,
    /** Height of the map at this level in pixels. */
    val height: Int,
    /** Number of columns of tiles. */
    val tilesX: Int,
    /** Number of rows of tiles. */
    val tilesY: Int
)

/**
 * The map of a media collection: a grid with one thumbnail per video or image. The items are placed in the order of
 * their names, row by row, starting at the bottom left; the item with index i is in column i mod [columns] (from the
 * left) and in row i div [columns] (from the bottom).
 *
 * A map can exist in a second arrangement with the same geometry, in which the items are arranged by the colours of
 * their thumbnails instead ([color]). Its images are asked for with the parameter "arrangement=color".
 */
@Serializable
data class ApiMediaMapInfo(
    val collectionId: String,
    /** Identifies this rendition of the map. It changes whenever the map is generated again. */
    val version: String,
    /** When the map was generated (milliseconds since 1970). */
    val created: Long,
    /** Number of items on the map. */
    val items: Int,
    /** Number of items that have no thumbnail, because no picture could be read from their files. */
    val missing: Int,
    val columns: Int,
    val rows: Int,
    /** Width of a cell in pixels at level 0. */
    val cellWidth: Int,
    /** Height of a cell in pixels at level 0. */
    val cellHeight: Int,
    /** Width of the map in pixels at level 0. */
    val width: Int,
    /** Height of the map in pixels at level 0. */
    val height: Int,
    /** Width and height of a tile in pixels; the tiles at the right and at the bottom edge of a level are smaller. */
    val tileSize: Int,
    /** The levels of the image pyramid. The last one is the overview, which is also available as one image. */
    val levels: List<ApiMediaMapLevel>,
    /** True if the map also exists arranged by colour. */
    val color: Boolean
)

/** State of the generation of a map. */
enum class ApiMediaMapJobState { RUNNING, DONE, FAILED, CANCELLED }

/** The phases of the generation of a map: first one thumbnail per item, then the arrangement of the items by colour, then the image pyramids. */
enum class ApiMediaMapJobPhase { THUMBNAILS, COLORS, TILES }

/** Progress and result of the generation of a map. */
@Serializable
data class ApiMediaMapJob(
    val collectionId: String,
    val state: ApiMediaMapJobState,
    val phase: ApiMediaMapJobPhase,
    /** Number of steps of the current phase that are done. */
    val done: Int,
    /** Number of steps of the current phase. */
    val total: Int,
    /** Number of items for which no thumbnail could be made. */
    val failed: Int,
    /** The first of these items (at most 100 are listed). */
    val issues: List<ApiCollectionIssue>,
    /** Why the generation has failed or was cancelled; for a generation that is done, what the map is lacking, if anything. */
    val message: String?,
    val started: Long,
    val finished: Long?
)

/** The map of a media collection and its generation. */
@Serializable
data class ApiMediaMapStatus(
    val collectionId: String,
    /** Number of videos and images the collection has now. */
    val items: Int,
    /** The map, if one has been generated. */
    val map: ApiMediaMapInfo?,
    /** The generation of the map that is running, or the most recent one since the server was started. */
    val job: ApiMediaMapJob?,
    /** Name of another collection whose map is being generated; only one map is generated at a time. */
    val busy: String?
)

/** Parameters for the generation of a map. */
@Serializable
data class ApiMediaMapRequest(
    /** True to make all thumbnails anew (of videos: at another random position); false to keep the existing ones and only add what is missing. */
    val fresh: Boolean = false
)

/**
 * The names of the items on a map.
 *
 * @param names The names in the order of the cells of the map (the order of the names themselves).
 * @param colorOrder The arrangement by colour: for every cell, the position in [names] of the item that is shown
 * there; null if the map does not exist in that arrangement.
 */
@Serializable
data class ApiMediaMapIndex(val collectionId: String, val version: String, val names: List<String>, val colorOrder: List<Int>?)
