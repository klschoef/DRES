package dres.run.score.scorer

import dev.dres.api.rest.types.collection.ApiMediaItem
import dev.dres.api.rest.types.collection.ApiMediaType
import dev.dres.api.rest.types.evaluation.submission.*
import dev.dres.data.model.run.interfaces.TaskId
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.score.Scoreable
import dev.dres.run.score.TeamGrouping
import dev.dres.run.score.scorer.AvsTaskScorer
import dev.dres.run.score.scorer.GroupedTaskScorer
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for [GroupedTaskScorer]: the teams of a group (same name, apart from a trailing number) are scored as if they
 * were a single team, and every team is assigned the score of its group.
 */
class GroupedTaskScorerTest {

    /** Two users of team "divexplore" and a single user of team "other"; every user is a team of their own. */
    private val teams = listOf("divexplore01-id", "divexplore02-id", "other1-id")
    private val representatives = TeamGrouping.representatives(
        listOf(teams[0] to "divexplore01", teams[1] to "divexplore02", teams[2] to "other1")
    )
    private val taskStartTime = 100_000L
    private val maxPointsPerTask = 1000.0
    private val penalty = 0.2
    private val scoreable = object : Scoreable {
        override val taskId: TaskId = "task1"
        override val teams: List<TeamId> = this@GroupedTaskScorerTest.teams
        override val duration: Long = 180L
        override val started: Long = this@GroupedTaskScorerTest.taskStartTime
        override val ended: Long? = null
    }
    private val videos = (1..3).map {
        ApiMediaItem("video$it", "video $it", ApiMediaType.VIDEO, "testCollection", "videos/$it", 10 * 60 * 1000L, 24f)
    }

    private fun userScorer() = AvsTaskScorer(this.scoreable, this.penalty, this.maxPointsPerTask, null)

    private fun teamScorer() = GroupedTaskScorer(
        AvsTaskScorer(GroupedTaskScorer.groupScoreable(this.scoreable, this.representatives), this.penalty, this.maxPointsPerTask, null),
        this.representatives,
        null
    )

    private fun submission(team: TeamId, status: ApiVerdictStatus, item: ApiMediaItem, time: Long) = ApiSubmission(
        "submission-$team-$time",
        team,
        "user-$team",
        "team-$team",
        "user-$team",
        this.taskStartTime + time,
        listOf(
            ApiAnswerSet(
                "answerset-$team-$time",
                status,
                "task1",
                listOf(ApiAnswer(ApiAnswerType.TEMPORAL, item, null, 10_000, 20_000))
            )
        )
    )

    @Test
    @DisplayName("Without submissions, every team has a team score of 0.0")
    fun noSubmissions() {
        val scores = teamScorer().calculateScores(emptySequence())
        Assertions.assertEquals(0.0, scores[teams[0]])
        Assertions.assertEquals(0.0, scores[teams[1]])
        Assertions.assertEquals(0.0, scores[teams[2]])
    }

    @Test
    @DisplayName("The correct videos of both users of a team count for the team score of both users")
    fun correctVideosOfBothUsersCount() {
        val subs = sequenceOf(
            submission(teams[0], ApiVerdictStatus.CORRECT, videos[0], 1_000),
            submission(teams[1], ApiVerdictStatus.CORRECT, videos[1], 2_000),
            submission(teams[2], ApiVerdictStatus.CORRECT, videos[0], 3_000)
        )

        /* User scores: every user found one of the two correct videos. */
        val userScores = userScorer().calculateScores(subs)
        Assertions.assertEquals(maxPointsPerTask / 2, userScores[teams[0]])
        Assertions.assertEquals(maxPointsPerTask / 2, userScores[teams[1]])
        Assertions.assertEquals(maxPointsPerTask / 2, userScores[teams[2]])

        /* Team scores: team "divexplore" found both videos, team "other" one of them. */
        val teamScores = teamScorer().calculateScores(subs)
        Assertions.assertEquals(maxPointsPerTask, teamScores[teams[0]])
        Assertions.assertEquals(maxPointsPerTask, teamScores[teams[1]])
        Assertions.assertEquals(maxPointsPerTask / 2, teamScores[teams[2]])
    }

    @Test
    @DisplayName("A wrong submission of one user before the correct one of the other user is a penalty for the team")
    fun wrongSubmissionOfOtherUserIsPenalty() {
        val subs = sequenceOf(
            submission(teams[0], ApiVerdictStatus.WRONG, videos[0], 1_000),
            submission(teams[1], ApiVerdictStatus.CORRECT, videos[0], 2_000)
        )
        val teamScores = teamScorer().calculateScores(subs)
        Assertions.assertEquals(maxPointsPerTask * (1.0 - penalty), teamScores[teams[0]]!!, 0.001)
        Assertions.assertEquals(maxPointsPerTask * (1.0 - penalty), teamScores[teams[1]]!!, 0.001)
        Assertions.assertEquals(0.0, teamScores[teams[2]])
    }
}
