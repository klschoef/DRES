package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.mgmt.EvaluationChanges
import dev.dres.api.rest.types.system.ApiChangeAction
import dev.dres.run.audit.ChangeLog
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.firstOrNull
import kotlinx.dnq.query.query
import dev.dres.utilities.extensions.userId
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.run.AbstractEvaluation
import dev.dres.api.rest.handler.PatchRestHandler
import dev.dres.api.rest.types.evaluation.ApiOverrideAnswerSetVerdictDto
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.status.SuccessStatus
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import dev.dres.run.validation.MemberLimitRule
import dev.dres.run.validation.RepeatedItemRule
import dev.dres.utilities.extensions.evaluationId
import dev.dres.utilities.extensions.sessionToken
import io.javalin.http.BadRequestResponse
import io.javalin.http.Context
import io.javalin.http.bodyAsClass
import io.javalin.openapi.*
import jetbrains.exodus.database.TransientEntityStore
import kotlinx.dnq.query.any
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first

/**
 * A [PatchRestHandler] used to overwrite [DbVerdictStatus] information.
 *
 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 2.0.0
 */
class OverrideAnswerSetVerdictHandler(private val store: TransientEntityStore): AbstractEvaluationAdminHandler(), PatchRestHandler<SuccessStatus> {
    override val route: String = "evaluation/admin/{evaluationId}/override/{answerSetId}"

    @OpenApi(
        summary = "Override the verdict status of an AnswerSet.",
        path = "/api/v2/evaluation/admin/{evaluationId}/override/{answerSetId}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.PATCH],
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true, allowEmptyValue = false),
            OpenApiParam("answerSetId", String::class, "The ID of the AnswerSet.", required = true, allowEmptyValue = false)
        ],
        requestBody = OpenApiRequestBody([OpenApiContent(ApiOverrideAnswerSetVerdictDto::class)]),
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(SuccessStatus::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doPatch(ctx: Context): SuccessStatus {
        val evaluationId = ctx.evaluationId()
        val answerSetId = ctx.pathParamMap()["answerSetId"] ?: throw ErrorStatusException(400, "Parameter 'answerSetId' is missing!'", ctx)
        val evaluationManager = getManager(evaluationId) ?: throw ErrorStatusException(404, "Evaluation $evaluationId not found", ctx)

        /* Extract HTTP body. */
        val apiVerdictStatus = try {
            ctx.bodyAsClass<ApiOverrideAnswerSetVerdictDto>().verdict
        } catch (e: BadRequestResponse) {
            throw ErrorStatusException(400, "Invalid parameters. This is a programmers error!", ctx)
        }

        /* Perform sanity check. */
        if (apiVerdictStatus == ApiVerdictStatus.INDETERMINATE ) {
            throw ErrorStatusException(400, "Submission status can not be set to INDETERMINATE.", ctx)
        }

        val rac = ctx.runActionContext()

        /* The answer set is looked up directly (not by going through all submissions of the evaluation). */
        val (taskId, statusBefore) = this.store.transactional(true) {
            val answerSet = DbAnswerSet.query(DbAnswerSet::id eq answerSetId).firstOrNull()
            if (answerSet == null || answerSet.task.evaluation.id != evaluationId) {
                throw ErrorStatusException(404, "No AnswerSet with Id '$answerSetId' found.", ctx)
            }
            /* The verdict it has before the change is kept for the change log. */
            answerSet.task.id to try { answerSet.status.toApi() } catch (e: Exception) { null }
        }

        /*
         * A task with judgement takes care of the verdict itself: besides the rules for the new verdict, it undoes
         * what the rules have done because of the earlier one, and its queue and history follow.
         */
        val validator = evaluationManager.taskForId(rac, taskId)?.validator as? JudgementValidator
        val outcome = validator?.overrideVerdict(answerSetId, apiVerdictStatus, ctx.userId())

        /* Verdicts and the processing of submissions take turns (see AbstractEvaluation.submissionLock). */
        val lock = (evaluationManager.evaluation as? AbstractEvaluation)?.submissionLock ?: Any()
        return synchronized(lock) {
            this.store.transactional {
                val answerSet = DbAnswerSet.query(DbAnswerSet::id eq answerSetId).firstOrNull()
                    ?: throw ErrorStatusException(404, "No AnswerSet with Id '$answerSetId' found.", ctx)
                val verdictStatus = apiVerdictStatus.toDb()
                if (outcome == null) {
                    answerSet.status = verdictStatus

                    /*
                     * The rules for repeated items and for the number of submissions per member also take effect with a
                     * verdict of an administrator: submissions of the member that are still waiting for a verdict and that
                     * these rules exclude now are ignored (undecidable).
                     */
                    if (verdictStatus == DbVerdictStatus.CORRECT && RepeatedItemRule.appliesTo(answerSet)) {
                        RepeatedItemRule.ignoreOtherPending(answerSet)
                    }
                    val limit = MemberLimitRule.limitOf(answerSet)
                    if (limit != null && MemberLimitRule.counts(verdictStatus)) {
                        MemberLimitRule.dropPendingIfReached(answerSet, limit)
                    }
                }

                AuditLogger.overrideVerdict(answerSet.toApi(), verdictStatus.toApi(), AuditLogSource.REST, ctx.sessionToken())

                val more = if (outcome != null && (outcome.ignored > 0 || outcome.returned > 0)) {
                    " (${outcome.ignored} other submission(s) are ignored now, ${outcome.returned} returned to judgement)"
                } else {
                    ""
                }
                ChangeLog.evaluation(
                    ChangeLog.userOf(ctx), ApiChangeAction.MODIFIED, evaluationManager.id, evaluationManager.name, "Verdict",
                    "a submission of task '${answerSet.task.template.name}' by '${answerSet.submission.user.username}' set to ${apiVerdictStatus.name}",
                    fields = ChangeLog.fields {
                        change("Verdict", EvaluationChanges.verdict(statusBefore), EvaluationChanges.verdict(apiVerdictStatus))
                        fact("Task", answerSet.task.template.name)
                        fact("Submitted by", "${answerSet.submission.user.username} (team ${answerSet.submission.team.name})")
                        fact("Answer", EvaluationChanges.answer(answerSet))
                        if (outcome != null) {
                            if (outcome.same > 0) fact("Other submissions with the same verdict", "${outcome.same} (the same segment, or one that overlaps enough)")
                            if (outcome.ignored > 0) fact("Other submissions ignored by a rule now", outcome.ignored)
                            if (outcome.returned > 0) fact("Submissions that returned to judgement", outcome.returned)
                        }
                    }
                )
                SuccessStatus("Set status of AnswerSet '$answerSetId' to '${apiVerdictStatus.name}'$more")
            }
        }
    }
}
