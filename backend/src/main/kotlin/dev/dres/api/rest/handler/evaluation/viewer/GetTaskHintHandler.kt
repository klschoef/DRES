package dev.dres.api.rest.handler.evaluation.viewer

import dev.dres.DRES
import dev.dres.api.rest.KotlinxJsonMapper
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.ViewerInfo
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.template.tasks.ApiHintContent
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.task.ApiContentElement
import dev.dres.api.rest.types.task.ApiContentType
import dev.dres.api.rest.types.template.tasks.ApiHint
import dev.dres.api.rest.types.template.tasks.ApiHintType
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.mgmt.cache.CacheManager
import dev.dres.run.*
import dev.dres.utilities.extensions.*
import io.javalin.http.ContentType
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.firstOrNull
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.util.*
import java.util.zip.GZIPOutputStream

/**
 * A [AbstractEvaluationViewerHandler] that returns the currently active [DbTaskTemplate].
 *
 * If a [DbTask] is being executed, the method returns the [DbTaskTemplate] for that [DbTask].
 * Otherwise, the selected [DbTaskTemplate] is returned (active task vs. task template navigation).
 *
 * Only eligible for [InteractiveRunManager]s.
 *
 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 2.0.0
 */
class GetTaskHintHandler(private val store: TransientEntityStore, private val cache: CacheManager) :
    AbstractEvaluationViewerHandler(), GetRestHandler<ApiHintContent> {

    override val route = "evaluation/{evaluationId}/template/task/{taskTemplateId}/hint"

    companion object {
        /** The number of answers that are kept ready to be sent (see [Prepared]), and their size in bytes all together. */
        private const val MAX_PREPARED = 12
        private const val MAX_PREPARED_BYTES = 96L * 1024L * 1024L

        /** Answers that are shorter than this are not kept compressed (the server does not compress them either). */
        private const val MIN_SIZE_FOR_COMPRESSION = 1500
    }

    /**
     * An answer to a request for a hint as it is sent: its JSON, also compressed.
     *
     * When a task starts, all viewers ask for its hint at the same moment. For a video, answering means reading the
     * clip, encoding it, writing megabytes of JSON and compressing them, and that used to be done for every single
     * viewer. The answer is the same for all of them (and one of a few for participants, who get a hint in parts),
     * so it is prepared once and kept for as long as the task is around.
     *
     * @param json The JSON of the answer (UTF-8).
     * @param gzip [json], compressed; null if the answer is too short for that to pay off.
     */
    private class Prepared(val json: ByteArray, val gzip: ByteArray?) {
        val size: Long
            get() = this.json.size.toLong() + (this.gzip?.size ?: 0)
    }

    /** What is sent, and what the browser is told about keeping it. */
    private class Answer(val prepared: Prepared, val cacheControl: String)

    /** The answers that are kept, by what they hold (evaluation, task and which part of the hint); most recently used last. Guarded by itself. */
    private val prepared = LinkedHashMap<String, Prepared>(16, 0.75f, true)

    /** Makes sure that an answer is only prepared once, however many ask for it at the same time. */
    private val prepareLock = Any()

    /** Set while a hint is loaded, if media of the hint could not be found: what is prepared from it is not kept then. */
    private val incomplete = ThreadLocal<Boolean>()

    @OpenApi(
        summary = "Returns the task hint for the specified task template in the context of the provided evaluation.",
        path = "/api/v2/evaluation/{evaluationId}/template/task/{taskTemplateId}/hint",
        tags = ["Evaluation"],
        operationId = "getHintForTaskTemplateId",
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The ID of the evaluation.", required = true),
            OpenApiParam("taskTemplateId", String::class, "The ID of the task template.", required = true)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiHintContent::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiHintContent {
        val taskTemplateId = ctx.pathParamMap()["taskTemplateId"] ?: throw ErrorStatusException(400, "Parameter 'taskTemplateId' not specified.", ctx)
        val rac = ctx.runActionContext()

        return this.store.transactional(true) {
            val manager = ctx.eligibleManagerForId<RunManager>()

            /* Performs (run manager specific) gate-keeping. */
            manager.executeGatekeeper(ctx, taskTemplateId, rac)

            /* Find template and load hint. */
            val template = manager.evaluation.template.tasks.find { it.id == taskTemplateId } ?: throw ErrorStatusException(404, "Task template not found.", ctx)
            try {
                val visibleUntil = manager.visibleHintTime(ctx, taskTemplateId, rac)
                if (visibleUntil == null) {
                    ctx.header("Cache-Control", "private, max-age=300") //can be cached for 5 minutes, but not by shared caches (access is restricted)
                    template.toTaskHint()
                } else {
                    /* A part of the hint only; it must not be cached, since more of it follows when it is requested again. */
                    ctx.header("Cache-Control", "no-store")
                    if (visibleUntil < 0L) {
                        /* Nothing is displayed yet, so nothing is loaded either. */
                        template.nothingYet()
                    } else {
                        template.toTaskHint().upTo(visibleUntil)
                    }
                }
            } catch (e: FileNotFoundException) {
                throw ErrorStatusException(404, "Query object cache file not found!", ctx)
            } catch (ioe: IOException) {
                throw ErrorStatusException(500, "Exception when reading query object cache file.", ctx)
            }
        }
    }

    /**
     * Answers the request with what [doGet] returns, taken from the answers that have been prepared before wherever
     * possible (see [Prepared]).
     */
    override fun get(ctx: Context) {
        try {
            val answer = this.answer(ctx)
            ctx.header(Header.CACHE_CONTROL, answer.cacheControl)
            ctx.header(Header.VARY, Header.ACCEPT_ENCODING)
            ctx.contentType(ContentType.APPLICATION_JSON)
            val gzip = answer.prepared.gzip
            if (gzip != null && ctx.acceptsGzip()) {
                /* With this header, the server leaves the answer as it is (it would compress it again otherwise). */
                ctx.header(Header.CONTENT_ENCODING, "gzip")
                ctx.result(gzip)
            } else {
                ctx.result(answer.prepared.json)
            }
        } catch (e: ErrorStatusException) {
            ctx.errorResponse(e)
        } catch (e: Exception) {
            ctx.errorResponse(500, e.message ?: "")
        }
    }

    /** True, if whoever has sent the request takes a gzip-compressed answer. */
    private fun Context.acceptsGzip(): Boolean = this.header(Header.ACCEPT_ENCODING)?.split(',')?.any {
        val parts = it.trim().split(';').map { part -> part.trim() }
        parts.first().equals("gzip", ignoreCase = true) && parts.drop(1).none { q -> q.replace(" ", "").equals("q=0", ignoreCase = true) || q.replace(" ", "").equals("q=0.0", ignoreCase = true) }
    } ?: false

    /** Does what [doGet] does, and returns the result as it is sent. */
    private fun answer(ctx: Context): Answer {
        val taskTemplateId = ctx.pathParamMap()["taskTemplateId"] ?: throw ErrorStatusException(400, "Parameter 'taskTemplateId' not specified.", ctx)
        val rac = ctx.runActionContext()

        return this.store.transactional(true) {
            val manager = ctx.eligibleManagerForId<RunManager>()

            /* Performs (run manager specific) gate-keeping. */
            manager.executeGatekeeper(ctx, taskTemplateId, rac)

            /* Find template and load hint. */
            val template = manager.evaluation.template.tasks.find { it.id == taskTemplateId } ?: throw ErrorStatusException(404, "Task template not found.", ctx)
            try {
                val visibleUntil = manager.visibleHintTime(ctx, taskTemplateId, rac)
                when {
                    /* The complete hint. It can be cached for 5 minutes, but not by shared caches (access is restricted). */
                    visibleUntil == null -> Answer(this.prepared("${manager.id}/${template.id}/all") { template.toTaskHint() }, "private, max-age=300")
                    /* Nothing is displayed yet, so nothing is loaded either. */
                    visibleUntil < 0L -> Answer(prepare(template.nothingYet()), "no-store")
                    /* A part of the hint only; it must not be cached, since more of it follows when it is requested again. */
                    else -> {
                        /* What is displayed changes at the times at which a part of the hint begins or ends, and only then. */
                        val steps = template.hints.flatMap { listOfNotNull(it.start ?: 0L, it.end) }.distinct()
                        val reached = steps.count { it * 1000L <= visibleUntil }
                        val part = if (reached == steps.size) "all" else "upto-$reached"
                        Answer(this.prepared("${manager.id}/${template.id}/$part") { template.toTaskHint().upTo(visibleUntil) }, "no-store")
                    }
                }
            } catch (e: FileNotFoundException) {
                throw ErrorStatusException(404, "Query object cache file not found!", ctx)
            } catch (ioe: IOException) {
                throw ErrorStatusException(500, "Exception when reading query object cache file.", ctx)
            }
        }
    }

    /**
     * Returns the answer that is kept under the given key; if there is none, it is prepared from what [load] returns
     * and kept. Requires a transaction (for [load]).
     *
     * @param key What the answer holds.
     * @param load Loads the hint.
     */
    private fun prepared(key: String, load: () -> ApiHintContent): Prepared {
        synchronized(this.prepared) { this.prepared[key] }?.let { return it }
        synchronized(this.prepareLock) {
            synchronized(this.prepared) { this.prepared[key] }?.let { return it }
            val answer: Prepared
            val complete: Boolean
            this.incomplete.set(false)
            try {
                answer = prepare(load())
                /* If media of the hint are missing (not rendered yet?), the answer is not kept: the next request tries again. */
                complete = this.incomplete.get() != true
            } finally {
                this.incomplete.remove()
            }
            if (complete) {
                synchronized(this.prepared) {
                    this.prepared[key] = answer
                    val eldest = this.prepared.entries.iterator()
                    while (eldest.hasNext() && (this.prepared.size > MAX_PREPARED || this.prepared.values.sumOf { it.size } > MAX_PREPARED_BYTES)) {
                        eldest.next()
                        eldest.remove()
                    }
                }
            }
            return answer
        }
    }

    /** Writes the given [ApiHintContent] as it is sent. */
    private fun prepare(content: ApiHintContent): Prepared {
        val json = KotlinxJsonMapper.toJsonString(content, ApiHintContent::class.java).toByteArray(Charsets.UTF_8)
        val gzip = if (json.size >= MIN_SIZE_FOR_COMPRESSION) {
            val out = ByteArrayOutputStream(json.size / 2 + 64)
            GZIPOutputStream(out, 64 * 1024).use { it.write(json) }
            out.toByteArray()
        } else {
            null
        }
        return Prepared(json, gzip)
    }

    /** What somebody gets who asks for the hint before anything of it is displayed: when to ask again. */
    private fun ApiTaskTemplate.nothingYet(): ApiHintContent
        = ApiHintContent(this.id!!, emptyList(), false, this.hints.minOfOrNull { it.start ?: 0L } ?: 0L)

    /**
     * This function executes [RunManager] implementation specific checks and logic that is necessary in the context of this API call.
     *
     * @param ctx [Context]
     * @param taskTemplateId The ID of the task template that is accessed.
     * @param rac [RunActionContext]
     */
    private fun RunManager.executeGatekeeper(ctx: Context, taskTemplateId: String, rac: RunActionContext) {
        when(this) {
            is InteractiveRunManager -> {
                if (!this.runProperties.participantCanView && ctx.isParticipant()) {
                    throw ErrorStatusException(403, "Access Denied", ctx)
                }

                if (ctx.isParticipant() || ctx.isAdmin()) {
                    this.viewerPreparing(taskTemplateId, rac, ViewerInfo(ctx))
                }
                /* Only administrators get to see the hint of a task before that task has been started. */
                if (!ctx.isAdmin() && this.tasks(rac).none { it.taskTemplateId == taskTemplateId }) {
                    throw ErrorStatusException(403, "Access denied; task hint cannot be displayed before the task has been started.", ctx)
                }
                /*
                 * If this is switched off for the evaluation (meant for a competition), participants do not get the
                 * hint of a task before that task is over: whatever their viewer could display, they could also
                 * request directly.
                 */
                if (ctx.isParticipant() && !this.runProperties.participantCanSeeHints && !this.isTaskOver(taskTemplateId, rac)) {
                    throw ErrorStatusException(403, "Access denied; in this evaluation, participants only get the hint of a task after the task has ended.", ctx)
                }
                /* Otherwise, participants get the part of the hint that is displayed already (see visibleHintTime). */
            }
            else -> { /* No op */ }
        }
    }

    /**
     * Determines how much of the hint of a task the caller may get at the moment.
     *
     * Administrators, viewers and judges get the complete hint, and their viewer displays its parts at the right time.
     * Participants could read the parts that are displayed later (e.g., the more detailed texts of a textual task)
     * from the complete hint ahead of time, so they only get what is displayed already: nothing before the task runs,
     * then every part once its time has come, and everything when the task is over.
     *
     * @param ctx [Context]
     * @param taskTemplateId The ID of the task template that is accessed.
     * @param rac [RunActionContext]
     * @return Null, if the caller may get the complete hint. Otherwise the time of the task in milliseconds (since its
     * start, after the countdown) up to which the caller may get the hint; negative, if the task does not run yet.
     */
    private fun RunManager.visibleHintTime(ctx: Context, taskTemplateId: String, rac: RunActionContext): Long? {
        if (this !is InteractiveRunManager || !ctx.isParticipant()) {
            return null
        }
        if (this.isTaskOver(taskTemplateId, rac)) {
            return null
        }
        val running = this.tasks(rac).lastOrNull { it.taskTemplateId == taskTemplateId && it.status == ApiTaskStatus.RUNNING }
        val started = running?.started ?: return -1L
        return System.currentTimeMillis() - started - InteractiveRunManager.COUNTDOWN_DURATION
    }

    /**
     * Returns the part of this [ApiHintContent] that is displayed up to the given time of the task.
     *
     * @param time Time of the task in milliseconds (since its start, after the countdown).
     * @return [ApiHintContent] with the elements up to that time, and the time at which the next element follows.
     */
    private fun ApiHintContent.upTo(time: Long): ApiHintContent {
        val (visible, later) = this.sequence.partition { it.offset * 1000L <= time }
        return this.copy(sequence = visible, nextOffset = later.minOfOrNull { it.offset })
    }

    /**
     * Generates and returns a [ApiHintContent] object to be used by thi RESTful interface. Requires a valid transaction.
     *
     * @return [ApiHintContent]
     *
     * @throws FileNotFoundException
     * @throws IOException
     */
    private fun ApiTaskTemplate.toTaskHint(): ApiHintContent = store.transactional(true){
        val sequence = this.hints.groupBy { it.type }.flatMap { (_, hints) ->
            var index = 0
            hints.sortedBy { it.start ?: 0 }.flatMap {
                val ret = mutableListOf(it.toContentElement())
                if (it.end != null) {
                    if (index == (hints.size - 1)) {
                        ret.add(ApiContentElement(contentType = ret.first().contentType, offset = it.end))
                    } else if ((hints[index + 1].start ?: 0) > it.end) {
                        ret.add(ApiContentElement(contentType = ret.first().contentType, offset = it.end))
                    }
                }
                ++index
                ret
            }
        }
        ApiHintContent(this.id!!, sequence, false)
    }

    private fun ApiHint.toContentElement(): ApiContentElement {

        //TODO find a better place for this lookup
        val item = this.item?.let { item ->
            DbMediaItem.filter { it.mediaItemId eq item.mediaItemId }.firstOrNull()
        }
        val range = if (item?.fps != null) {
            this.range?.toTemporalRange(item.fps!!)
        } else {
            null
        }

        val content = when (this.type) {
            ApiHintType.EMPTY -> ""
            ApiHintType.TEXT -> this.description
            ApiHintType.VIDEO -> {
                val start = range?.start?.toMilliseconds()
                    ?: throw IllegalStateException("ApiHint of type VIDEO is expected to hold a valid start timestamp but doesn't! This is a programmer's error!")
                val end = range.end.toMilliseconds()
                val path = if (item != null) {
                    this@GetTaskHintHandler.cache.asyncPreviewVideo(item, start, end)
                        .get() /* This should return immediately, since the previews have been prepared. */
                } else {
                    val source = DRES.EXTERNAL_ROOT.resolve(
                        this.path
                            ?: throw IllegalStateException("ApiHint of type VIDEO is expected to hold a valid media item or external path but it doesn't! This is a programmer's error!")
                    )
                    this@GetTaskHintHandler.cache.asyncPreviewVideo(source, start, end).get()
                }
                if (Files.exists(path)) {
                    Base64.getEncoder().encodeToString(Files.readAllBytes(path))
                } else {
                    this@GetTaskHintHandler.incomplete.set(true)
                    null
                }
            }
            ApiHintType.IMAGE -> {
                val path = if (item != null) {
                    this@GetTaskHintHandler.cache.asyncPreviewImage(item)
                        .get() /* This should return immediately, since the previews have been prepared. */
                } else {
                    this@GetTaskHintHandler.cache.asyncPreviewImage(
                        DRES.EXTERNAL_ROOT.resolve(
                            this.path
                                ?: throw IllegalStateException("ApiHint of type IMAGE is expected to hold a valid media item or external path but it doesn't! This is a programmer's error!")
                        )
                    ).get()
                }
                if (Files.exists(path)) {
                    if (path.toString().endsWith(".jpg", ignoreCase = true)) {
                        Base64.getEncoder().encodeToString(Files.readAllBytes(path))
                    } else { //should never happen
                        null
                    }
                } else {
                    this@GetTaskHintHandler.incomplete.set(true)
                    null
                }
            }
        }

        val contentType = when (this.type) {
            ApiHintType.EMPTY -> ApiContentType.EMPTY
            ApiHintType.TEXT -> ApiContentType.TEXT
            ApiHintType.VIDEO -> ApiContentType.VIDEO
            ApiHintType.IMAGE -> ApiContentType.IMAGE
        }

        return ApiContentElement(contentType = contentType, content = content, offset = this.start ?: 0L)
    }
}
