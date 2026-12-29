package dev.dres.api.rest.handler.evaluation.scores

import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.evaluation.scores.ApiScoreProgress
import dev.dres.api.rest.types.evaluation.scores.ApiScoreProgressSeries
import dev.dres.api.rest.types.evaluation.scores.ApiScoreProgressStep
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.TaskId
import dev.dres.data.model.submissions.Submission
import dev.dres.data.model.submissions.VerdictStatus
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.InteractiveRunManager
import dev.dres.run.score.ScoreProgress
import dev.dres.run.score.TeamGrouping
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.isParticipant
import io.javalin.http.Context
import io.javalin.openapi.*
import kotlin.math.max
import kotlin.math.min

/**
 * Returns how the scores of a task that has ended developed in the course of the task, for the best users or teams
 * of the task (see [ScoreProgress]). The viewers show this as the winner animation at the end of a task.
 *
 * Whoever may see the scores and the submissions of the evaluation in the viewer may ask for it; it says nothing that
 * the submissions of the task, which the viewers list with their times and verdicts once the task has ended, do not.
 * While a task runs, there is no answer: the verdicts of a running task are not always public.
 *
 * Only valid for [InteractiveRunManager]s.
 *
 * @version 1.0.0
 */
class TaskScoreProgressHandler : AbstractScoreHandler(), GetRestHandler<ApiScoreProgress> {

    companion object {
        /** The number of users or teams that are listed, unless the request asks for another number. */
        const val DEFAULT_LIMIT = 5

        /** The largest number of users or teams a request can ask for. */
        const val MAX_LIMIT = 10

        /** The number of tasks (and kinds of scores) the last answer is kept for. */
        private const val CACHE_SIZE = 64

        /**
         * While submissions of a task wait for a verdict, its answer is compiled at most this often (in milliseconds):
         * the viewers ask every two seconds until the last verdict is there, and with many judges at work, the
         * submissions change all the time.
         */
        private const val REFRESH_MS = 2000L

        /**
         * Compiles how the scores of a task developed.
         *
         * @param teams The teams of the evaluation: their IDs and names.
         * @param teamScores True to list teams (users whose names only differ in their trailing number), false to list
         * the teams of the evaluation as they are.
         * @param submissions The submissions of the task.
         * @param start The timestamp of the start of the task.
         * @param end The timestamp of the end of the task.
         * @param limit The number of users or teams to list at most.
         * @param scores Calculates the scores for the given submissions: the team scores, if [teamScores] is set.
         */
        internal fun progress(
            evaluationId: EvaluationId,
            taskId: TaskId,
            taskName: String,
            taskGroup: String,
            teams: List<Pair<TeamId, String>>,
            teamScores: Boolean,
            submissions: Collection<Submission>,
            start: Long,
            end: Long,
            limit: Int,
            scores: (List<Submission>) -> Map<TeamId, Double>
        ): ApiScoreProgress {
            val names = teams.toMap()
            /* For team scores, the first team of a group stands for the group; every team has the score of its group. */
            val representatives = if (teamScores) TeamGrouping.representatives(teams) else null
            val contestants = teams.map { representatives?.get(it.first) ?: it.first }.distinct()
            val trace = ScoreProgress.trace(
                submissions,
                contestants,
                { teamId -> if (representatives != null) representatives[teamId] else teamId },
                start,
                end,
                limit,
                scores = scores
            )
            return ApiScoreProgress(
                evaluationId,
                taskId,
                taskName,
                taskGroup,
                true,
                teamScores,
                max(0L, end - start),
                trace.pending,
                trace.scored,
                trace.contestants.map { contestant ->
                    val name = names[contestant.id]?.takeIf { it.isNotBlank() } ?: contestant.id
                    ApiScoreProgressSeries(
                        contestant.id,
                        if (teamScores) TeamGrouping.groupName(name) else name,
                        contestant.rank,
                        contestant.score,
                        contestant.steps.map { ApiScoreProgressStep(it.time, it.score, it.correct, it.wrong) }
                    )
                }
            )
        }

        /**
         * A number that changes whenever the submissions of a task, their verdicts or the times of the task change,
         * whatever the order of the submissions.
         */
        internal fun signature(submissions: Collection<Submission>, start: Long, end: Long): Long {
            var sum = 0L
            for (submission in submissions) {
                var hash = submission.submissionId.hashCode().toLong()
                hash = hash * 1_000_003L + submission.teamId.hashCode()
                hash = hash * 1_000_003L + submission.timestamp
                for (answerSet in submission.answerSets()) {
                    hash = hash * 31L + answerSet.status().ordinal + 1
                }
                sum += mix(hash)
            }
            return ((sum * 1_000_003L + submissions.size) * 1_000_003L + start) * 1_000_003L + end
        }

        /** Returns the given answer without the steps of the scores: who is listed, with rank and score. */
        internal fun brief(progress: ApiScoreProgress): ApiScoreProgress = progress.copy(series = progress.series.map { it.copy(steps = emptyList()) })

        /** What an answer would be compiled from now: its [signature], and whether every submission has a verdict. */
        internal fun basis(submissions: Collection<Submission>, start: Long, end: Long) = Basis(
            signature(submissions, start, end),
            submissions.none { ScoreProgress.verdict(it) == VerdictStatus.INDETERMINATE }
        )

        /**
         * Scrambles a number, so that the sum of the scrambled numbers of the submissions changes when two of them
         * swap a part of what they are (e.g., their verdicts), which the sum of the plain numbers would not.
         */
        private fun mix(value: Long): Long {
            var z = value + 0x9E3779B97F4A7C15uL.toLong()
            z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
            z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
            return z xor (z ushr 31)
        }
    }

    override val route = "score/evaluation/{evaluationId}/progress/{taskId}"

    /**
     * The answers that were compiled last. Every viewer asks when a task ends, all of them within a second, and
     * the scores are calculated many times for an answer; so it is compiled once and handed to all of them.
     */
    private val answers = Answers(CACHE_SIZE, REFRESH_MS)

    /**
     * What an answer is compiled from.
     *
     * @param signature A number that changes whenever what the answer is compiled from changes.
     * @param final True, if nothing is going to change it anymore, as far as can be seen: every submission has a verdict.
     */
    internal class Basis(val signature: Long, val final: Boolean)

    /**
     * Keeps the last answer per key (a task and the kind of scores) and sees to it that an answer is compiled by one
     * request at a time, and not more often than necessary.
     *
     * @param size The number of keys an answer is kept for.
     * @param refreshMs While the basis of an answer is not final (verdicts are missing), the answer that is kept is
     * handed out for this long before it is compiled again, whatever has changed. An answer whose basis has become
     * final is compiled at once: that is the one the viewers are waiting for.
     * @param now The clock, in milliseconds.
     */
    internal class Answers(private val size: Int, private val refreshMs: Long, private val now: () -> Long = System::currentTimeMillis) {

        /** An answer that was compiled, what it was compiled from (see [signature]) and when. */
        private class Compiled(val signature: Long, val progress: ApiScoreProgress, val at: Long)

        /** The answer for a key, and the lock held by the request that compiles it. */
        private class Entry {
            @Volatile
            var compiled: Compiled? = null
            val lock = java.util.concurrent.locks.ReentrantLock()
        }

        private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = this.size > this@Answers.size
        }

        /**
         * Returns the answer for the given key.
         *
         * @param key The key of the answer.
         * @param waiting True, if it is known without looking at the basis that it is not final (judges have
         * submissions of the task in their queue). The basis is then not even looked at while the answer that is
         * kept is not due to be compiled again; looking at it means reading the submissions.
         * @param basis Returns what the answer would be compiled from now.
         * @param compile Compiles the answer.
         * @return The answer that was kept, if it was compiled from the same basis or is not due to be compiled again
         * yet; otherwise, the answer compiled now. While another request compiles it, the answer that was kept is
         * returned as it is, so that no request waits for another, except for the very first answer for a key.
         */
        fun get(key: String, waiting: Boolean, basis: () -> Basis, compile: () -> ApiScoreProgress): ApiScoreProgress {
            val entry = synchronized(this.entries) { this.entries.getOrPut(key) { Entry() } }
            val kept = entry.compiled
            val recent = kept != null && this.now() - kept.at < this.refreshMs
            if (kept != null && recent && waiting && kept.progress.pending > 0) {
                return kept.progress
            }
            val current = basis()
            if (kept != null) {
                if (kept.signature == current.signature) {
                    return kept.progress
                }
                if (recent && !current.final) {
                    return kept.progress
                }
                if (!entry.lock.tryLock()) {
                    return kept.progress
                }
            } else {
                entry.lock.lock()
            }
            try {
                /* Another request may have compiled it in the meantime. */
                entry.compiled?.takeIf { it.signature == current.signature }?.let { return it.progress }
                val progress = compile()
                entry.compiled = Compiled(current.signature, progress, this.now())
                return progress
            } finally {
                entry.lock.unlock()
            }
        }
    }

    @OpenApi(
        summary = "Returns how the scores of a task that has ended developed in the course of the task, for the best users or teams of the task. This is what the viewers show as the winner animation at the end of a task.",
        path = "/api/v2/score/evaluation/{evaluationId}/progress/{taskId}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation Scores"],
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true),
            OpenApiParam("taskId", String::class, "The ID of the task (run); for the current task of the evaluation, the ID of its task template can be used instead.", required = true)
        ],
        queryParams = [
            OpenApiParam("scope", String::class, "The scores to return: 'user' (default) for the score of every team on its own, 'team' for the score of the group of teams a team belongs to (same name, apart from a trailing number).", required = false),
            OpenApiParam("limit", Int::class, "The number of users or teams to return at most, from 1 to 10 (5, unless stated).", required = false),
            OpenApiParam("brief", Boolean::class, "If true, the users or teams are returned without the steps of their scores: enough to learn whether there is something to show and whether verdicts are missing.", required = false)
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiScoreProgress::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiScoreProgress {
        val taskId = ctx.pathParamMap()["taskId"] ?: throw ErrorStatusException(400, "Parameter 'taskId' is missing!'", ctx)
        val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
        if (!manager.runProperties.participantCanView && ctx.isParticipant()) {
            throw ErrorStatusException(403, "Access denied.", ctx)
        }

        val rac = ctx.runActionContext()
        /*
         * The task can be addressed by its task (run) ID or, for the current task, by its template ID. Not every user
         * has a current task, or tasks at all (in an asynchronous evaluation, every team has its own): then there is none.
         */
        val current = try {
            manager.currentTask(rac)
        } catch (e: Exception) {
            null
        }
        val task = (if (current != null && (current.taskId == taskId || current.template.id == taskId)) {
            current
        } else {
            try {
                manager.taskForId(rac, taskId)
            } catch (e: Exception) {
                null
            }
        }) ?: throw ErrorStatusException(404, "No task $taskId in evaluation ${manager.id}.", ctx)
        val template = task.template

        if (manager.runProperties.winnerAnimation == false) {
            return ApiScoreProgress(manager.id, task.taskId, template.name, template.taskGroup, false, false, 0L, 0, 0, emptyList())
        }
        val ended = task.ended
            ?: throw ErrorStatusException(403, "Access denied; how the scores of a task developed is only available after the task has ended.", ctx)

        /* The time of a task starts when the countdown of the viewers is over. */
        val start = min((task.started ?: ended) + InteractiveRunManager.COUNTDOWN_DURATION, ended)
        val teamScores = this.teamScope(ctx) && task.scorer.hasTeamScores
        val limit = (ctx.queryParam("limit")?.toIntOrNull() ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

        /* Judges have submissions of the task in their queue: known without reading the submissions, which change with every verdict. */
        val waiting = ((task.validator as? JudgementValidator)?.pending ?: 0) > 0
        /* The submissions are read once, when they are looked at for the first time; the answer is compiled from what was looked at. */
        val submissions by lazy { task.getSubmissions() }
        val answer = this.answers.get("${manager.id}|${task.taskId}|$teamScores|$limit", waiting, { basis(submissions, start, ended) }) {
            progress(
                manager.id,
                task.taskId,
                template.name,
                template.taskGroup,
                manager.template.teams.map { it.teamId to (it.name ?: "") },
                teamScores,
                submissions,
                start,
                ended,
                limit
            ) { task.scorer.scoresOf(it, teamScores) ?: emptyMap() }
        }
        /* The viewers ask every two seconds while they wait for the verdicts of a task; all they need to know then is how many are missing. */
        return if (ctx.queryParam("brief")?.lowercase() == "true") brief(answer) else answer
    }
}
