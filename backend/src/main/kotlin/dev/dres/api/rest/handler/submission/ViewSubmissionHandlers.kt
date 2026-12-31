package dev.dres.api.rest.handler.submission

import dev.dres.api.rest.RestApi
import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.handler.evaluation.admin.AbstractEvaluationAdminHandler
import dev.dres.api.rest.types.evaluation.submission.ApiAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerType
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogEntry
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionLogOutcome
import dev.dres.api.rest.types.evaluation.submission.ApiSubmissionView
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.run.RunExecutor
import dev.dres.run.audit.SubmissionLog
import dev.dres.utilities.extensions.evaluationId
import io.javalin.http.Context
import io.javalin.openapi.*
import io.javalin.security.RouteRole
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.*

/**
 * Puts together what an administrator gets to see of a submission (see [ApiSubmissionView]). All functions need a
 * transaction.
 */
object SubmissionViews {

    /** What is said when a task hides its results and is still running. */
    const val WITHHELD = "What was submitted is withheld until the task has ended: the task hides its results."

    /**
     * The view of an answer set that is stored.
     *
     * @param answerSet The [DbAnswerSet].
     * @param waiting True, if the submission is in judgement and waits for its verdict.
     * @param note A remark to go with it.
     */
    fun of(answerSet: DbAnswerSet, waiting: Boolean = false, note: String? = null): ApiSubmissionView {
        val task = answerSet.task
        val submission = answerSet.submission
        return ApiSubmissionView(
            evaluationId = task.evaluation.id,
            evaluation = task.evaluation.name,
            taskId = task.id,
            task = task.template.name,
            taskDescription = task.template.textualDescription(),
            user = submission.user.username,
            team = submission.team.name,
            timestamp = submission.timestamp,
            answerSet = answerSet.toApi(),
            verdict = answerSet.status.toApi(),
            waiting = waiting,
            note = note
        )
    }

    /**
     * The view of an attempt that was rejected, put together from what the client has sent: the media items are
     * looked up by their names, in the collection the client has stated or, without one, in the collection of the
     * task.
     *
     * @return The view; null, if nothing of what was sent can be shown (no item that is known, no text).
     */
    fun of(entry: ApiSubmissionLogEntry): ApiSubmissionView? {
        val evaluationId = entry.evaluationId ?: return null
        val task = entry.taskId?.let { id -> DbTask.filter { it.id eq id }.firstOrNull() }
        val collection = task?.template?.collection
        val answers = entry.answers.mapNotNull { answer ->
            val name = answer.item
            if (name != null) {
                val stated = answer.collection
                val item = when {
                    stated != null -> DbMediaItem.filter { (it.name eq name) and (it.collection.name eq stated) }.firstOrNull()
                    collection != null -> DbMediaItem.filter { (it.name eq name) and (it.collection eq collection) }.firstOrNull()
                    else -> DbMediaItem.filter { it.name eq name }.toList().singleOrNull()
                } ?: return@mapNotNull null
                val segment = answer.start != null && answer.end != null
                ApiAnswer(if (segment) ApiAnswerType.TEMPORAL else ApiAnswerType.ITEM, item.toApi(), null, if (segment) answer.start else null, if (segment) answer.end else null)
            } else if (!answer.text.isNullOrBlank()) {
                ApiAnswer(ApiAnswerType.TEXT, null, answer.text)
            } else {
                null
            }
        }
        if (answers.isEmpty()) return null
        return ApiSubmissionView(
            evaluationId = evaluationId,
            evaluation = entry.evaluation,
            taskId = task?.id,
            task = task?.template?.name ?: entry.task,
            taskDescription = task?.template?.textualDescription(),
            user = entry.user,
            team = entry.team,
            timestamp = entry.timestamp,
            answerSet = ApiAnswerSet("", ApiVerdictStatus.INDETERMINATE, task?.id ?: "", answers),
            verdict = null,
            waiting = false,
            note = "This attempt was rejected${entry.reason?.let { ": $it" } ?: "."}"
        )
    }
}

/**
 * Returns what was submitted with an entry of the submission log, for an administrator to look at: the segment of the
 * video, the item or the text. For a submission that was taken, it is the submission as it is stored; for an attempt
 * that was rejected, what the client has sent, as far as the server knows the media items.
 *
 * For a task that hides its results (task option HIDDEN_RESULTS) and is still running, nothing is handed out, here as
 * in the log itself.
 *
 * @version 1.0.0
 */
class ViewSubmissionLogEntryHandler(private val store: TransientEntityStore) : GetRestHandler<ApiSubmissionView>, AccessManagedRestHandler {

    override val route = "submission/log/{id}/view"
    override val apiVersion = RestApi.LATEST_API_VERSION

    /** The submission log is for administrators only. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    @OpenApi(
        summary = "Returns what was submitted with an entry of the submission log, with its media items, so that it can be looked at. This is a method for administrators.",
        path = "/api/v2/submission/log/{id}/view",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [OpenApiParam("id", Long::class, "The number of the entry of the submission log.", required = true)],
        tags = ["Submission"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiSubmissionView::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiSubmissionView {
        val id = ctx.pathParamMap()["id"]?.toLongOrNull() ?: throw ErrorStatusException(400, "The number of the entry is missing.", ctx)
        val entry = SubmissionLog.entry(id) ?: throw ErrorStatusException(404, "The submission log has no entry $id (anymore).", ctx)
        if (entry.taskId != null && entry.taskId in ListSubmissionLogHandler.hiddenTasks()) {
            throw ErrorStatusException(403, SubmissionViews.WITHHELD, ctx)
        }
        return this.store.transactional(true) {
            val submissionId = entry.submissionId
            if (entry.outcome == ApiSubmissionLogOutcome.ACCEPTED && submissionId != null) {
                val answerSet = DbSubmission.filter { it.id eq submissionId }.firstOrNull()?.answerSets?.firstOrNull()
                    ?: throw ErrorStatusException(404, "The submission of this entry does not exist anymore (its evaluation was deleted).", ctx)
                SubmissionViews.of(answerSet, note = entry.reason)
            } else {
                SubmissionViews.of(entry)
                    ?: throw ErrorStatusException(404, "There is nothing to show for this attempt: it names no media item the server knows, and no text.", ctx)
            }
        }
    }
}

/**
 * Returns a submission of an evaluation by the ID of its answer set, for an administrator to look at from the
 * judgement overview: what the judges get to see of it, and who has submitted it.
 *
 * A task that hides its results (task option HIDDEN_RESULTS) keeps its submissions from administrators too while it
 * is running, unless the submission is in judgement: those the judgement overview lists anyway.
 *
 * @version 1.0.0
 */
class ViewAnswerSetHandler(private val store: TransientEntityStore) : AbstractEvaluationAdminHandler(), GetRestHandler<ApiSubmissionView> {

    override val route = "evaluation/admin/{evaluationId}/judge/view/{answerSetId}"

    @OpenApi(
        summary = "Returns a submission of the evaluation by the ID of its answer set, with its media items, so that it can be looked at as in the judge view. This is a method for administrators.",
        path = "/api/v2/evaluation/admin/{evaluationId}/judge/view/{answerSetId}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true),
            OpenApiParam("answerSetId", String::class, "The ID of the answer set.", required = true)
        ],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiSubmissionView::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiSubmissionView {
        val evaluationId = ctx.evaluationId()
        val answerSetId = ctx.pathParamMap()["answerSetId"] ?: throw ErrorStatusException(400, "Parameter 'answerSetId' is missing!", ctx)

        /* What is in judgement right now, and of that, what still waits for its verdict. */
        val inJudgement = HashMap<String, Boolean>()
        try {
            RunExecutor.managerForId(evaluationId)?.judgementValidators?.forEach { validator ->
                validator.overview().forEach { inJudgement[it.submission.answerSetId] = it.verdict == null }
            }
        } catch (e: Exception) {
            /* An evaluation that cannot be asked right now (e.g., it is just being ended). */
        }

        return this.store.transactional(true) {
            val answerSet = DbAnswerSet.filter { it.id eq answerSetId }.firstOrNull()
            if (answerSet == null || answerSet.task.evaluation.id != evaluationId) {
                throw ErrorStatusException(404, "No submission with this ID in evaluation $evaluationId.", ctx)
            }
            if (answerSetId !in inJudgement && answerSet.task.id in ListSubmissionLogHandler.hiddenTasks()) {
                throw ErrorStatusException(403, SubmissionViews.WITHHELD, ctx)
            }
            SubmissionViews.of(answerSet, waiting = inJudgement[answerSetId] == true)
        }
    }
}
