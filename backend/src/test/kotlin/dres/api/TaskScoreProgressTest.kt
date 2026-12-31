package dres.api

import dev.dres.api.rest.handler.evaluation.scores.TaskScoreProgressHandler
import dev.dres.api.rest.types.collection.ApiMediaItem
import dev.dres.api.rest.types.collection.ApiMediaType
import dev.dres.api.rest.types.evaluation.scores.ApiScoreProgressStep
import dev.dres.api.rest.types.evaluation.submission.ApiAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiAnswerType
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.data.model.run.interfaces.TaskId
import dev.dres.data.model.submissions.Submission
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.score.Scoreable
import dev.dres.run.score.TeamGrouping
import dev.dres.run.score.scorer.AvsTaskScorer
import dev.dres.run.score.scorer.CachingTaskScorer
import dev.dres.run.score.scorer.GroupedTaskScorer
import dev.dres.run.score.scorer.KisTaskScorer
import dev.dres.run.score.scorer.NoOpTaskScorer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for what [TaskScoreProgressHandler] answers: how the scores of a task developed, for the best users or teams
 * of the task (the winner animation of the viewers), and for [CachingTaskScorer.scoresOf], which it calculates with.
 */
class TaskScoreProgressTest {

    /** Every user takes part as a team of their own; alpha1 and alpha2 belong to team alpha. */
    private val teams = listOf("id-a1" to "alpha1", "id-a2" to "alpha2", "id-b1" to "beta1", "id-g" to "gamma")
    private val start = 1_000_000L
    private val end = start + 120_000L

    private val scoreable = object : Scoreable {
        override val taskId: TaskId = "task1"
        override val teams: List<TeamId> = this@TaskScoreProgressTest.teams.map { it.first }
        override val duration: Long = 120L
        override val started: Long = this@TaskScoreProgressTest.start
        override val ended: Long? = this@TaskScoreProgressTest.end
    }

    private val videos = (1..4).map { ApiMediaItem("video$it", "video $it", ApiMediaType.VIDEO, "col", "videos/$it", 600_000L, 24f) }

    private val representatives = TeamGrouping.representatives(this.teams)

    /** The scorer of an ad-hoc search task, as a task of a synchronous evaluation has it: with a scorer for the team scores. */
    private val scorer = CachingTaskScorer(
        AvsTaskScorer(this.scoreable, 0.2, 1000.0, null),
        GroupedTaskScorer(
            AvsTaskScorer(GroupedTaskScorer.groupScoreable(this.scoreable, this.representatives), 0.2, 1000.0, null),
            this.representatives,
            null
        )
    )

    private var counter = 0

    private fun submission(team: TeamId, status: ApiVerdictStatus, time: Long, item: ApiMediaItem): ApiSubmission {
        val id = this.counter++
        return ApiSubmission(
            "submission-$id", team, "user-$team", "team-$team", "user-$team", this.start + time,
            listOf(ApiAnswerSet("answerset-$id", status, "task1", listOf(ApiAnswer(ApiAnswerType.TEMPORAL, item, null, 10_000, 20_000))))
        )
    }

    /** alpha1 and alpha2 find three videos between them, beta1 finds two, gamma submits something wrong. */
    private val submissions = listOf(
        submission("id-a1", ApiVerdictStatus.CORRECT, 10_000, videos[0]),
        submission("id-b1", ApiVerdictStatus.CORRECT, 20_000, videos[1]),
        submission("id-a2", ApiVerdictStatus.CORRECT, 30_000, videos[2]),
        submission("id-b1", ApiVerdictStatus.CORRECT, 40_000, videos[0]),
        submission("id-a2", ApiVerdictStatus.CORRECT, 50_000, videos[1]),
        submission("id-g", ApiVerdictStatus.WRONG, 60_000, videos[3]),
        submission("id-a1", ApiVerdictStatus.INDETERMINATE, 70_000, videos[3])
    )

    private fun progress(teamScores: Boolean, limit: Int = 5, submissions: List<Submission> = this.submissions) = TaskScoreProgressHandler.progress(
        "evaluation1", "task1", "avs-1", "AVS", this.teams, teamScores, submissions, this.start, this.end, limit
    ) { this.scorer.scoresOf(it, teamScores)!! }

    @Test
    @DisplayName("User scores: every team of the evaluation is listed on its own, under its name")
    fun userScores() {
        val progress = progress(false)

        assertEquals("evaluation1", progress.evaluationId)
        assertEquals("task1", progress.taskId)
        assertEquals("avs-1", progress.taskName)
        assertEquals("AVS", progress.taskGroup)
        assertTrue(progress.enabled)
        assertFalse(progress.team)
        assertEquals(120_000L, progress.duration)
        assertEquals(1, progress.pending)
        assertEquals(3, progress.scored)

        /* Three videos were found: beta1 and alpha2 have two of them, alpha1 has one. beta1 has had its score for longer. */
        assertEquals(listOf("id-b1", "id-a2", "id-a1"), progress.series.map { it.teamId })
        assertEquals(listOf("beta1", "alpha2", "alpha1"), progress.series.map { it.name })
        assertEquals(listOf(1, 1, 3), progress.series.map { it.rank })
        assertEquals(listOf(667, 667, 333), progress.series.map { Math.round(it.score).toInt() })

        /* alpha1: the only video, one of two, one of three. */
        assertEquals(
            listOf(1000, 500, 333),
            progress.series[2].steps.map { Math.round(it.score).toInt() }
        )
        assertEquals(listOf(10_000L, 20_000L, 30_000L), progress.series[2].steps.map { it.time })
        assertEquals(ApiScoreProgressStep(10_000L, 1000.0, 1, 0), progress.series[2].steps.first())
    }

    @Test
    @DisplayName("Team scores: the users of a team are listed together, under the name they have in common and the ID of the first of them")
    fun teamScores() {
        val progress = progress(true)

        assertTrue(progress.team)
        assertEquals(2, progress.scored)
        assertEquals(listOf("id-a1", "id-b1"), progress.series.map { it.teamId })
        assertEquals(listOf("alpha", "beta"), progress.series.map { it.name })
        assertEquals(listOf(1, 2), progress.series.map { it.rank })
        assertEquals(listOf(1000, 667), progress.series.map { Math.round(it.score).toInt() })

        /* alpha: video 1 by alpha1, then one of two, two of three by alpha2, still two of three, all three by alpha2. */
        val alpha = progress.series[0].steps
        assertEquals(listOf(10_000L, 20_000L, 30_000L, 50_000L), alpha.map { it.time })
        assertEquals(listOf(1000, 500, 667, 1000), alpha.map { Math.round(it.score).toInt() })
        assertEquals(listOf(1, 1, 2, 3), alpha.map { it.correct })
        assertEquals(listOf(0, 0, 0, 0), alpha.map { it.wrong })
    }

    @Test
    @DisplayName("The scores at the end are the scores of the task")
    fun scoresOfTheTask() {
        val user = this.scorer.scoresOf(this.submissions, false)!!
        progress(false).series.forEach { assertEquals(user[it.teamId]!!, it.score, 0.0001) }
        val team = this.scorer.scoresOf(this.submissions, true)!!
        progress(true).series.forEach { assertEquals(team[it.teamId]!!, it.score, 0.0001) }
    }

    @Test
    @DisplayName("A brief answer lists the same users or teams, without the steps of their scores")
    fun brief() {
        val full = progress(false)
        val brief = TaskScoreProgressHandler.brief(full)
        assertEquals(full.series.map { Triple(it.teamId, it.rank, it.score) }, brief.series.map { Triple(it.teamId, it.rank, it.score) })
        assertTrue(brief.series.all { it.steps.isEmpty() })
        assertEquals(full.copy(series = emptyList()), brief.copy(series = emptyList()))
        /* The answer that is kept is not changed by it. */
        assertTrue(full.series.all { it.steps.isNotEmpty() })
    }

    @Test
    @DisplayName("At most as many users or teams are listed as asked for")
    fun limit() {
        assertEquals(listOf("id-b1", "id-a2"), progress(false, limit = 2).series.map { it.teamId })
        assertEquals(3, progress(false, limit = 2).scored)
        assertEquals(listOf("id-a1"), progress(true, limit = 1).series.map { it.teamId })
    }

    @Test
    @DisplayName("Without submissions, or without anybody who scored, nobody is listed")
    fun nobody() {
        val empty = progress(false, submissions = emptyList())
        assertTrue(empty.series.isEmpty())
        assertEquals(0, empty.scored)
        assertEquals(0, empty.pending)

        val wrong = progress(true, submissions = listOf(submission("id-g", ApiVerdictStatus.WRONG, 5_000, videos[0])))
        assertTrue(wrong.series.isEmpty())
        assertEquals(0, wrong.scored)
    }

    @Test
    @DisplayName("Only the teams of the evaluation are listed; a team without a name is listed under its ID")
    fun teamsOfTheEvaluation() {
        val submissions = listOf(
            submission("id-y", ApiVerdictStatus.CORRECT, 1_000, videos[0]),
            submission("id-x", ApiVerdictStatus.CORRECT, 2_000, videos[0]),
            submission("id-z", ApiVerdictStatus.CORRECT, 3_000, videos[0])
        )
        for (teamScores in listOf(false, true)) {
            val progress = TaskScoreProgressHandler.progress(
                "evaluation1", "task1", "kis-1", "KIS", listOf("id-x" to "x1", "id-z" to ""), teamScores, submissions, this.start, this.end, 5
            ) { mapOf("id-x" to 10.0, "id-y" to 20.0, "id-z" to 5.0) }
            /* id-y is not a team of the evaluation: it is not listed, whatever the scorer says. */
            assertEquals(listOf("id-x", "id-z"), progress.series.map { it.teamId })
            assertEquals(listOf(if (teamScores) "x" else "x1", "id-z"), progress.series.map { it.name })
        }
    }

    @Test
    @DisplayName("The time the task ran for is never negative")
    fun duration() {
        val progress = TaskScoreProgressHandler.progress(
            "evaluation1", "task1", "kis-1", "KIS", this.teams, false, emptyList(), this.end, this.start, 5
        ) { emptyMap() }
        assertEquals(0L, progress.duration)
    }

    @Test
    @DisplayName("A task that is still running: the scores so far, the time it has been running for, and the remark that it is running")
    fun runningTask() {
        /* Fifty seconds into the task: alpha1, beta1, alpha2, beta1 and alpha2 have submitted. */
        val now = this.start + 50_000L
        val soFar = this.submissions.filter { it.timestamp <= now }
        val progress = TaskScoreProgressHandler.progress(
            "evaluation1", "task1", "avs-1", "AVS", this.teams, false, soFar, this.start, now, 5, true
        ) { this.scorer.scoresOf(it, false)!! }
        assertTrue(progress.running)
        assertTrue(progress.enabled)
        assertEquals(50_000L, progress.duration)
        assertEquals(0, progress.pending)
        assertEquals(listOf("id-b1", "id-a2", "id-a1"), progress.series.map { it.teamId })
        assertTrue(progress.series.all { series -> series.steps.all { it.time <= 50_000L } })
        /* The scores are those the task has at that moment. */
        val scores = this.scorer.scoresOf(soFar, false)!!
        progress.series.forEach { assertEquals(scores[it.teamId]!!, it.score, 0.0001) }

        /* An answer for a task that has ended does not say that it is running, and neither does its short form. */
        assertFalse(progress(false).running)
        assertFalse(TaskScoreProgressHandler.brief(progress(false)).running)
        assertTrue(TaskScoreProgressHandler.brief(progress).running)
    }

    @Test
    @DisplayName("Where the users or teams stand with the scores the task has now: who is listed, as in the full answer, without the steps")
    fun standings() {
        for (teamScores in listOf(false, true)) {
            val full = progress(teamScores)
            val standings = TaskScoreProgressHandler.standings(
                "evaluation1", "task1", "avs-1", "AVS", this.teams, teamScores, this.submissions, this.start, this.end, 5, true,
                this.scorer.scoresOf(this.submissions, teamScores)!!
            )
            assertTrue(standings.running)
            assertTrue(standings.enabled)
            assertEquals(teamScores, standings.team)
            assertEquals(full.duration, standings.duration)
            assertEquals(full.pending, standings.pending)
            assertEquals(full.scored, standings.scored)
            assertTrue(standings.series.all { it.steps.isEmpty() })
            /* The same users or teams with the same ranks, scores and names; with the same score, the order may differ. */
            assertEquals(
                full.series.map { listOf(it.teamId, it.name, it.rank, Math.round(it.score)) }.sortedBy { it.toString() },
                standings.series.map { listOf(it.teamId, it.name, it.rank, Math.round(it.score)) }.sortedBy { it.toString() }
            )
            assertEquals(full.series.map { it.rank }, standings.series.map { it.rank })
        }

        /* Nobody has scored yet: nobody is listed, which is what tells a viewer that there is nothing to show. */
        val wrong = listOf(submission("id-g", ApiVerdictStatus.WRONG, 5_000, videos[0]), submission("id-a1", ApiVerdictStatus.INDETERMINATE, 6_000, videos[1]))
        val nobody = TaskScoreProgressHandler.standings(
            "evaluation1", "task1", "avs-1", "AVS", this.teams, false, wrong, this.start, this.start + 7_000L, 5, true, this.scorer.scoresOf(wrong, false)!!
        )
        assertTrue(nobody.series.isEmpty())
        assertEquals(0, nobody.scored)
        assertEquals(1, nobody.pending)
        assertEquals(7_000L, nobody.duration)

        /* Only teams of the evaluation are listed, and only as many as asked for. */
        val limited = TaskScoreProgressHandler.standings(
            "evaluation1", "task1", "avs-1", "AVS", this.teams, false, emptyList(), this.start, this.end, 2, true,
            mapOf("id-a1" to 10.0, "id-a2" to 30.0, "id-b1" to 20.0, "id-other" to 99.0, "id-g" to 0.4)
        )
        assertEquals(listOf("id-a2", "id-b1"), limited.series.map { it.teamId })
        assertEquals(listOf(1, 2), limited.series.map { it.rank })
        assertEquals(3, limited.scored)
    }

    @Test
    @DisplayName("The signature of the submissions changes with a verdict, a submission and the times of the task, but not with the order")
    fun signature() {
        val signature = TaskScoreProgressHandler.signature(this.submissions, this.start, this.end)
        assertEquals(signature, TaskScoreProgressHandler.signature(this.submissions.toList(), this.start, this.end))
        assertEquals(signature, TaskScoreProgressHandler.signature(this.submissions.reversed(), this.start, this.end))
        assertEquals(signature, TaskScoreProgressHandler.signature(this.submissions.shuffled(java.util.Random(7)), this.start, this.end))

        /* The verdict of the last submission arrives. */
        val judged = this.submissions.dropLast(1) + this.submissions.last().let { last ->
            last.copy(answers = last.answers.map { it.copy(status = ApiVerdictStatus.CORRECT) })
        }
        assertNotEquals(signature, TaskScoreProgressHandler.signature(judged, this.start, this.end))
        /* ... as wrong, which is not the same. */
        val judgedWrong = this.submissions.dropLast(1) + this.submissions.last().let { last ->
            last.copy(answers = last.answers.map { it.copy(status = ApiVerdictStatus.WRONG) })
        }
        assertNotEquals(TaskScoreProgressHandler.signature(judged, this.start, this.end), TaskScoreProgressHandler.signature(judgedWrong, this.start, this.end))

        assertNotEquals(signature, TaskScoreProgressHandler.signature(this.submissions.dropLast(1), this.start, this.end))
        assertNotEquals(signature, TaskScoreProgressHandler.signature(this.submissions + submission("id-g", ApiVerdictStatus.WRONG, 80_000, videos[0]), this.start, this.end))
        assertNotEquals(signature, TaskScoreProgressHandler.signature(this.submissions, this.start + 1, this.end))
        assertNotEquals(signature, TaskScoreProgressHandler.signature(this.submissions, this.start, this.end + 1))

        /* Two submissions that swap their verdicts are not the same submissions. */
        val first = submission("id-a1", ApiVerdictStatus.CORRECT, 1_000, videos[0])
        val second = submission("id-a2", ApiVerdictStatus.WRONG, 2_000, videos[0])
        val swapped = listOf(
            first.copy(answers = first.answers.map { it.copy(status = ApiVerdictStatus.WRONG) }),
            second.copy(answers = second.answers.map { it.copy(status = ApiVerdictStatus.CORRECT) })
        )
        assertNotEquals(
            TaskScoreProgressHandler.signature(listOf(first, second), this.start, this.end),
            TaskScoreProgressHandler.signature(swapped, this.start, this.end)
        )
    }

    @Test
    @DisplayName("The basis of an answer is final once every submission has a verdict")
    fun basis() {
        val pending = TaskScoreProgressHandler.basis(this.submissions, this.start, this.end)
        assertFalse(pending.final)
        assertEquals(TaskScoreProgressHandler.signature(this.submissions, this.start, this.end), pending.signature)
        assertTrue(TaskScoreProgressHandler.basis(this.submissions.dropLast(1), this.start, this.end).final)
        assertTrue(TaskScoreProgressHandler.basis(emptyList(), this.start, this.end).final)

        /* While the task is running, nothing is final, whatever the verdicts. */
        assertFalse(TaskScoreProgressHandler.basis(this.submissions.dropLast(1), this.start, this.end, true).final)
        assertFalse(TaskScoreProgressHandler.basis(emptyList(), this.start, this.end, true).final)
        assertEquals(
            TaskScoreProgressHandler.signature(this.submissions, this.start, this.end),
            TaskScoreProgressHandler.basis(this.submissions, this.start, this.end, true).signature
        )
    }

    @Test
    @DisplayName("While a task is running, its answer is compiled at most every two seconds, however often it is asked for and whatever changes")
    fun answersForARunningTask() {
        var compiled = 0
        var time = 10_000L
        val answers = TaskScoreProgressHandler.Answers(4, 2000L) { time }
        /* The basis of a running task changes with every moment and is never final. */
        fun ask(pending: Int) = answers.get("task1|running", false, { basis(time, false) }) { compiled++; answer(pending) }.pending
        assertEquals(1, ask(1))
        for (i in 1..39) {
            time += 50L
            assertEquals(1, ask(2))
        }
        assertEquals(1, compiled)
        time = 12_000L
        assertEquals(3, ask(3))
        assertEquals(2, compiled)
        /* The answer of the task once it has ended is another one: it is compiled at once, and kept. */
        assertEquals(0, answers.get("task1", false, { basis(77L, true) }) { compiled++; answer(0) }.pending)
        assertEquals(3, compiled)
        assertEquals(0, answers.get("task1", false, { basis(77L, true) }) { compiled++; answer(9) }.pending)
        assertEquals(3, compiled)
    }

    /** An answer that can be told from others by its number of pending submissions. */
    private fun answer(number: Int) = TaskScoreProgressHandler.progress(
        "evaluation1", "task1", "avs-1", "AVS", this.teams, false, emptyList(), this.start, this.end, 5
    ) { emptyMap() }.copy(pending = number)

    private fun basis(signature: Long, final: Boolean = true) = TaskScoreProgressHandler.Basis(signature, final)

    @Test
    @DisplayName("An answer is compiled once for the same basis, and again when the basis has changed")
    fun answersAreKept() {
        var compiled = 0
        val answers = TaskScoreProgressHandler.Answers(4, 2000L) { 0L }
        val first = answers.get("task1", false, { basis(1L) }) { compiled++; answer(1) }
        assertEquals(1, compiled)
        assertTrue(first === answers.get("task1", false, { basis(1L) }) { compiled++; answer(2) })
        assertEquals(1, compiled)
        /* A verdict was changed afterwards. */
        assertEquals(3, answers.get("task1", false, { basis(2L) }) { compiled++; answer(3) }.pending)
        assertEquals(2, compiled)
        /* Another task, the team scores of the same task: answers of their own. */
        assertEquals(4, answers.get("task2", false, { basis(1L) }) { compiled++; answer(4) }.pending)
        assertEquals(5, answers.get("task1|team", false, { basis(2L) }) { compiled++; answer(5) }.pending)
        assertEquals(3, answers.get("task1", false, { basis(2L) }) { compiled++; answer(6) }.pending)
        assertEquals(4, compiled)
    }

    @Test
    @DisplayName("While verdicts are missing, an answer is compiled at most every two seconds; once the last verdict is there, at once")
    fun answersWhileJudgesAreAtWork() {
        var compiled = 0
        var time = 10_000L
        val answers = TaskScoreProgressHandler.Answers(4, 2000L) { time }
        assertEquals(1, answers.get("task1", false, { basis(1L, false) }) { compiled++; answer(1) }.pending)
        /* Verdicts arrive, the viewers keep asking. */
        for (signature in 2L..40L) {
            time += 50L
            assertEquals(1, answers.get("task1", false, { basis(signature, false) }) { compiled++; answer(2) }.pending)
        }
        assertEquals(1, compiled)
        time = 12_000L
        assertEquals(3, answers.get("task1", false, { basis(41L, false) }) { compiled++; answer(3) }.pending)
        assertEquals(2, compiled)
        time += 1_999L
        assertEquals(3, answers.get("task1", false, { basis(42L, false) }) { compiled++; answer(4) }.pending)
        /* The last verdict: not a moment later. */
        time += 1L
        assertEquals(0, answers.get("task1", false, { basis(43L, true) }) { compiled++; answer(0) }.pending)
        assertEquals(3, compiled)
        assertEquals(0, answers.get("task1", false, { basis(43L, true) }) { compiled++; answer(9) }.pending)
        assertEquals(3, compiled)
    }

    @Test
    @DisplayName("While judges have submissions of the task in their queue, the submissions are not even looked at more often than every two seconds")
    fun answersWithoutLooking() {
        var compiled = 0
        var looked = 0
        var time = 10_000L
        val answers = TaskScoreProgressHandler.Answers(4, 2000L) { time }
        fun ask(waiting: Boolean, signature: Long, final: Boolean, pending: Int) =
            answers.get("task1", waiting, { looked++; basis(signature, final) }) { compiled++; answer(pending) }.pending

        assertEquals(5, ask(true, 1L, false, 5))
        assertEquals(1 to 1, looked to compiled)
        for (signature in 2L..30L) {
            time += 60L
            assertEquals(5, ask(true, signature, false, 4))
        }
        assertEquals(1 to 1, looked to compiled)
        /* Two seconds after the answer was compiled, it is compiled again. */
        time = 12_000L
        assertEquals(3, ask(true, 31L, false, 3))
        assertEquals(2 to 2, looked to compiled)
        /* The queue of the judges is empty: now the submissions are looked at, and the answer is final. */
        time += 100L
        assertEquals(0, ask(false, 32L, true, 0))
        assertEquals(3 to 3, looked to compiled)
        /* An answer that is final is looked at every time, since nobody says when it changes; it is compiled when it has. */
        time += 100L
        assertEquals(0, ask(false, 32L, true, 9))
        assertEquals(0, ask(true, 32L, true, 9))
        assertEquals(5 to 3, looked to compiled)
        /* The queue is empty, but verdicts are missing all the same (after a restart of the server, say): as without the hint. */
        time += 100L
        assertEquals(0, ask(false, 33L, false, 2))
        time += 2_000L
        assertEquals(2, ask(false, 33L, false, 2))
        assertEquals(7 to 4, looked to compiled)
    }

    @Test
    @DisplayName("Only so many answers are kept; the ones that were not asked for the longest go first")
    fun answersAreLimited() {
        var compiled = 0
        val answers = TaskScoreProgressHandler.Answers(2, 2000L) { 0L }
        answers.get("a", false, { basis(1L) }) { compiled++; answer(1) }
        answers.get("b", false, { basis(1L) }) { compiled++; answer(2) }
        answers.get("a", false, { basis(1L) }) { compiled++; answer(3) }
        answers.get("c", false, { basis(1L) }) { compiled++; answer(4) }
        assertEquals(3, compiled)
        /* "a" was asked for after "b": it is still there, "b" is not. */
        assertEquals(1, answers.get("a", false, { basis(1L) }) { compiled++; answer(5) }.pending)
        assertEquals(6, answers.get("b", false, { basis(1L) }) { compiled++; answer(6) }.pending)
        assertEquals(4, compiled)
    }

    @Test
    @DisplayName("An answer that could not be compiled is compiled by the next request")
    fun answersAfterAFailure() {
        val answers = TaskScoreProgressHandler.Answers(4, 2000L) { 0L }
        var failed = false
        try {
            answers.get("task1", false, { basis(1L) }) { throw IllegalStateException("no scores") }
        } catch (e: IllegalStateException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(7, answers.get("task1", false, { basis(1L) }) { answer(7) }.pending)
        /* ... also when there was an answer before. */
        try {
            answers.get("task1", false, { basis(2L) }) { throw IllegalStateException("no scores") }
        } catch (e: IllegalStateException) {
            failed = false
        }
        assertFalse(failed)
        assertEquals(8, answers.get("task1", false, { basis(2L) }) { answer(8) }.pending)
    }

    @Test
    @DisplayName("While one request compiles an answer, others get the one that is kept and do not wait; the very first answer is waited for")
    fun answersForManyRequests() {
        val answers = TaskScoreProgressHandler.Answers(4, 2000L) { 0L }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            /* The very first answer: eight requests at the same moment, compiled once, the same answer for all. */
            val compiled = java.util.concurrent.atomic.AtomicInteger()
            val started = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val first = (1..8).map {
                pool.submit<Int> {
                    answers.get("task1", false, { basis(1L) }) {
                        compiled.incrementAndGet()
                        started.countDown()
                        release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        answer(1)
                    }.pending
                }
            }
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(100)
            assertTrue(first.none { it.isDone })
            release.countDown()
            assertEquals(List(8) { 1 }, first.map { it.get(5, java.util.concurrent.TimeUnit.SECONDS) })
            assertEquals(1, compiled.get())

            /* The basis has changed: one request compiles the new answer (slowly), the others get the old one at once. */
            val slowStarted = java.util.concurrent.CountDownLatch(1)
            val slowRelease = java.util.concurrent.CountDownLatch(1)
            val slow = pool.submit<Int> {
                answers.get("task1", false, { basis(2L) }) {
                    compiled.incrementAndGet()
                    slowStarted.countDown()
                    slowRelease.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    answer(2)
                }.pending
            }
            assertTrue(slowStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val others = (1..6).map { pool.submit<Int> { answers.get("task1", false, { basis(2L) }) { compiled.incrementAndGet(); answer(3) }.pending } }
            assertEquals(List(6) { 1 }, others.map { it.get(2, java.util.concurrent.TimeUnit.SECONDS) })
            assertFalse(slow.isDone)
            slowRelease.countDown()
            assertEquals(2, slow.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(2, compiled.get())
            assertEquals(2, answers.get("task1", false, { basis(2L) }) { compiled.incrementAndGet(); answer(4) }.pending)
            assertEquals(2, compiled.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    @DisplayName("A scorer scores a given set of submissions like the scorer it wraps; the team scores, if it has any")
    fun scoresOf() {
        val some = this.submissions.take(3)
        assertTrue(this.scorer.hasTeamScores)
        assertEquals(AvsTaskScorer(this.scoreable, 0.2, 1000.0, null).calculateScores(some.asSequence()), this.scorer.scoresOf(some, false))
        /* alpha1 and alpha2 have found two of the three videos between them. */
        val team = this.scorer.scoresOf(some, true)!!
        assertEquals(666.67, team["id-a1"]!!, 0.01)
        assertEquals(666.67, team["id-a2"]!!, 0.01)
        assertEquals(333.33, team["id-b1"]!!, 0.01)

        /* Without a scorer for team scores, the team scores are the scores of the teams as they are. */
        val plain = CachingTaskScorer(KisTaskScorer(this.scoreable, 1000.0, 500.0, 100.0, null))
        assertFalse(plain.hasTeamScores)
        assertEquals(plain.scoresOf(some, false), plain.scoresOf(some, true))
        assertEquals(KisTaskScorer(this.scoreable, 1000.0, 500.0, 100.0, null).calculateScores(some.asSequence()), plain.scoresOf(some, false))

        /* A scorer that does not score submissions has no scores to trace. */
        assertNull(CachingTaskScorer(NoOpTaskScorer(this.scoreable)).scoresOf(some, false))
        assertNull(CachingTaskScorer(NoOpTaskScorer(this.scoreable)).scoresOf(some, true))
    }
}
