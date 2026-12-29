package dres.api

import dev.dres.api.rest.handler.evaluation.admin.JudgementRatingHandler
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Tests for the sentence with which [JudgementRatingHandler] tells an administrator what has become of the
 * submissions that were selected for a verdict.
 */
class JudgementRatingMessageTest {

    @Test
    fun `all selected submissions have received the verdict`() {
        assertEquals("1 submission rated as correct.", JudgementRatingHandler.describe(ApiVerdictStatus.CORRECT, 1, 1, 0))
        assertEquals("12 submissions rated as wrong.", JudgementRatingHandler.describe(ApiVerdictStatus.WRONG, 12, 12, 0))
        assertEquals("2 submissions rated as undecided.", JudgementRatingHandler.describe(ApiVerdictStatus.UNDECIDABLE, 2, 2, 0))
    }

    @Test
    fun `a rule has ignored some of them`() {
        assertEquals(
            "2 of 3 selected submissions rated as correct; 1 ignored by a rule (limit of submissions per user, or a correct submission for the same video).",
            JudgementRatingHandler.describe(ApiVerdictStatus.CORRECT, 3, 2, 1)
        )
    }

    @Test
    fun `some of them were not waiting for a verdict anymore`() {
        assertEquals("1 of 3 selected submissions rated as wrong; 2 not waiting for a verdict anymore.", JudgementRatingHandler.describe(ApiVerdictStatus.WRONG, 3, 1, 0))
        assertEquals("0 of 1 selected submission rated as wrong; 1 not waiting for a verdict anymore.", JudgementRatingHandler.describe(ApiVerdictStatus.WRONG, 1, 0, 0))
        assertEquals(
            "5 of 10 selected submissions rated as correct; 3 ignored by a rule (limit of submissions per user, or a correct submission for the same video); 2 not waiting for a verdict anymore.",
            JudgementRatingHandler.describe(ApiVerdictStatus.CORRECT, 10, 5, 3)
        )
    }
}
