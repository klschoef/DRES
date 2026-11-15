package dres.run

import dev.dres.run.ViewerRegistry
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ViewerRegistryTest {

    @Test
    fun newestViewerReplacesOlderOne() {
        val evaluation = "eval-newest"
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))

        /* A second viewer takes over ... */
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-b"))

        /* ... and the first one is refused from then on, while the second one stays active. */
        assertFalse(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-b"))
        assertFalse(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))
    }

    @Test
    fun usersAndEvaluationsAreIndependent() {
        assertTrue(ViewerRegistry.claim("eval-x", "user-1", "tab-a"))
        assertTrue(ViewerRegistry.claim("eval-x", "user-2", "tab-b"))
        assertTrue(ViewerRegistry.claim("eval-y", "user-1", "tab-c"))
        assertTrue(ViewerRegistry.claim("eval-x", "user-1", "tab-a"))
        assertTrue(ViewerRegistry.claim("eval-x", "user-2", "tab-b"))
    }

    @Test
    fun clearForgetsViewersOfEvaluation() {
        val evaluation = "eval-clear"
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-b"))
        assertFalse(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))
        ViewerRegistry.clear(evaluation)
        assertTrue(ViewerRegistry.claim(evaluation, "user-1", "tab-a"))
    }
}
