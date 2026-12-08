package dres.integration

import dev.dres.api.rest.types.collection.time.ApiTemporalPoint
import dev.dres.api.rest.types.collection.time.ApiTemporalRange
import dev.dres.api.rest.types.collection.time.ApiTemporalUnit
import dev.dres.api.rest.types.template.tasks.ApiTarget
import dev.dres.api.rest.types.template.tasks.ApiTargetType
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.template.task.DbTargetType
import dev.dres.data.model.template.task.DbTaskTemplateTarget
import dev.dres.mgmt.TemplateManager
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.first
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

/**
 * Tests for task targets whose time range ends before it starts.
 *
 * Such a range used to be stored without complaint; afterwards, reading the template (e.g., for export or in the
 * template builder) failed with "Start point must be before End point in TemporalRange".
 */
class TemplateRangeValidationTest : AbstractDresIntegrationTest() {

    @BeforeAll
    fun initTemplateManager() {
        TemplateManager.init(store)
    }

    /** Creates a template with one task whose target is a segment of video1 with the given range (stored as is). */
    private fun templateWithStoredRange(startMs: Long, endMs: Long): Pair<String, String> {
        val col = createTestCollection()
        val template = createTemplateShell("range-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "Type", "Group", "KIS", "MEDIA_SEGMENT")
        val task = addTask(template, group, col, "Reversed-Task")
        store.transactional {
            task.targets.clear()
            task.targets.add(DbTaskTemplateTarget.new {
                this.type = DbTargetType.MEDIA_ITEM_TEMPORAL_RANGE
                this.item = col.items.asSequence().first { it.name == "video1" }
                this.start = startMs
                this.end = endMs
            })
        }
        return store.transactional(true) { template.id to col.items.asSequence().first { it.name == "video1" }.id }
    }

    @Test
    fun `template with a reversed stored range can still be read and exported`() {
        val (templateId, _) = templateWithStoredRange(20_000L, 10_000L)

        val api = TemplateManager.getTemplate(templateId)

        assertNotNull(api)
        val range = api!!.tasks.single().targets.single().range!!
        assertEquals("20000", range.start.value)
        assertEquals("10000", range.end.value)
        assertTrue(range.endsBeforeStart())
    }

    @Test
    fun `a reversed range names the task when it is used`() {
        templateWithStoredRange(20_000L, 10_000L)
        val error = assertThrows<IllegalArgumentException> {
            store.transactional(true) {
                DbTaskTemplateTarget.all().asSequence().filter { it.start == 20_000L && it.end == 10_000L }.first().range
            }
        }
        assertTrue(error.message!!.contains("'Reversed-Task'"), error.message)
    }

    @Test
    fun `saving a template with a reversed target range is refused`() {
        val (templateId, itemId) = templateWithStoredRange(10_000L, 20_000L)
        val api = TemplateManager.getTemplate(templateId)!!
        val reversed = ApiTarget(
            type = ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE,
            target = itemId,
            range = ApiTemporalRange(ApiTemporalPoint("30", ApiTemporalUnit.SECONDS), ApiTemporalPoint("12", ApiTemporalUnit.SECONDS))
        )
        val changed = api.copy(tasks = api.tasks.map { it.copy(targets = listOf(reversed)) })

        val error = assertThrows<IllegalArgumentException> { TemplateManager.updateTemplate(changed) }
        assertTrue(error.message!!.contains("'Reversed-Task'"), error.message)

        /* The stored template is unchanged. */
        val stored = TemplateManager.getTemplate(templateId)!!.tasks.single().targets.single().range!!
        assertEquals("10000", stored.start.value)
        assertEquals("20000", stored.end.value)
    }

    @Test
    fun `saving a template with an ordered range still works`() {
        val (templateId, itemId) = templateWithStoredRange(10_000L, 20_000L)
        val api = TemplateManager.getTemplate(templateId)!!
        val ordered = ApiTarget(
            type = ApiTargetType.MEDIA_ITEM_TEMPORAL_RANGE,
            target = itemId,
            range = ApiTemporalRange(ApiTemporalPoint("12", ApiTemporalUnit.SECONDS), ApiTemporalPoint("30", ApiTemporalUnit.SECONDS))
        )
        TemplateManager.updateTemplate(api.copy(tasks = api.tasks.map { it.copy(targets = listOf(ordered)) }))

        val stored = TemplateManager.getTemplate(templateId)!!.tasks.single().targets.single().range!!
        assertEquals("12000", stored.start.value)
        assertEquals("30000", stored.end.value)
    }
}
