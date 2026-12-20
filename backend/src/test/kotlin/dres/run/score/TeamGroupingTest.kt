package dres.run.score

import dev.dres.run.score.TeamGrouping
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Tests for [TeamGrouping]: teams that belong together have the same name, apart from a trailing number.
 */
class TeamGroupingTest {

    @Test
    fun `group name is the team name without its trailing number`() {
        assertEquals("divexplore", TeamGrouping.groupName("divexplore01"))
        assertEquals("divexplore", TeamGrouping.groupName("divexplore2"))
        assertEquals("divexplore", TeamGrouping.groupName(" divexplore 02 "))
        assertEquals("team", TeamGrouping.groupName("team-3"))
        assertEquals("team", TeamGrouping.groupName("team_10"))
    }

    @Test
    fun `team name without a trailing number is its own group`() {
        assertEquals("vitrivr", TeamGrouping.groupName("vitrivr"))
        assertEquals("v1trivr", TeamGrouping.groupName("v1trivr"))
    }

    @Test
    fun `team name that is only a number is kept`() {
        assertEquals("42", TeamGrouping.groupName("42"))
    }

    @Test
    fun `teams of a group are represented by the first team of the group`() {
        val representatives = TeamGrouping.representatives(
            listOf(
                "t1" to "divexplore01",
                "t2" to "divexplore02",
                "t3" to "vibro1",
                "t4" to "solo",
                "t5" to "DiveXplore03"
            )
        )
        assertEquals(mapOf("t1" to "t1", "t2" to "t1", "t3" to "t3", "t4" to "t4", "t5" to "t1"), representatives)
    }
}
