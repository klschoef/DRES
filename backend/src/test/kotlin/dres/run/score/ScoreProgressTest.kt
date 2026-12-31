package dres.run.score

import dev.dres.api.rest.types.collection.ApiMediaItem
import dev.dres.api.rest.types.collection.ApiMediaType
import dev.dres.api.rest.types.evaluation.submission.*
import dev.dres.data.model.run.interfaces.TaskId
import dev.dres.data.model.submissions.Submission
import dev.dres.data.model.submissions.VerdictStatus
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.score.ScoreProgress
import dev.dres.run.score.Scoreable
import dev.dres.run.score.TeamGrouping
import dev.dres.run.score.scorer.AvsTaskScorer
import dev.dres.run.score.scorer.GroupedTaskScorer
import dev.dres.run.score.scorer.KisTaskScorer
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for [ScoreProgress]: how the scores of a task developed in the course of the task, as the viewers show it in
 * the winner animation at the end of a task.
 */
class ScoreProgressTest {

    private val teams = listOf("a", "b", "c")
    private val start = 100_000L
    private val duration = 300L
    private val end = start + duration * 1000L

    private val scoreable = object : Scoreable {
        override val taskId: TaskId = "task1"
        override val teams: List<TeamId> = this@ScoreProgressTest.teams
        override val duration: Long = this@ScoreProgressTest.duration
        override val started: Long = this@ScoreProgressTest.start
        override val ended: Long? = null
    }

    private val videos = (1..6).map {
        ApiMediaItem("video$it", "video $it", ApiMediaType.VIDEO, "testCollection", "videos/$it", 10 * 60 * 1000L, 24f)
    }

    /** Known-item search: 1000 points at the start, 500 at the end, 100 off per wrong submission before the correct one. */
    private val kis = KisTaskScorer(this.scoreable, 1000.0, 500.0, 100.0, null)

    /** Ad-hoc search: the share of the correct videos a team has found, with a fifth off per wrong submission for a video. */
    private val avs = AvsTaskScorer(this.scoreable, 0.2, 1000.0, null)

    private var counter = 0

    /** A submission of a team, the given number of milliseconds after the start of the task. */
    private fun submission(team: TeamId, status: ApiVerdictStatus, time: Long, item: ApiMediaItem = this.videos[0]): ApiSubmission {
        val id = this.counter++
        return ApiSubmission(
            "submission-$id", team, "user-$team", "team-$team", "user-$team", this.start + time,
            listOf(ApiAnswerSet("answerset-$id", status, "task1", listOf(ApiAnswer(ApiAnswerType.TEMPORAL, item, null, 10_000, 20_000))))
        )
    }

    private fun trace(
        submissions: Collection<Submission>,
        limit: Int = 5,
        maxMoments: Int = ScoreProgress.MAX_MOMENTS,
        scores: (List<Submission>) -> Map<TeamId, Double> = { this.kis.calculateScores(it.asSequence()) }
    ) = ScoreProgress.trace(submissions, this.teams, { it }, this.start, this.end, limit, maxMoments, scores)

    private fun step(time: Long, score: Double, correct: Int, wrong: Int) = ScoreProgress.Step(time, score, correct, wrong)

    @Test
    @DisplayName("Without submissions, there is nothing to trace")
    fun noSubmissions() {
        val trace = trace(emptyList())
        Assertions.assertEquals(0, trace.pending)
        Assertions.assertEquals(0, trace.scored)
        Assertions.assertTrue(trace.contestants.isEmpty())
    }

    @Test
    @DisplayName("Known-item search: a team gets its score when its correct submission arrives; wrong submissions before it are counted")
    fun knownItemSearch() {
        val trace = trace(listOf(
            submission("a", ApiVerdictStatus.CORRECT, 30_000),
            submission("b", ApiVerdictStatus.WRONG, 40_000),
            submission("b", ApiVerdictStatus.CORRECT, 60_000),
            submission("c", ApiVerdictStatus.WRONG, 70_000)
        ))

        Assertions.assertEquals(listOf("a", "b"), trace.contestants.map { it.id })
        Assertions.assertEquals(listOf(1, 2), trace.contestants.map { it.rank })
        Assertions.assertEquals(2, trace.scored)
        Assertions.assertEquals(0, trace.pending)

        /* 500 + 500 * (1 - 30 / 300) = 950 */
        Assertions.assertEquals(950.0, trace.contestants[0].score, 0.001)
        Assertions.assertEquals(listOf(step(30_000, 950.0, 1, 0)), trace.contestants[0].steps)

        /* 500 + 500 * (1 - 60 / 300) - 100 = 800 */
        Assertions.assertEquals(800.0, trace.contestants[1].score, 0.001)
        Assertions.assertEquals(listOf(step(40_000, 0.0, 0, 1), step(60_000, 800.0, 1, 1)), trace.contestants[1].steps)
    }

    @Test
    @DisplayName("The scores at the end of the trace are those the scorer gives for all submissions")
    fun finalScoresAreThoseOfTheTask() {
        val submissions = listOf(
            submission("a", ApiVerdictStatus.WRONG, 5_000),
            submission("a", ApiVerdictStatus.CORRECT, 12_345),
            submission("b", ApiVerdictStatus.CORRECT, 200_000),
            submission("c", ApiVerdictStatus.WRONG, 100_000),
            submission("c", ApiVerdictStatus.WRONG, 150_000),
            submission("c", ApiVerdictStatus.CORRECT, 250_000)
        )
        val expected = this.kis.calculateScores(submissions.asSequence())
        val trace = trace(submissions)

        Assertions.assertEquals(3, trace.contestants.size)
        trace.contestants.forEach {
            Assertions.assertEquals(expected[it.id]!!, it.score, 0.0001, "score of ${it.id}")
            Assertions.assertEquals(it.score, it.steps.last().score, 0.0001, "last step of ${it.id}")
        }
        Assertions.assertEquals(listOf("a", "b", "c"), trace.contestants.map { it.id })
    }

    @Test
    @DisplayName("Ad-hoc search: the score of a team changes when another team finds a video it has not found")
    fun adHocSearch() {
        val trace = trace(
            listOf(
                submission("a", ApiVerdictStatus.CORRECT, 10_000, videos[0]),
                submission("b", ApiVerdictStatus.CORRECT, 20_000, videos[1]),
                submission("a", ApiVerdictStatus.CORRECT, 30_000, videos[1]),
                submission("b", ApiVerdictStatus.WRONG, 40_000, videos[2])
            )
        ) { this.avs.calculateScores(it.asSequence()) }

        Assertions.assertEquals(listOf("a", "b"), trace.contestants.map { it.id })
        /* a: the only video, then one of two, then both of them. */
        Assertions.assertEquals(
            listOf(step(10_000, 1000.0, 1, 0), step(20_000, 500.0, 1, 0), step(30_000, 1000.0, 2, 0)),
            trace.contestants[0].steps
        )
        /* b: one of two videos; then a wrong submission for a third video costs a fifth of a video. */
        Assertions.assertEquals(
            listOf(step(20_000, 500.0, 1, 0), step(40_000, 400.0, 1, 1)),
            trace.contestants[1].steps
        )
        Assertions.assertEquals(400.0, trace.contestants[1].score, 0.001)
    }

    @Test
    @DisplayName("Submissions without a verdict are counted as pending, and neither as correct nor as wrong")
    fun pendingSubmissions() {
        val trace = trace(
            listOf(
                submission("a", ApiVerdictStatus.CORRECT, 10_000, videos[0]),
                submission("a", ApiVerdictStatus.INDETERMINATE, 20_000, videos[1]),
                submission("b", ApiVerdictStatus.INDETERMINATE, 30_000, videos[2]),
                submission("b", ApiVerdictStatus.UNDECIDABLE, 40_000, videos[3])
            )
        ) { this.avs.calculateScores(it.asSequence()) }

        Assertions.assertEquals(2, trace.pending)
        Assertions.assertEquals(listOf("a"), trace.contestants.map { it.id })
        Assertions.assertEquals(listOf(step(10_000, 1000.0, 1, 0)), trace.contestants[0].steps)
    }

    @Test
    @DisplayName("Contestants with the same score in whole points share a rank; whoever has had the score for longer comes first")
    fun sameScoreSameRank() {
        /* The scores are set by the test: c reaches 700 first, a reaches 700.3 later, b has 900 from the start. */
        val scores: (List<Submission>) -> Map<TeamId, Double> = { arrived ->
            mapOf(
                "a" to (if (arrived.size >= 3) 700.3 else 0.0),
                "b" to 900.0,
                "c" to (if (arrived.size >= 2) 700.0 else 0.0)
            )
        }
        val trace = trace(
            listOf(
                submission("b", ApiVerdictStatus.CORRECT, 1_000),
                submission("c", ApiVerdictStatus.CORRECT, 2_000),
                submission("a", ApiVerdictStatus.CORRECT, 3_000)
            ),
            scores = scores
        )

        Assertions.assertEquals(listOf("b", "c", "a"), trace.contestants.map { it.id })
        Assertions.assertEquals(listOf(1, 2, 2), trace.contestants.map { it.rank })
    }

    @Test
    @DisplayName("Contestants with the same score that reached it at the same time are listed in the order they are given in")
    fun sameScoreSameTime() {
        val trace = trace(
            listOf(submission("c", ApiVerdictStatus.CORRECT, 1_000), submission("b", ApiVerdictStatus.CORRECT, 1_000)),
            scores = { mapOf("a" to 0.0, "b" to 500.0, "c" to 500.0) }
        )
        Assertions.assertEquals(listOf("b", "c"), trace.contestants.map { it.id })
        Assertions.assertEquals(listOf(1, 1), trace.contestants.map { it.rank })
    }

    @Test
    @DisplayName("Only the best contestants are listed, up to the limit; how many have a score is stated")
    fun limit() {
        val submissions = listOf(
            submission("a", ApiVerdictStatus.CORRECT, 10_000),
            submission("b", ApiVerdictStatus.CORRECT, 20_000),
            submission("c", ApiVerdictStatus.CORRECT, 30_000)
        )
        val two = trace(submissions, limit = 2)
        Assertions.assertEquals(listOf("a", "b"), two.contestants.map { it.id })
        Assertions.assertEquals(3, two.scored)

        Assertions.assertTrue(trace(submissions, limit = 0).contestants.isEmpty())
        Assertions.assertEquals(3, trace(submissions, limit = 10).contestants.size)
    }

    @Test
    @DisplayName("A contestant whose score is below half a point is not among the best")
    fun noPointsNoPlace() {
        val trace = trace(
            listOf(submission("a", ApiVerdictStatus.CORRECT, 1_000), submission("b", ApiVerdictStatus.CORRECT, 2_000)),
            scores = { mapOf("a" to 0.4, "b" to 0.6) }
        )
        Assertions.assertEquals(listOf("b"), trace.contestants.map { it.id })
        Assertions.assertEquals(1, trace.scored)
    }

    @Test
    @DisplayName("The scorer is given the submissions that had arrived by each moment, in the order of time, whatever order they are in")
    fun prefixesInTheOrderOfTime() {
        val first = submission("a", ApiVerdictStatus.WRONG, 1_000)
        val second = submission("b", ApiVerdictStatus.CORRECT, 2_000)
        val third = submission("a", ApiVerdictStatus.CORRECT, 3_000)
        val seen = ArrayList<List<String>>()
        val scores: (List<Submission>) -> Map<TeamId, Double> = { arrived ->
            seen.add(arrived.map { it.submissionId })
            this.kis.calculateScores(arrived.asSequence())
        }

        val shuffled = trace(listOf(third, first, second), scores = scores)

        Assertions.assertEquals(
            listOf(
                listOf(first.submissionId),
                listOf(first.submissionId, second.submissionId),
                listOf(first.submissionId, second.submissionId, third.submissionId)
            ),
            seen
        )
        Assertions.assertEquals(trace(listOf(first, second, third)), shuffled)
    }

    @Test
    @DisplayName("Submissions that arrived at the same time belong to the same moment")
    fun sameTimeSameMoment() {
        val submissions = listOf(
            submission("a", ApiVerdictStatus.CORRECT, 5_000),
            submission("b", ApiVerdictStatus.CORRECT, 5_000),
            submission("c", ApiVerdictStatus.CORRECT, 9_000)
        )
        Assertions.assertEquals(listOf(2, 3), ScoreProgress.moments(submissions, 240))

        var calls = 0
        val trace = trace(submissions, scores = { calls++; this.kis.calculateScores(it.asSequence()) })
        Assertions.assertEquals(2, calls)
        Assertions.assertEquals(listOf(5_000L), trace.contestants[0].steps.map { it.time })
        Assertions.assertEquals(listOf(5_000L), trace.contestants[1].steps.map { it.time })
    }

    @Test
    @DisplayName("With more submissions than moments, the scores are calculated for a limited number of moments, the last of which is the end")
    fun limitedNumberOfMoments() {
        /*
         * 1000 submissions, one per 250 ms: team a finds a new video with every tenth of them and submits wrong
         * segments of that video afterwards, which costs nothing; team b finds every fifth of these videos, later.
         */
        val many = (0 until 100).map { ApiMediaItem("many$it", "many $it", ApiMediaType.VIDEO, "testCollection", "many/$it", 600_000L, 24f) }
        val submissions = (0 until 1000).map { index ->
            when {
                index % 10 == 0 -> submission("a", ApiVerdictStatus.CORRECT, index * 250L, many[index / 10])
                index % 50 == 7 -> submission("b", ApiVerdictStatus.CORRECT, index * 250L, many[index / 10])
                else -> submission("a", ApiVerdictStatus.WRONG, index * 250L, many[index / 10])
            }
        }
        val moments = ScoreProgress.moments(submissions, 40)
        Assertions.assertEquals(40, moments.size)
        Assertions.assertEquals(1000, moments.last())
        Assertions.assertEquals(moments.sorted().distinct(), moments)
        /* At even distances: 25 submissions per moment. */
        Assertions.assertEquals((1..40).map { it * 25 }, moments)

        var calls = 0
        val trace = trace(submissions, maxMoments = 40) { calls++; this.avs.calculateScores(it.asSequence()) }
        Assertions.assertEquals(40, calls)
        Assertions.assertEquals(listOf("a", "b"), trace.contestants.map { it.id })
        val expected = this.avs.calculateScores(submissions.asSequence())
        val (a, b) = trace.contestants
        Assertions.assertEquals(1000.0, a.score, 0.0001)
        Assertions.assertEquals(expected["a"]!!, a.score, 0.0001)
        Assertions.assertEquals(200.0, b.score, 0.0001)
        Assertions.assertEquals(expected["b"]!!, b.score, 0.0001)
        Assertions.assertEquals(100, a.steps.last().correct)
        Assertions.assertEquals(880, a.steps.last().wrong)
        Assertions.assertEquals(20, b.steps.last().correct)
        for (contestant in trace.contestants) {
            Assertions.assertTrue(contestant.steps.size <= 40)
            Assertions.assertEquals(contestant.steps.map { it.time }.sorted().distinct(), contestant.steps.map { it.time })
            /* The numbers of submissions only grow. */
            Assertions.assertEquals(contestant.steps.map { it.correct }.sorted(), contestant.steps.map { it.correct })
            Assertions.assertEquals(contestant.steps.map { it.wrong }.sorted(), contestant.steps.map { it.wrong })
        }
        /* The last moment is the one of the last submission. */
        Assertions.assertEquals(999 * 250L, a.steps.last().time)
    }

    @Test
    @DisplayName("Fewer moments than the limit: one per time at which submissions arrived")
    fun allMoments() {
        val submissions = (0 until 7).map { submission("a", ApiVerdictStatus.WRONG, it * 1_000L) }
        Assertions.assertEquals((1..7).toList(), ScoreProgress.moments(submissions, 7))
        Assertions.assertEquals((1..7).toList(), ScoreProgress.moments(submissions, 240))
        Assertions.assertEquals(listOf(7), ScoreProgress.moments(submissions, 1))
        Assertions.assertEquals(listOf(3, 7), ScoreProgress.moments(submissions, 2))
        Assertions.assertTrue(ScoreProgress.moments(emptyList(), 240).isEmpty())
    }

    @Test
    @DisplayName("Times are counted from the start of the task and stay within the task")
    fun timesWithinTheTask() {
        val early = submission("a", ApiVerdictStatus.WRONG, -3_000)
        val late = submission("a", ApiVerdictStatus.CORRECT, this.duration * 1000L + 2_000)
        val trace = trace(listOf(early, late), scores = { mapOf("a" to (if (it.size == 2) 600.0 else 0.0)) })

        Assertions.assertEquals(listOf(step(0, 0.0, 0, 1), step(this.duration * 1000L, 600.0, 1, 1)), trace.contestants.single().steps)
    }

    @Test
    @DisplayName("Two moments that fall on the same time of the task are one step")
    fun momentsAtTheSameTime() {
        /* Both before the start of the task: both are displayed at its start. */
        val trace = trace(
            listOf(submission("a", ApiVerdictStatus.WRONG, -3_000), submission("a", ApiVerdictStatus.CORRECT, -1_000)),
            scores = { mapOf("a" to (if (it.size == 2) 600.0 else 0.0)) }
        )
        Assertions.assertEquals(listOf(step(0, 600.0, 1, 1)), trace.contestants.single().steps)
    }

    @Test
    @DisplayName("A score that is negative or not a number counts as zero")
    fun saneScores() {
        val trace = trace(
            listOf(submission("a", ApiVerdictStatus.CORRECT, 1_000), submission("b", ApiVerdictStatus.CORRECT, 2_000), submission("c", ApiVerdictStatus.CORRECT, 3_000)),
            scores = { mapOf("a" to Double.NaN, "b" to -5.0, "c" to Double.POSITIVE_INFINITY) }
        )
        Assertions.assertTrue(trace.contestants.isEmpty())
        Assertions.assertEquals(0, trace.scored)
    }

    @Test
    @DisplayName("A contestant the scorer does not mention has no score; submissions of teams that are no contestants are ignored")
    fun unknownTeams() {
        val trace = ScoreProgress.trace(
            listOf(submission("a", ApiVerdictStatus.CORRECT, 1_000), submission("x", ApiVerdictStatus.CORRECT, 2_000)),
            listOf("a", "b"),
            { if (it == "x") null else it },
            this.start,
            this.end,
            5
        ) { mapOf("a" to 300.0, "x" to 900.0) }

        Assertions.assertEquals(listOf("a"), trace.contestants.map { it.id })
        Assertions.assertEquals(listOf(step(1_000, 300.0, 1, 0)), trace.contestants.single().steps)
    }

    @Test
    @DisplayName("Team scores: the submissions of the users of a team count for the team, which is scored as a single team")
    fun teamScores() {
        val users = listOf("alpha1-id" to "alpha1", "alpha2-id" to "alpha2", "beta1-id" to "beta1")
        val representatives = TeamGrouping.representatives(users)
        val groupScoreable = object : Scoreable by this.scoreable {
            override val teams: List<TeamId> = users.map { it.first }
        }
        val scorer = GroupedTaskScorer(
            AvsTaskScorer(GroupedTaskScorer.groupScoreable(groupScoreable, representatives), 0.2, 1000.0, null),
            representatives,
            null
        )
        val trace = ScoreProgress.trace(
            listOf(
                submission("alpha1-id", ApiVerdictStatus.CORRECT, 10_000, videos[0]),
                submission("beta1-id", ApiVerdictStatus.CORRECT, 15_000, videos[1]),
                submission("alpha2-id", ApiVerdictStatus.CORRECT, 20_000, videos[1]),
                submission("alpha2-id", ApiVerdictStatus.WRONG, 25_000, videos[2])
            ),
            listOf("alpha1-id", "beta1-id"),
            { representatives[it] },
            this.start,
            this.end,
            5
        ) { scorer.calculateScores(it.asSequence()) }

        Assertions.assertEquals(listOf("alpha1-id", "beta1-id"), trace.contestants.map { it.id })
        /* alpha: one video, then one of two, then both, then a wrong submission for a third video. */
        Assertions.assertEquals(
            listOf(step(10_000, 1000.0, 1, 0), step(15_000, 500.0, 1, 0), step(20_000, 1000.0, 2, 0), step(25_000, 900.0, 2, 1)),
            trace.contestants[0].steps
        )
        Assertions.assertEquals(listOf(step(15_000, 500.0, 1, 0)), trace.contestants[1].steps)
    }

    @Test
    @DisplayName("Standings: who has points with the given scores, ranked like a trace, without steps; pending submissions are counted")
    fun standings() {
        val submissions = listOf(
            submission("a", ApiVerdictStatus.CORRECT, 10_000),
            submission("b", ApiVerdictStatus.WRONG, 20_000),
            submission("c", ApiVerdictStatus.INDETERMINATE, 30_000),
            submission("c", ApiVerdictStatus.INDETERMINATE, 40_000)
        )
        val standings = ScoreProgress.standings(submissions, this.teams, mapOf("a" to 700.4, "b" to 700.0, "c" to 0.2), 5)
        Assertions.assertEquals(2, standings.pending)
        Assertions.assertEquals(2, standings.scored)
        /* The same score in whole points: the same rank, in the order of the contestants. c has less than half a point. */
        Assertions.assertEquals(listOf("a", "b"), standings.contestants.map { it.id })
        Assertions.assertEquals(listOf(1, 1), standings.contestants.map { it.rank })
        Assertions.assertEquals(listOf(700.4, 700.0), standings.contestants.map { it.score })
        Assertions.assertTrue(standings.contestants.all { it.steps.isEmpty() })

        /* The best first, whatever the order of the contestants; ranks as in a trace (1, 2, 2, 4). */
        val ranked = ScoreProgress.standings(emptyList(), listOf("a", "b", "c", "d"), mapOf("a" to 5.0, "b" to 20.0, "c" to 5.0, "d" to 1.0), 5)
        Assertions.assertEquals(listOf("b", "a", "c", "d"), ranked.contestants.map { it.id })
        Assertions.assertEquals(listOf(1, 2, 2, 4), ranked.contestants.map { it.rank })
        Assertions.assertEquals(0, ranked.pending)

        /* Only as many as asked for; how many have points is stated all the same. */
        val limited = ScoreProgress.standings(emptyList(), listOf("a", "b", "c", "d"), mapOf("a" to 5.0, "b" to 20.0, "c" to 5.0, "d" to 1.0), 2)
        Assertions.assertEquals(listOf("b", "a"), limited.contestants.map { it.id })
        Assertions.assertEquals(4, limited.scored)
        Assertions.assertTrue(ScoreProgress.standings(emptyList(), this.teams, mapOf("a" to 5.0), 0).contestants.isEmpty())

        /* Nobody has points; scores that are no numbers or negative count as none; a contestant listed twice is listed once. */
        val nobody = ScoreProgress.standings(submissions, this.teams, mapOf("a" to Double.NaN, "b" to -5.0), 5)
        Assertions.assertTrue(nobody.contestants.isEmpty())
        Assertions.assertEquals(0, nobody.scored)
        Assertions.assertEquals(listOf("a"), ScoreProgress.standings(emptyList(), listOf("a", "a"), mapOf("a" to 3.0, "z" to 9.0), 5).contestants.map { it.id })
    }

    @Test
    @DisplayName("Standings and a trace of the same submissions list the same contestants with the same scores")
    fun standingsLikeTrace() {
        val submissions = listOf(
            submission("a", ApiVerdictStatus.WRONG, 5_000),
            submission("a", ApiVerdictStatus.CORRECT, 60_000),
            submission("b", ApiVerdictStatus.CORRECT, 30_000),
            submission("c", ApiVerdictStatus.WRONG, 90_000)
        )
        val trace = trace(submissions)
        val standings = ScoreProgress.standings(submissions, this.teams, this.kis.calculateScores(submissions.asSequence()), 5)
        Assertions.assertEquals(trace.contestants.map { Triple(it.id, it.rank, it.score) }, standings.contestants.map { Triple(it.id, it.rank, it.score) })
        Assertions.assertEquals(trace.scored, standings.scored)
        Assertions.assertEquals(trace.pending, standings.pending)
    }

    @Test
    @DisplayName("The verdict of a submission with several answers: correct, if one of them is")
    fun verdictOfSubmission() {
        fun withStatuses(vararg statuses: ApiVerdictStatus) = ApiSubmission(
            "s", "a", "user-a", "team-a", "user-a", this.start,
            statuses.mapIndexed { index, status -> ApiAnswerSet("as-$index", status, "task1", emptyList()) }
        )
        Assertions.assertEquals(VerdictStatus.CORRECT, ScoreProgress.verdict(withStatuses(ApiVerdictStatus.WRONG, ApiVerdictStatus.CORRECT)))
        Assertions.assertEquals(VerdictStatus.WRONG, ScoreProgress.verdict(withStatuses(ApiVerdictStatus.INDETERMINATE, ApiVerdictStatus.WRONG)))
        Assertions.assertEquals(VerdictStatus.INDETERMINATE, ScoreProgress.verdict(withStatuses(ApiVerdictStatus.UNDECIDABLE, ApiVerdictStatus.INDETERMINATE)))
        Assertions.assertEquals(VerdictStatus.UNDECIDABLE, ScoreProgress.verdict(withStatuses(ApiVerdictStatus.UNDECIDABLE)))
        Assertions.assertEquals(VerdictStatus.UNDECIDABLE, ScoreProgress.verdict(withStatuses()))
    }
}
