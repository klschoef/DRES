package dres.mgmt

import dev.dres.mgmt.TemplateManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

/**
 * Tests for the maximum number of users per team (maxUsersPerTeam in the configuration).
 */
class TeamSizeLimitTest {

    @AfterEach
    fun reset() {
        TemplateManager.maxUsersPerTeam = 0
    }

    @Test
    fun `team size is not limited by default`() {
        assertDoesNotThrow { TemplateManager.requireTeamSize("Team A", 50) }
    }

    @Test
    fun `team may have as many users as the limit allows`() {
        TemplateManager.maxUsersPerTeam = 2
        assertDoesNotThrow { TemplateManager.requireTeamSize("Team A", 0) }
        assertDoesNotThrow { TemplateManager.requireTeamSize("Team A", 2) }
    }

    @Test
    fun `team with more users than the limit is refused with a message naming the team`() {
        TemplateManager.maxUsersPerTeam = 2
        val error = assertThrows<IllegalArgumentException> { TemplateManager.requireTeamSize("Team A", 3) }
        assertTrue(error.message!!.contains("Team A"))
    }
}
