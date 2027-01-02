package dev.dres.api.rest

import dev.dres.DRES
import dev.dres.api.rest.handler.*
import dev.dres.api.rest.handler.collection.*
import dev.dres.api.rest.handler.download.EvaluationDownloadHandler
import dev.dres.api.rest.handler.download.EvaluationTemplateDownloadHandler
import dev.dres.api.rest.handler.download.ScoreDownloadHandler
import dev.dres.api.rest.handler.evaluation.admin.*
import dev.dres.api.rest.handler.evaluation.client.ClientListEvaluationsHandler
import dev.dres.api.rest.handler.evaluation.client.ClientTaskInfoHandler
import dev.dres.api.rest.handler.evaluation.scores.*
import dev.dres.api.rest.handler.evaluation.team.CreateTeamHandler
import dev.dres.api.rest.handler.evaluation.team.ListAllTeamsHandler
import dev.dres.api.rest.handler.evaluation.team.UpdateTeamHandler
import dev.dres.api.rest.handler.evaluation.viewer.*
import dev.dres.api.rest.handler.judgement.*
import dev.dres.api.rest.handler.log.QueryLogHandler
import dev.dres.api.rest.handler.log.ResultLogHandler
import dev.dres.api.rest.handler.preview.*
import dev.dres.api.rest.handler.scores.ListEvaluationScoreHandler
import dev.dres.api.rest.handler.submission.ListSubmissionLogHandler
import dev.dres.api.rest.handler.submission.ViewAnswerSetHandler
import dev.dres.api.rest.handler.submission.ViewSubmissionLogEntryHandler
import dev.dres.api.rest.handler.submission.SubmissionHandler
import dev.dres.api.rest.handler.system.CurrentTimeHandler
import dev.dres.api.rest.handler.system.InfoHandler
import dev.dres.api.rest.handler.system.ListChangeLogHandler
import dev.dres.api.rest.handler.system.ViewChangeLogEntryHandler
import dev.dres.api.rest.handler.system.ListLoginLogHandler
import dev.dres.api.rest.handler.system.LoginHandler
import dev.dres.api.rest.handler.system.LogoutHandler
import dev.dres.api.rest.handler.system.LogoffLoginHandler
import dev.dres.api.rest.handler.system.UnlockLoginHandler
import dev.dres.api.rest.handler.template.*
import dev.dres.api.rest.handler.users.*
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.data.model.config.Config
import dev.dres.mgmt.cache.CacheManager
import dev.dres.utilities.NamedThreadFactory
import io.javalin.Javalin
import io.javalin.apibuilder.ApiBuilder.*
import io.javalin.community.ssl.SslPlugin
import io.javalin.http.Cookie
import io.javalin.http.HttpStatus
import io.javalin.http.SameSite
import io.javalin.http.staticfiles.Location
import io.javalin.openapi.CookieAuth
import io.javalin.openapi.OpenApiContact
import io.javalin.openapi.OpenApiLicense
import io.javalin.openapi.plugin.OpenApiPlugin
import io.javalin.openapi.plugin.SecurityComponentConfiguration
import io.javalin.openapi.plugin.swagger.SwaggerPlugin
import jetbrains.exodus.database.TransientEntityStore
import org.eclipse.jetty.server.Server
import org.eclipse.jetty.util.thread.QueuedThreadPool
import org.slf4j.LoggerFactory
import org.slf4j.MarkerFactory

/**
 * This is a singleton instance of the RESTful API
 *
 * @version 1.1.0
 * @author Luca Rossetto
 */
object RestApi {

    const val LATEST_API_VERSION = "v2"

    /**
     * The name of the request attribute a handler sets (to true) if its answer to an unauthorized request (401) is to
     * keep the message of the handler. Without it, every such answer reads "Unauthorized request!".
     */
    const val OWN_ERROR_MESSAGE = "dres.ownErrorMessage"

    private var javalin: Javalin? = null

    private val logMarker = MarkerFactory.getMarker("REST")
    private val logger = LoggerFactory.getLogger(this.javaClass)

    /**
     * Initializes the [RestApi] singleton.
     *
     * @param config The [Config] with which DRES was started.
     * @param store The [TransientEntityStore] instance used to access persistent data.
     * @param cache The [CacheManager] instance used to access the media cache.
     */
    fun init(config: Config, store: TransientEntityStore, cache: CacheManager) {
        /**
         * The list of API operations, each as a handler.
         * Did you follow our convention?
         *  - `GET  <entity>/{<entityId>}` with entity being an entity of the system in singular. Note the id is prefixed with the entity name
         *  - `GET <entity>/list` with entity being an entity of the system in singular, returning a list of all of these entities
         *  - Above naming scheme applies also for nested / context-sensitive entities
         *  - REST conventions for `POST`, `PATCH` and `DELETE` methods apply
         */
        val apiRestHandlers = listOfNotNull(

            // User
            LoginHandler(),
            LogoutHandler(),
            ListLoginLogHandler(),
            UnlockLoginHandler(),
            LogoffLoginHandler(),
            ListChangeLogHandler(),
            ViewChangeLogEntryHandler(),
            ListUsersHandler(),
            ListActiveUsersHandler(),
            ShowCurrentUserHandler(),
            ShowCurrentSessionHandler(),
            CreateUsersHandler(),
            DeleteUsersHandler(),
            UpdateUsersHandler(),
            UserDetailsHandler(),

            // Media
            PreviewImageHandler(
                store,
                cache
            ), /* [PreviewImageHandler] vs [PreviewImageTimelessHandler]: Optional path parameters are not allowed in OpenApi. [PreviewImageHandler] has timestamp as path parameter and must be initialised first */
            PreviewImageTimelessHandler(
                store,
                cache
            ), /* [PreviewImageHandler] vs [PreviewImageTimelessHandler]: Optional path parameters are not allowed in OpenApi */
            PreviewVideoHandler(store, cache),
            GetExternalMediaHandler(), // Must be registered before GetMediaHandler, as route is similar
            GetMediaHandler(store),

            // Collection
            ListCollectionHandler(),
            ShowCollectionHandler(),
            AddCollectionHandler(),
            UpdateCollectionHandler(),
            DeleteCollectionHandler(),
            AddMediaItemHandler(),
            UpdateMediaItemHandler(),
            DeleteMediaItemHandler(),
            RandomMediaItemHandler(), // Must be before ListMediaItem
            ShowMediaItemHandler(),
            ResolveMediaItemListByNameHandler(), // Must be before ListMediaItem
            ListMediaItemHandler(),
            StartCollectionScanHandler(),
            CollectionScanStatusHandler(),
            CheckCollectionHandler(),
            DeleteCollectionItemsHandler(),
            CollectionExportHandler(),
            CollectionMapStatusHandler(),
            GenerateCollectionMapHandler(),
            CancelCollectionMapHandler(),
            DeleteCollectionMapHandler(),
            CollectionMapIndexHandler(),
            CollectionMapOverviewHandler(),
            CollectionMapTileHandler(),
            if (DRES.CONFIG.externalMediaEndpointsEnabled) {
                UploadExternalItemHandler()
            } else {
                null
            },
            ListExternalItemHandler(),
            FindExternalItemHandler(),
            if (DRES.CONFIG.externalMediaEndpointsEnabled) {
                DeleteExternalItemHandler()
            } else {
                null
            }, // Must be last of external/ route


            // Template
            ListEvaluationTemplatesHandler(),
            CreateEvaluationTemplateHandler(),
            ImportEvaluationTemplateHandler(),
            UpdateEvaluationTemplateHandler(),
            CloneEvaluationTemplateHandler(),
            ShowEvaluationTemplateHandler(),
            DeleteEvaluationTemplateHandler(),
            ListTeamHandler(),
            ListTasksHandler(),
            ListTaskTypePresetsHandler(),
            GetTeamLogoHandler(),

            // Submission
            SubmissionHandler(store),
            ListSubmissionLogHandler(),
            ViewSubmissionLogEntryHandler(store),

            // Log
            QueryLogHandler(),
            ResultLogHandler(),

            // Evaluation
            ListEvaluationInfoHandler(),
            ListEvaluationStatesHandler(),
            GetEvaluationInfoHandler(),
            GetEvaluationStateHandler(),
            GetTaskHintHandler(store, cache),
            GetTaskTargetHandler(store, cache),
            GetCurrentTaskHandler(),
            GetSubmissionInfoHandler(store),
            GetSubmissionAfterInfoHandler(store),
            GetSubmissionHistoryInfoHandler(store),
            ViewerReadyHandler(),

            // Evaluation run scores
            ListEvaluationScoreHandler(),
            CurrentTaskScoreHandler(),
            HistoryTaskScoreHandler(),
            TaskScoreProgressHandler(),
            ListScoreSeriesHandler(),
            ListScoreboardsHandler(),
            TeamGroupScoreHandler(),

            // Evaluation administration
            CreateEvaluationHandler(store, cache),
            StartEvaluationHandler(),
            StopEvaluationHandler(),
            ListEndedEvaluationsHandler(),
            JudgementOverviewHandler(),
            ViewAnswerSetHandler(store),
            JudgementHistoryHandler(store),
            JudgementHistoryEventsHandler(),
            JudgementRatingHandler(),
            EvaluationMapHandler(store),
            DeleteEvaluationHandler(),
            NextTaskHandler(),
            PreviousTaskHandler(),
            SwitchTaskHandler(),
            StartTaskHandler(),
            StopTaskHandler(),
            AdjustDurationHandler(),
            AdjustPropertiesHandler(),
            UpdateTeamLogosHandler(store),
            OverrideAnswerSetVerdictHandler(store),
            ForceViewerHandler(),
            ListViewersHandler(),
            ListSubmissionsHandler(),
            ListPastTaskHandler(),
            EvaluationOverviewHandler(),
            ListAllTeamsHandler(store),
            CreateTeamHandler(store),
            UpdateTeamHandler(store),
            GetEvaluationHandler(store),

            // Judgement
            DequeueJudgementHandler(),
            DequeueVoteHandler(),
            PostJudgementHandler(),
            JudgementKeepAliveHandler(),
            ListJudgementActivityHandler(store),
            ListOwnJudgementsHandler(),
            PostVoteHandler(),
            JudgementStatusHandler(),

            // Status
            CurrentTimeHandler(),
            InfoHandler(),

            //API Client
            ClientListEvaluationsHandler(),
            ClientTaskInfoHandler(),

            // Downloads
            EvaluationDownloadHandler(store),
            EvaluationTemplateDownloadHandler(store),
            ScoreDownloadHandler()
        )

        javalin = Javalin.create { it ->

            it.jsonMapper(KotlinxJsonMapper)

            it.bundledPlugins.enableCors { cors ->
                cors.addRule { corsPluginConfig ->
                    corsPluginConfig.reflectClientOrigin =
                        true // anyHost() has similar implications and might be used in production? I'm not sure how to cope with production and dev here simultaneously
                    corsPluginConfig.allowCredentials = true
                    /* Headers a viewer that is served from elsewhere (development) has to be able to read. */
                    corsPluginConfig.exposeHeader(GetSubmissionInfoHandler.TOKEN_HEADER)
                    corsPluginConfig.exposeHeader(GetSubmissionInfoHandler.COMPLETE_HEADER)
                }
            }

            it.registerPlugin(
                OpenApiPlugin { oapConfig ->
                    oapConfig
                        .withDocumentationPath("/openapi.json")
                        .withDefinitionConfiguration { _, openApiDef ->
                            openApiDef
                                .withInfo { info ->
                                    info.title = "DRES API"
                                    info.version = DRES.VERSION
                                    info.description =
                                        "API for DRES (Distributed Retrieval Evaluation Server), Version ${DRES.VERSION}"
                                    val contact = OpenApiContact()
                                    contact.url = "https://dres.dev"
                                    contact.name = "The DRES Dev Team"
                                    info.contact = contact
                                    val license = OpenApiLicense()
                                    license.name = "MIT"
                                    info.license = license
                                }

                                .withSecurity(
                                    SecurityComponentConfiguration()
                                        .withSecurityScheme(
                                            "CookieAuth",
                                            CookieAuth(AccessManager.SESSION_COOKIE_NAME)
                                        )
                                )
                        }
                }
            )


            it.registerPlugin(ClientOpenApiPlugin())

            it.registerPlugin(SwaggerPlugin { swaggerConfig ->
                swaggerConfig.documentationPath = "/openapi.json"
                swaggerConfig.uiPath = "/swagger-ui"
            })
            it.registerPlugin(SwaggerPlugin { swaggerConfig ->
                swaggerConfig.documentationPath = "/clientapi.json"
                swaggerConfig.uiPath = "/swagger-client"
                swaggerConfig.title = "Client Swagger UI"
            })

            it.http.defaultContentType = "application/json"
            it.http.prefer405over404 = true
            it.http.maxRequestSize = 20 * 1024 * 1024 //20mb
            it.jetty.threadPool = pool
            it.staticFiles.add("html", Location.CLASSPATH)
            it.spaRoot.addFile("/vote", "vote/index.html")
            it.spaRoot.addFile("/", "html/index.html")

            if (config.enableSsl) {
                val ssl = SslPlugin { conf ->
                    conf.keystoreFromPath(config.keystorePath, config.keystorePassword)
                    conf.http2 = true
                    conf.secure = true
                    conf.insecurePort = config.httpPort
                    conf.securePort = config.httpsPort
                    conf.sniHostCheck = false
                }
                it.registerPlugin(ssl)
            }



            it.router.apiBuilder {
                path("api") {
                    apiRestHandlers.groupBy { it.apiVersion }.forEach { apiGroup ->
                        path(apiGroup.key) {
                            apiGroup.value.forEach { handler ->
                                path(handler.route) {
                                    val permittedRoles = if (handler is AccessManagedRestHandler) {
                                        handler.permittedRoles.toTypedArray()
                                    } else {
                                        arrayOf(ApiRole.ANYONE)
                                    }

                                    if (handler is GetRestHandler<*>) {
                                        get(handler::get, *permittedRoles)
                                    }

                                    if (handler is PostRestHandler<*>) {
                                        post(handler::post, *permittedRoles)
                                    }

                                    if (handler is PatchRestHandler<*>) {
                                        patch(handler::patch, *permittedRoles)
                                    }

                                    if (handler is DeleteRestHandler<*>) {
                                        delete(handler::delete, *permittedRoles)
                                    }

                                }
                            }
                        }
                    }
                    //ws("ws/run", runExecutor)
                }
            }

        }.beforeMatched { ctx ->
            /* BeforeMatched handlers are only matched if the request will be matched */
            /* See https://javalin.io/migration-guide-javalin-5-to-6 */
            if (!AccessManager.hasAccess(ctx)) {
                /* A submission that is refused here is one the administrators want to know about (see the submission log). */
                SubmissionHandler.refused(ctx)
                ctx.status(HttpStatus.UNAUTHORIZED)
                /*
                 * A client whose login was ended by an administrator or by a later login of the same user is told so:
                 * it presents the session that was ended, so nobody else learns of it. Every other request that is
                 * refused here gets the answer without a text, as before.
                 */
                AccessManager.whyEnded(ctx.attribute<String>("session"))?.let { ctx.json(ErrorStatus(it.message)) }
                ctx.skipRemainingHandlers()
            } else if (!config.allowCrossSiteAdministration && AccessManager.isCrossSiteUseOfPrivilegedSession(ctx)) {
                /* A page of another website tries to use the login of an administrator or judge. */
                logger.warn("Refused a request to ${ctx.path()} from another website (${ctx.header("Origin") ?: "unknown origin"}) that relies on the login of an administrator or judge.")
                ctx.status(HttpStatus.FORBIDDEN)
                ctx.json(ErrorStatus("Requests from other websites cannot use the login of an administrator or judge."))
                ctx.skipRemainingHandlers()
            }
        }.before { ctx ->
            /* Before are matched before every request, including static files */

            //check for session cookie
            val cookieId = ctx.cookie(AccessManager.SESSION_COOKIE_NAME)
            if (cookieId != null) {
                val cookie = Cookie(
                    AccessManager.SESSION_COOKIE_NAME,
                    cookieId,
                    maxAge = AccessManager.SESSION_COOKIE_LIFETIME,
                    secure = true,
                    sameSite = SameSite.NONE
                )
                /*
                 * The lifetime of the cookie is extended for a session the server knows. For any other one, e.g., one
                 * from before a restart of the server, no cookie is sent: the answer to a request of a tab that still
                 * has the old cookie could otherwise arrive after the answer to a login in another tab and put the
                 * old cookie back in the place of the new one, and the user would be logged out again.
                 */
                if (AccessManager.userIdForSession(cookieId) != null) {
                    ctx.cookie(cookie) //update cookie lifetime
                }
                ctx.attribute("session", cookieId) //store id in attribute for later use
            }

            //check for query parameter
            val paramId = ctx.queryParam("session")
            if (paramId != null) {
                ctx.attribute("session", paramId) //store id in attribute for later use
            }

            //logging
            logger.info(
                logMarker,
                "${ctx.req().method} request to ${ctx.path()} with params (${
                    /* Session tokens are credentials and must not end up in the log. */
                    ctx.queryParamMap().map { e -> if (e.key == "session") "session=***" else "${e.key}=${e.value}" }.joinToString()
                }) from ${ctx.req().remoteAddr}"
            )
            if (ctx.path().startsWith("/api/")) { //do not cache api requests
                ctx.header("Cache-Control", "no-store")
            }


        }.error(401) {
            /*
             * The login says itself what is wrong (and how many attempts are left); every other request gets the same
             * answer, with one exception: a client whose login was ended by an administrator or by a later login of the
             * same user is told so (see above).
             */
            if (it.attribute<Boolean>(OWN_ERROR_MESSAGE) != true) {
                it.json(ErrorStatus(AccessManager.whyEnded(it.attribute<String>("session"))?.message ?: "Unauthorized request!"))
            }
        }.exception(Exception::class.java) { e, ctx ->
            ctx.status(500).json(ErrorStatus("Internal server error: ${e.localizedMessage}"))
            logger.error("Exception during handling of request to ${ctx.path()}", e)
        }.start(config.httpPort)
    }

    fun stop() {
        javalin?.stop()
        javalin = null
    }


    /*
     * Jetty serves requests with blocking threads: a response that is sent to a slow client (e.g., a task hint
     * with an embedded video) occupies a thread until it has been transferred. The pool must therefore be considerably
     * larger than the number of viewers, otherwise state polls and submissions queue up behind such responses.
     */
    private val pool = QueuedThreadPool(
        250,
        16,
        60000,
        -1,
        null,
        null,
        NamedThreadFactory("JavalinPool")
    )

    val readyThreadCount: Int
        get() = pool.readyThreads

    private fun setupHttpServer(): Server {
        return Server(pool)
    }

}
