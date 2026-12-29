package dev.dres.api.rest.handler.collection

import dev.dres.api.rest.handler.DeleteRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.collection.ApiMediaMapIndex
import dev.dres.api.rest.types.collection.ApiMediaMapRequest
import dev.dres.api.rest.types.collection.ApiMediaMapStatus
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.mgmt.map.MediaMap
import dev.dres.mgmt.map.MediaMapArrangement
import dev.dres.mgmt.map.MediaMapManager
import dev.dres.utilities.extensions.errorResponse
import dev.dres.utilities.extensions.sendFile
import io.javalin.http.Context
import io.javalin.openapi.*
import java.nio.file.Files
import java.nio.file.Path

/** Returns the map of a media collection, if there is one, and the state of its generation. */
class CollectionMapStatusHandler : AbstractCollectionHandler(), GetRestHandler<ApiMediaMapStatus> {
    override val route: String = "collection/{collectionId}/map/status"

    @OpenApi(
        summary = "Returns the map of a media collection (a grid with one thumbnail per video or image), if one has been generated, and the progress of its generation.",
        path = "/api/v2/collection/{collectionId}/map/status",
        pathParams = [OpenApiParam("collectionId", String::class, "Collection ID", required = true)],
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.GET],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiMediaMapStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doGet(ctx: Context): ApiMediaMapStatus =
        MediaMapManager.status(collectionId(ctx)) ?: throw ErrorStatusException(404, "Collection not found.", ctx)
}

/** Starts generating the map of a media collection. The generation runs in the background. */
class GenerateCollectionMapHandler : AbstractCollectionHandler(), PostRestHandler<ApiMediaMapStatus> {
    override val route: String = "collection/{collectionId}/map/generate"

    @OpenApi(
        summary = "Starts generating the map of a media collection: one thumbnail per video or image, put together to an image pyramid. Runs in the background; only one map is generated at a time.",
        path = "/api/v2/collection/{collectionId}/map/generate",
        pathParams = [OpenApiParam("collectionId", String::class, "Collection ID", required = true)],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiMediaMapRequest::class)]),
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.POST],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiMediaMapStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("409", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): ApiMediaMapStatus {
        val request = if (ctx.body().isBlank()) {
            ApiMediaMapRequest()
        } else try {
            ctx.bodyAsClass(ApiMediaMapRequest::class.java)
        } catch (e: Exception) {
            throw ErrorStatusException(400, "Invalid request.", ctx)
        }
        return try {
            MediaMapManager.generate(collectionId(ctx), request.fresh)
        } catch (e: IllegalArgumentException) {
            throw ErrorStatusException(400, e.message ?: "The map cannot be generated.", ctx)
        } catch (e: IllegalStateException) {
            throw ErrorStatusException(409, e.message ?: "A map is being generated already.", ctx)
        }
    }
}

/** Stops the generation of the map of a media collection. */
class CancelCollectionMapHandler : AbstractCollectionHandler(), PostRestHandler<ApiMediaMapStatus> {
    override val route: String = "collection/{collectionId}/map/cancel"

    @OpenApi(
        summary = "Stops the generation of the map of a media collection. The thumbnails that have been made are kept, so that a later generation carries on from there.",
        path = "/api/v2/collection/{collectionId}/map/cancel",
        pathParams = [OpenApiParam("collectionId", String::class, "Collection ID", required = true)],
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.POST],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiMediaMapStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPost(ctx: Context): ApiMediaMapStatus {
        val collectionId = collectionId(ctx)
        MediaMapManager.cancel(collectionId)
        return MediaMapManager.status(collectionId) ?: throw ErrorStatusException(404, "Collection not found.", ctx)
    }
}

/** Deletes the map of a media collection. */
class DeleteCollectionMapHandler : AbstractCollectionHandler(), DeleteRestHandler<SuccessStatus> {
    override val route: String = "collection/{collectionId}/map"

    @OpenApi(
        summary = "Deletes the map of a media collection together with its thumbnails.",
        path = "/api/v2/collection/{collectionId}/map",
        pathParams = [OpenApiParam("collectionId", String::class, "Collection ID", required = true)],
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.DELETE],
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("409", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doDelete(ctx: Context): SuccessStatus {
        val deleted = try {
            MediaMapManager.delete(collectionId(ctx))
        } catch (e: IllegalStateException) {
            throw ErrorStatusException(409, e.message ?: "The map is being generated.", ctx)
        }
        if (!deleted) throw ErrorStatusException(404, "The collection has no map.", ctx)
        return SuccessStatus("The map has been deleted.")
    }
}

/** Returns the names of the items on the map of a media collection, in the order of their cells. */
class CollectionMapIndexHandler : AbstractCollectionHandler(), GetRestHandler<ApiMediaMapIndex> {
    override val route: String = "collection/{collectionId}/map/index"

    @OpenApi(
        summary = "Returns the names of the items on the map of a media collection, in the order of their cells (row by row, starting at the bottom left), and where each of them is in the arrangement by colour, if the map has one.",
        path = "/api/v2/collection/{collectionId}/map/index",
        pathParams = [OpenApiParam("collectionId", String::class, "Collection ID", required = true)],
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.GET],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiMediaMapIndex::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doGet(ctx: Context): ApiMediaMapIndex {
        val map = MediaMapManager.map(collectionId(ctx)) ?: throw ErrorStatusException(404, "The collection has no map.", ctx)
        return ApiMediaMapIndex(map.collectionId, map.version, map.stored.names, if (map.hasColor) map.stored.colorOrder else null)
    }
}

/**
 * Base class of the handlers that send the images of a map.
 *
 * The address of an image should carry the version of the map as query parameter "v". An image that is asked for
 * with the version that is in use never changes and may be kept by the browser; without it, the browser has to ask
 * again every time.
 *
 * The query parameter "arrangement" chooses between the map in the order of the names ("name", the default) and the
 * map arranged by colour ("color").
 */
abstract class AbstractCollectionMapImageHandler : AbstractCollectionHandler(), GetRestHandler<Any> {

    /** Resolves the file to send. */
    protected abstract fun file(map: MediaMap, arrangement: MediaMapArrangement, ctx: Context): Path?

    override fun get(ctx: Context) {
        val map = MediaMapManager.map(collectionId(ctx))
        val arrangement = MediaMapArrangement.parse(ctx.queryParam("arrangement"))
        val file = if (map != null && arrangement != null) file(map, arrangement, ctx) else null
        if (map == null || file == null || !Files.isRegularFile(file)) {
            ctx.header("Cache-Control", "no-store")
            ctx.errorResponse(404, "The collection has no such map image.")
            return
        }
        if (ctx.queryParam("v") == map.version) {
            ctx.header("Cache-Control", "private, max-age=31536000, immutable")
        } else {
            ctx.header("Cache-Control", "no-store")
        }
        ctx.sendFile(file)
    }

    override fun doGet(ctx: Context): Any = throw UnsupportedOperationException("The images of a map are sent by get().")
}

/** Sends the map of a media collection as one image. */
class CollectionMapOverviewHandler : AbstractCollectionMapImageHandler() {
    override val route: String = "collection/{collectionId}/map/overview"

    @OpenApi(
        summary = "Returns the map of a media collection as one image (the last level of its image pyramid).",
        path = "/api/v2/collection/{collectionId}/map/overview",
        pathParams = [OpenApiParam("collectionId", String::class, "Collection ID", required = true)],
        queryParams = [
            OpenApiParam("v", String::class, "The version of the map; an image that is asked for with the version in use may be cached.", required = false),
            OpenApiParam("arrangement", String::class, "The arrangement of the map: 'name' (the default) or 'color'.", required = false)
        ],
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.GET],
        responses = [
            OpenApiResponse("200", [OpenApiContent(type = "image/jpeg")]),
            OpenApiResponse("401"),
            OpenApiResponse("404")
        ]
    )
    override fun get(ctx: Context) = super.get(ctx)

    override fun file(map: MediaMap, arrangement: MediaMapArrangement, ctx: Context): Path? = map.overview(arrangement)
}

/** Sends a tile of the map of a media collection. */
class CollectionMapTileHandler : AbstractCollectionMapImageHandler() {
    override val route: String = "collection/{collectionId}/map/tile/{level}/{x}/{y}"

    @OpenApi(
        summary = "Returns a tile of the map of a media collection.",
        path = "/api/v2/collection/{collectionId}/map/tile/{level}/{x}/{y}",
        pathParams = [
            OpenApiParam("collectionId", String::class, "Collection ID", required = true),
            OpenApiParam("level", Int::class, "Level of the image pyramid; 0 is the full resolution.", required = true),
            OpenApiParam("x", Int::class, "Column of the tile, from the left.", required = true),
            OpenApiParam("y", Int::class, "Row of the tile, from the top.", required = true)
        ],
        queryParams = [
            OpenApiParam("v", String::class, "The version of the map; an image that is asked for with the version in use may be cached.", required = false),
            OpenApiParam("arrangement", String::class, "The arrangement of the map: 'name' (the default) or 'color'.", required = false)
        ],
        tags = ["Collection"],
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.GET],
        responses = [
            OpenApiResponse("200", [OpenApiContent(type = "image/jpeg")]),
            OpenApiResponse("401"),
            OpenApiResponse("404")
        ]
    )
    override fun get(ctx: Context) = super.get(ctx)

    override fun file(map: MediaMap, arrangement: MediaMapArrangement, ctx: Context): Path? {
        val parameters = ctx.pathParamMap()
        val level = parameters["level"]?.toIntOrNull() ?: return null
        val x = parameters["x"]?.toIntOrNull() ?: return null
        val y = parameters["y"]?.toIntOrNull() ?: return null
        return map.tile(arrangement, level, x, y)
    }
}
