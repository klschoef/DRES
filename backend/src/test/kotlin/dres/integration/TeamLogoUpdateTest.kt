package dres.integration

import dev.dres.api.rest.types.evaluation.ApiTeamRename
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.run.DbEvaluation
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.team.DbTeam
import dev.dres.mgmt.TeamLogoUpdate
import kotlinx.dnq.query.addAll
import kotlinx.dnq.query.asSequence
import org.joda.time.DateTime
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Tests for [TeamLogoUpdate]: the logos of the teams of an evaluation are updated from the evaluation template the
 * evaluation was created from, and nothing else is.
 */
class TeamLogoUpdateTest : AbstractDresIntegrationTest() {

    companion object {
        /** Every template of these tests is created at a time of its own, as templates are. */
        private val clock = AtomicLong(1_800_000_000_000L)
    }

    private fun logo(text: String): ByteArray = "logo:$text".toByteArray()

    /** A team to be: its name, its logo (if any) and its members. */
    private class Spec(val name: String, val logo: ByteArray? = null, val members: List<DbUser> = emptyList())

    private fun template(name: String = "logos-${UUID.randomUUID()}", vararg teams: Spec, created: Long? = clock.addAndGet(1000)): DbEvaluationTemplate = store.transactional {
        val template = DbEvaluationTemplate.new {
            this.name = name
            this.instance = false
            this.created = created?.let { DateTime(it) }
            this.modified = created?.let { DateTime(it) }
        }
        teams.forEach { add(template, it) }
        template
    }

    /** Adds a team to a template; requires a transaction. */
    private fun add(template: DbEvaluationTemplate, spec: Spec): DbTeam {
        val team = DbTeam.new {
            id = UUID.randomUUID().toString()
            this.name = spec.name
            color = "#336699"
            spec.logo?.let { this.logo = ByteArrayInputStream(it) }
            users.addAll(spec.members)
        }
        template.teams.add(team)
        return team
    }

    private fun evaluation(template: DbEvaluationTemplate, remember: Boolean = true): DbEvaluation {
        val evaluation = createEvaluation(template, "logos-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        if (remember) {
            store.transactional { evaluation.sourceTemplateId = template.id }
        }
        return evaluation
    }

    private fun team(template: DbEvaluationTemplate, name: String): DbTeam = template.teams.asSequence().first { it.name == name }

    /** The logos of the teams of a template, by the names of the teams; requires a transaction. */
    private fun logos(template: DbEvaluationTemplate): Map<String, String?> =
        template.teams.asSequence().associate { it.name to it.logo?.use { stream -> String(stream.readBytes()) } }

    private fun update(evaluation: DbEvaluation) = store.transactional {
        TeamLogoUpdate.update(evaluation, TeamLogoUpdate.sourceOf(evaluation) ?: fail("The template of the evaluation was not found."))
    }

    // ── Logos ──────────────────────────────────────────────────────────────────

    @Test
    fun `teams with another logo in the template receive it, the others keep theirs`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1")), Spec("beta", logo("b1")), Spec("gamma")))
        val evaluation = evaluation(template)
        val ids = store.transactional(true) { evaluation.template.teams.asSequence().associate { it.name to it.id } }
        store.transactional {
            team(template, "alpha").logo = ByteArrayInputStream(logo("a2"))
            team(template, "gamma").logo = ByteArrayInputStream(logo("g1"))
        }

        val result = update(evaluation)

        assertEquals(listOf("alpha", "gamma"), result.updated)
        assertEquals(listOf("beta"), result.unchanged)
        assertEquals(emptyList<String>(), result.withoutLogo)
        assertEquals(emptyList<String>(), result.onlyInEvaluation + result.onlyInTemplate + result.membersChanged)
        assertEquals(emptyList<ApiTeamRename>(), result.renamed)
        store.transactional(true) {
            assertEquals(template.id, result.templateId)
            assertEquals(template.name, result.templateName)
            assertEquals(mapOf("alpha" to "logo:a2", "beta" to "logo:b1", "gamma" to "logo:g1"), logos(evaluation.template))
            assertEquals(mapOf("alpha" to "logo:a2", "beta" to "logo:b1", "gamma" to "logo:g1"), logos(template), "The template is only read.")
            assertEquals(ids, evaluation.template.teams.asSequence().associate { it.name to it.id }, "The teams of the evaluation are the same teams as before.")
        }
    }

    @Test
    fun `nothing is changed when every logo is the one of the template, however often it is asked for`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1")), Spec("beta", logo("b1"))))
        val evaluation = evaluation(template)

        repeat(2) {
            val result = update(evaluation)
            assertEquals(emptyList<String>(), result.updated)
            assertEquals(listOf("alpha", "beta"), result.unchanged)
        }
        store.transactional { team(template, "beta").logo = ByteArrayInputStream(logo("b2")) }
        assertEquals(listOf("beta"), update(evaluation).updated)
        val again = update(evaluation)
        assertEquals(emptyList<String>(), again.updated, "A logo that has been taken over is not taken over again.")
        assertEquals(listOf("alpha", "beta"), again.unchanged)
    }

    @Test
    fun `teams without a logo on either side are listed, and a logo the template no longer has is kept`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1")), Spec("beta"), Spec("gamma")))
        val evaluation = evaluation(template)
        store.transactional {
            team(template, "alpha").logo = null
            team(template, "gamma").logo = ByteArrayInputStream(ByteArray(0)) /* An empty logo is no logo. */
        }

        val result = update(evaluation)

        assertEquals(emptyList<String>(), result.updated)
        assertEquals(listOf("alpha"), result.unchanged)
        assertEquals(listOf("beta", "gamma"), result.withoutLogo)
        store.transactional(true) {
            assertEquals("logo:a1", logos(evaluation.template)["alpha"])
            assertNull(logos(evaluation.template)["beta"])
        }
    }

    @Test
    fun `the teams of other evaluations are not touched`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"))))
        val first = evaluation(template)
        val second = evaluation(template)
        val other = template(teams = arrayOf(Spec("alpha", logo("x1"))))
        val third = evaluation(other)
        store.transactional { team(template, "alpha").logo = ByteArrayInputStream(logo("a2")) }

        assertEquals(listOf("alpha"), update(first).updated)

        store.transactional(true) {
            assertEquals("logo:a2", logos(first.template)["alpha"])
            assertEquals("logo:a1", logos(second.template)["alpha"], "Another evaluation of the same template is updated when it is asked for, not before.")
            assertEquals("logo:x1", logos(third.template)["alpha"])
            assertEquals("logo:x1", logos(other)["alpha"])
        }
        assertEquals(listOf("alpha"), update(second).updated)
    }

    // ── Teams that differ ──────────────────────────────────────────────────────

    @Test
    fun `teams that only one side has are reported and left alone`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1")), Spec("beta", logo("b1"))))
        val evaluation = evaluation(template)
        store.transactional {
            team(template, "beta").delete()
            add(template, Spec("delta", logo("d1")))
            team(template, "alpha").logo = ByteArrayInputStream(logo("a2"))
        }

        val result = update(evaluation)

        assertEquals(listOf("alpha"), result.updated)
        assertEquals(listOf("beta"), result.onlyInEvaluation)
        assertEquals(listOf("delta"), result.onlyInTemplate)
        assertEquals(emptyList<ApiTeamRename>(), result.renamed)
        store.transactional(true) {
            assertEquals(mapOf("alpha" to "logo:a2", "beta" to "logo:b1"), logos(evaluation.template), "The evaluation keeps its teams: none is removed, none is added.")
        }
    }

    @Test
    fun `a team that has another name in the template is recognised by its members and keeps its name`() {
        val (u1, u2, u3) = Triple(createTestUser(), createTestUser(), createTestUser())
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"), listOf(u1, u2)), Spec("beta", logo("b1"), listOf(u3))))
        val evaluation = evaluation(template)
        store.transactional {
            team(template, "alpha").apply { name = "alpha prime"; logo = ByteArrayInputStream(logo("a2")) }
        }

        val result = update(evaluation)

        assertEquals(listOf(ApiTeamRename("alpha", "alpha prime")), result.renamed)
        assertEquals(listOf("alpha"), result.updated, "The team is the same team: its logo is updated.")
        assertEquals(listOf("beta"), result.unchanged)
        assertEquals(emptyList<String>(), result.onlyInEvaluation + result.onlyInTemplate + result.membersChanged)
        store.transactional(true) {
            assertEquals(mapOf("alpha" to "logo:a2", "beta" to "logo:b1"), logos(evaluation.template), "The name of the team in the evaluation stays.")
        }
    }

    @Test
    fun `a team whose name differs in upper and lower case only is the same team`() {
        val template = template(teams = arrayOf(Spec("Alpha", logo("a1")), Spec("beta", logo("b1"))))
        val evaluation = evaluation(template)
        store.transactional {
            team(template, "Alpha").apply { name = "ALPHA"; logo = ByteArrayInputStream(logo("a2")) }
        }

        val result = update(evaluation)

        assertEquals(listOf(ApiTeamRename("Alpha", "ALPHA")), result.renamed)
        assertEquals(listOf("Alpha"), result.updated)
    }

    @Test
    fun `a renamed team is not guessed at`() {
        val (u1, u2) = Pair(createTestUser(), createTestUser())
        /* Without members there is nothing to recognise a team by; with the same members in two teams it is not clear which one it is. */
        val template = template(teams = arrayOf(Spec("alpha", logo("a1")), Spec("beta", logo("b1"), listOf(u1, u2))))
        val evaluation = evaluation(template)
        store.transactional {
            team(template, "alpha").apply { name = "omega"; logo = ByteArrayInputStream(logo("a2")) }
            team(template, "beta").name = "beta one"
            add(template, Spec("beta two", logo("b2"), listOf(u1, u2)))
        }

        val result = update(evaluation)

        assertEquals(emptyList<ApiTeamRename>(), result.renamed)
        assertEquals(emptyList<String>(), result.updated)
        assertEquals(listOf("alpha", "beta"), result.onlyInEvaluation)
        assertEquals(listOf("beta one", "beta two", "omega"), result.onlyInTemplate)
        store.transactional(true) {
            assertEquals(mapOf("alpha" to "logo:a1", "beta" to "logo:b1"), logos(evaluation.template))
        }
    }

    @Test
    fun `a team with other members in the template is reported, its logo is updated`() {
        val (u1, u2, u3) = Triple(createTestUser(), createTestUser(), createTestUser())
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"), listOf(u1, u2)), Spec("beta", logo("b1"), listOf(u3))))
        val evaluation = evaluation(template)
        val members = store.transactional(true) { team(evaluation.template, "alpha").users.asSequence().map { it.id }.toSet() }
        store.transactional {
            team(template, "alpha").apply { users.remove(u2); logo = ByteArrayInputStream(logo("a2")) }
        }

        val result = update(evaluation)

        assertEquals(listOf("alpha"), result.membersChanged)
        assertEquals(listOf("alpha"), result.updated)
        assertEquals(emptyList<ApiTeamRename>(), result.renamed)
        store.transactional(true) {
            assertEquals(members, team(evaluation.template, "alpha").users.asSequence().map { it.id }.toSet(), "The members of the team in the evaluation stay.")
        }
    }

    // ── The template of an evaluation ──────────────────────────────────────────

    @Test
    fun `the template of an evaluation is the one whose ID the evaluation has, whatever it is called now`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"))))
        val evaluation = evaluation(template)
        val name = store.transactional(true) { template.name }
        /* Another template takes the name; the copy of the evaluation would lead there by its name. */
        store.transactional { template.name = "renamed-${UUID.randomUUID()}"; template.created = null }
        template(name, Spec("alpha", logo("x1")))

        store.transactional(true) {
            assertEquals(template.id, TeamLogoUpdate.sourceOf(evaluation)?.id)
        }
    }

    @Test
    fun `without an ID, the template is the one that was created at the same time`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"))))
        val evaluation = evaluation(template, remember = false)
        val name = store.transactional(true) { template.name }
        store.transactional { template.name = "renamed-${UUID.randomUUID()}" }
        template(name, Spec("alpha", logo("x1")))

        store.transactional(true) {
            assertNull(evaluation.sourceTemplateId)
            assertEquals(template.id, TeamLogoUpdate.sourceOf(evaluation)?.id, "A template keeps the time of its creation when it is renamed; the copy of the evaluation has it, too.")
        }
    }

    @Test
    fun `without an ID and without a time, the template is the one with the same name, if there is one only`() {
        val template = template(created = null, teams = arrayOf(Spec("alpha", logo("a1"))))
        val evaluation = evaluation(template, remember = false)
        store.transactional(true) {
            assertEquals(template.id, TeamLogoUpdate.sourceOf(evaluation)?.id)
        }

        val name = store.transactional(true) { template.name }
        template(name, Spec("alpha", logo("x1")), created = null)
        store.transactional(true) {
            assertNull(TeamLogoUpdate.sourceOf(evaluation), "With two templates of that name it is not clear which one it is.")
        }
    }

    @Test
    fun `the copy of another evaluation is never taken for the template`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"))))
        val first = evaluation(template, remember = false)
        val second = evaluation(template, remember = false)
        store.transactional(true) {
            /* Both copies have the name and the time of creation of the template. */
            assertEquals(template.id, TeamLogoUpdate.sourceOf(first)?.id)
            assertEquals(template.id, TeamLogoUpdate.sourceOf(second)?.id)
        }
    }

    @Test
    fun `a template that has been deleted is not found, and one that takes its place by name is`() {
        val template = template(teams = arrayOf(Spec("alpha", logo("a1"))))
        val evaluation = evaluation(template)
        val name = store.transactional(true) { template.name }
        store.transactional { template.delete() }
        store.transactional(true) {
            assertNull(TeamLogoUpdate.sourceOf(evaluation))
        }

        /* The template is imported again under its name: it has another ID and another time of creation. */
        val again = template(name, Spec("alpha", logo("a2")))
        store.transactional(true) {
            assertEquals(again.id, TeamLogoUpdate.sourceOf(evaluation)?.id)
        }
        assertEquals(listOf("alpha"), update(evaluation).updated)
    }
}
