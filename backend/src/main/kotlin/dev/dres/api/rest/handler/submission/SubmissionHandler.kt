package dev.dres.api.rest.handler.submission

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.PostRestHandler
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.api.rest.types.status.SuccessfulSubmissionsStatus
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.submissions.VerdictStatus
import dev.dres.run.audit.AuditLogSource
import dev.dres.mgmt.admin.UserManager
import dev.dres.run.InteractiveRunManager
import dev.dres.run.RunExecutor
import dev.dres.run.RunManager
import dev.dres.run.audit.AuditLogger
import dev.dres.run.audit.SubmissionLog
import dev.dres.run.exceptions.IllegalRunStateException
import dev.dres.run.exceptions.IllegalTeamIdException
import dev.dres.run.filter.SubmissionRejectedException
import dev.dres.run.validation.RepeatedItemRule
import dev.dres.utilities.extensions.sessionToken
import io.javalin.http.Context
import io.javalin.http.HandlerType
import io.javalin.http.Header
import io.javalin.http.bodyAsClass
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.transactional
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

class SubmissionHandler(private val store: TransientEntityStore) : PostRestHandler<SuccessfulSubmissionsStatus>,
    AccessManagedRestHandler {

    override val permittedRoles = setOf(ApiRole.PARTICIPANT)

    override val apiVersion = RestApi.LATEST_API_VERSION

    override val route = "submit/{evaluationId}"

    private val logger = LoggerFactory.getLogger(this.javaClass)

    companion object {
        /** The paths of requests to submit, e.g., /api/v2/submit/(ID of the evaluation). */
        private val SUBMIT_PATH = Regex("^/api/v\\d+/submit/([^/]+)/?$")

        /** The names of users that were looked up lately, by the ID of the user, with the time of the lookup. */
        private val names = ConcurrentHashMap<String, Pair<String?, Long>>()

        /**
         * The name of the user with the given ID, for the submission log. It is only needed for attempts that are
         * rejected because the user is not part of the evaluation (or no participant); so that a tool that keeps
         * trying does not make the server look the name up in the database every time, it is remembered for a minute.
         */
        private fun nameOf(userId: String): String? {
            val now = System.currentTimeMillis()
            this.names[userId]?.let { if (now - it.second in 0 until 60_000L) return it.first }
            val name = UserManager.get(id = userId)?.username
            if (this.names.size >= 1000) this.names.clear()
            this.names[userId] = name to now
            return name
        }

        /** The address a request comes from, as the submission log (and the login log) states it. */
        fun addressOf(ctx: Context): String = (ctx.req().remoteAddr ?: "unknown").removeSurrounding("[", "]")

        /**
         * Takes note in the submission log of an attempt to submit that was refused before it got here, because the
         * request does not come with the login of a participant. Requests to other paths are none of its business.
         *
         * A tool that has lost its login (e.g., because the server was restarted) keeps submitting without noticing;
         * here the administrators see that it does, and from where.
         *
         * @param ctx The [Context] of the request that was refused.
         */
        fun refused(ctx: Context) {
            try {
                if (ctx.method() != HandlerType.POST) return
                val evaluationId = SUBMIT_PATH.matchEntire(ctx.path())?.groupValues?.get(1) ?: return
                val attempt = SubmissionLog.Attempt(addressOf(ctx), ctx.header(Header.USER_AGENT), evaluationId)
                attempt.evaluation = RunExecutor.managerForId(evaluationId)?.name
                val session = ctx.sessionToken()
                val userId = AccessManager.userIdForSession(session)
                val ended = if (userId == null) AccessManager.whyEnded(session) else null
                val reason = when {
                    session == null -> "Not logged in: the request states no session."
                    ended != null -> {
                        /* The client of a user who was logged off from outside and keeps submitting with the login that has ended. */
                        attempt.user = ended.username.takeIf { it.isNotBlank() }
                        "Not logged in anymore: ${ended.note}."
                    }
                    userId == null -> "Not logged in: the session of the request is not known to the server (logged out, or from before a restart of the server)."
                    else -> {
                        attempt.user = nameOf(userId)
                        "Logged in, but not as a participant: this user cannot submit."
                    }
                }
                SubmissionLog.rejected(attempt, 401, reason)
            } catch (e: Exception) {
                /* The request is refused all the same. */
            }
        }
    }

    @OpenApi(
        summary = "Endpoint to accept submissions.",
        path = "/api/v2/submit/{evaluationId}",
        methods = [HttpMethod.POST],
        operationId = OpenApiOperation.AUTO_GENERATE,
        requestBody = OpenApiRequestBody([OpenApiContent(ApiClientSubmission::class)], required = true,
            description =
               "Some notes regarding the submission format. " +
               "At least one answerSet is required, taskId, taskName are inferred if not provided," +
               "  at least one answer is required, mediaItemCollectionName is inferred if not provided," +
               "  start and end should be provided in milliseconds." +
               "For most evaluation setups, an answer is built in one of the three following ways:" +
               " A) only text is required: just provide the text property with a meaningful entry" +
               " B) only a mediaItemName is required: just provide the mediaItemName, optionally with the collection name." +
               " C) a specific portion of a mediaItem is required: provide mediaItemName, start and end, optionally with collection name"
            ),
        pathParams = [
            OpenApiParam(
                "evaluationId",
                String::class,
                "The ID of the evaluation the submission belongs to.",
                required = true
            ),
        ],
        queryParams = [
            OpenApiParam("session", String::class, "Session Token")
        ],
        responses = [
            OpenApiResponse(
                "200",
                [OpenApiContent(SuccessfulSubmissionsStatus::class)],
                description = "The submission was accepted by the server and there was a verdict"
            ),
            OpenApiResponse(
                "202",
                [OpenApiContent(SuccessfulSubmissionsStatus::class)],
                description = "The submission was accepted by the server and there has not yet been a verdict available"
            ),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse(
                "412",
                [OpenApiContent(ErrorStatus::class)],
                description = "The submission was rejected by the server"
            )
        ],
        tags = ["Submission"]
    )
    override fun doPost(ctx: Context): SuccessfulSubmissionsStatus {
        /* Whatever becomes of the attempt, the administrators find it in the submission log. */
        val attempt = SubmissionLog.Attempt(addressOf(ctx), ctx.header(Header.USER_AGENT), ctx.pathParamMap()["evaluationId"])
        val outcome = try {
            this.submit(ctx, attempt)
        } catch (e: ErrorStatusException) {
            SubmissionLog.rejected(attempt, e.statusCode, e.status)
            throw e
        } catch (e: Exception) {
            /* Something has gone wrong on the side of the server, which is what the client is told (500). */
            SubmissionLog.rejected(attempt, 500, "Internal server error: ${e.message ?: e.javaClass.simpleName}")
            throw e
        }
        SubmissionLog.accepted(attempt, outcome.submissionId, outcome.status.submission, outcome.remark)
        return outcome.status
    }

    /**
     * What has become of a submission that was taken.
     *
     * @param status The answer for the client.
     * @param submissionId The ID of the submission.
     * @param remark What there is to say about the submission beyond its verdict, for the submission log.
     */
    private class Outcome(val status: SuccessfulSubmissionsStatus, val submissionId: String, val remark: String? = null)

    /**
     * Handles an attempt to submit.
     *
     * @param ctx The [Context] of the request.
     * @param attempt What the submission log gets to know about the attempt; filled in on the way.
     * @return The [Outcome], if the submission was taken.
     * @throws ErrorStatusException If the submission was not taken.
     */
    private fun submit(ctx: Context, attempt: SubmissionLog.Attempt): Outcome {
        /* Obtain run action context and run manager. */
        val rac = ctx.runActionContext()
        val runManager = AccessManager.getRunManagerForUser(rac.userId).find { it.id == rac.evaluationId }
        this.describe(attempt, rac, runManager)

        /* Parse submission. Whatever cannot be read as a submission is an error of the caller, and not one of the server. */
        val apiClientSubmission = try {
            ctx.bodyAsClass<ApiClientSubmission>()
        } catch (e: Exception) {
            throw ErrorStatusException(400, "Invalid submission, cannot parse: ${e.message?.lineSequence()?.firstOrNull()?.take(240) ?: "not a submission"}", ctx)
        }
        attempt.submitted(apiClientSubmission)

        if (runManager == null) {
            throw ErrorStatusException(404, "Evaluation with ID '${rac.evaluationId}' could not be found.", ctx)
        }

        /* Post submission. */
        val apiSubmission = try {
            runManager.postSubmission(rac, apiClientSubmission)
        } catch (e: SubmissionRejectedException) {
            logger.info("Submission was rejected by submission filter.")
            throw ErrorStatusException(412, e.message ?: "Submission rejected by submission filter.", ctx)
        } catch (e: IllegalRunStateException) {
            logger.info("Submission was received while run manager was not accepting submissions.")
            throw ErrorStatusException(400, "Run manager is in wrong state and cannot accept any more submission.", ctx)
        } catch (e: IllegalTeamIdException) {
            logger.info("Submission with unknown team id '${apiClientSubmission.teamId}' was received.")
            throw ErrorStatusException(
                400,
                "Run manager does not know the given teamId ${apiClientSubmission.teamId}.",
                ctx
            )
        } catch (e: IllegalStateException) {
            /* E.g., no task running, user not part of a team, submission cannot be mapped to a segment. */
            logger.info("Submission was rejected: ${e.message}")
            throw ErrorStatusException(400, "Submission rejected: ${e.message ?: "invalid state"}", ctx)
        } catch (e: IllegalArgumentException) {
            /* E.g., unknown media item. */
            logger.info("Submission was rejected: ${e.message}")
            throw ErrorStatusException(400, "Submission rejected: ${e.message ?: "invalid submission"}", ctx)
        } finally {
            AuditLogger.submission(
                apiClientSubmission,
                rac.evaluationId!!,
                AuditLogSource.REST,
                ctx.sessionToken(),
                ctx.ip()
            )
        }

        /* The submission belongs to the task it was stored with, which is the one that was running when it was looked at. */
        attempt.team = apiSubmission.teamName
        attempt.user = apiSubmission.memberName
        apiSubmission.answers.firstOrNull()?.taskId?.let { taskId ->
            if (taskId != attempt.taskId) {
                attempt.taskId = taskId
                attempt.task = null
            }
        }

        /* Return status. */

        var correct = 0
        var wrong = 0
        var undcidable = 0
        var indeterminate = 0
        apiSubmission.answers.map { it.status() }.forEach {
            when (it) {
                VerdictStatus.CORRECT -> correct++
                VerdictStatus.WRONG -> wrong++
                VerdictStatus.INDETERMINATE -> indeterminate++
                VerdictStatus.UNDECIDABLE -> undcidable++
            }
        }
        val max = listOf(correct, wrong, undcidable, indeterminate).max()
        return when (max) {
            0 -> throw ErrorStatusException(
                500,
                "No verdict information available ${apiClientSubmission.submissionId}. This is a serious bug and should be reported!",
                ctx
            )

            correct -> Outcome(SuccessfulSubmissionsStatus(ApiVerdictStatus.CORRECT, "Submission correct, well done!"), apiSubmission.submissionId)
            wrong -> Outcome(SuccessfulSubmissionsStatus(ApiVerdictStatus.WRONG, "Submission wrong, try again!"), apiSubmission.submissionId)
            undcidable -> if (this.ignoredAsRepeated(apiSubmission)) {
                Outcome(
                    SuccessfulSubmissionsStatus(ApiVerdictStatus.UNDECIDABLE, "Submission ignored: you already have a correct submission for this item."),
                    apiSubmission.submissionId,
                    "Ignored: the user already has a correct submission for this item."
                )
            } else {
                Outcome(SuccessfulSubmissionsStatus(ApiVerdictStatus.UNDECIDABLE, "Submission undecidable, try again!"), apiSubmission.submissionId)
            }

            indeterminate -> {
                ctx.status(202)
                Outcome(SuccessfulSubmissionsStatus(ApiVerdictStatus.INDETERMINATE, "Submission received, awaiting verdict!"), apiSubmission.submissionId)
            }

            else -> throw ErrorStatusException(
                500,
                "Error while calculating submission verdict for submission ${apiClientSubmission.submissionId}. This is a serious bug and should be reported!",
                ctx
            )
        }

    }

    /**
     * Fills in what the submission log says about who has made an attempt and what it was for: the names of the
     * evaluation, of the user and the team, and the task that is the current one for the user. All of it is at hand
     * with the evaluation; nothing is looked up in the database, except the name of a user who submits to an
     * evaluation they are not part of (which is rejected).
     *
     * @param attempt What the submission log gets to know about the attempt.
     * @param rac The [RunActionContext] of the request.
     * @param manager The [RunManager] of the evaluation; null, if there is none for the user.
     */
    private fun describe(attempt: SubmissionLog.Attempt, rac: RunActionContext, manager: RunManager?) {
        try {
            if (manager == null) {
                /* The evaluation may exist all the same: the user is not part of it. */
                attempt.evaluation = rac.evaluationId?.let { RunExecutor.managerForId(it) }?.name
                attempt.user = nameOf(rac.userId)
                return
            }
            attempt.evaluation = manager.name
            val team = manager.template.teams.firstOrNull { team -> team.users.any { it.id == rac.userId } }
            attempt.team = team?.name
            attempt.user = team?.users?.firstOrNull { it.id == rac.userId }?.username ?: nameOf(rac.userId)
            val task = (manager as? InteractiveRunManager)?.currentTask(rac)
            attempt.taskId = task?.taskId
            attempt.task = task?.template?.name
        } catch (e: Exception) {
            /* The log then says less; the attempt is handled all the same. */
        }
    }

    /**
     * Checks, if the given [ApiSubmission] was ignored, because its member already has a correct submission for the
     * same media item (see [RepeatedItemRule]).
     *
     * @param submission The [ApiSubmission] to check.
     * @return True, if the submission was ignored.
     */
    private fun ignoredAsRepeated(submission: ApiSubmission): Boolean = try {
        this.store.transactional(true) {
            submission.answers.any { answerSet ->
                val dbAnswerSet = DbAnswerSet.filter { it.id eq answerSet.id }.firstOrNull()
                dbAnswerSet != null && RepeatedItemRule.isIgnored(dbAnswerSet)
            }
        }
    } catch (e: Exception) {
        logger.warn("Could not determine whether submission ${submission.submissionId} was ignored: ${e.message}")
        false
    }
}
