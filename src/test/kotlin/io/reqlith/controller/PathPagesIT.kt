package io.reqlith.controller

import io.reqlith.model.dto.ElementContent
import io.reqlith.model.dto.ReqlithOidcUser
import io.reqlith.model.entity.Decision
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.MemberRole
import io.reqlith.service.ElementService
import io.reqlith.service.PathService
import io.reqlith.service.ProjectService
import io.reqlith.service.ReviewService
import io.reqlith.service.StepValues
import io.reqlith.support.Fixtures
import io.reqlith.support.IntegrationTest
import io.reqlith.support.TestUsers
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@IntegrationTest
@AutoConfigureMockMvc
class PathPagesIT(
    @Autowired private val mvc: MockMvc,
    @Autowired private val users: TestUsers,
    @Autowired private val fixtures: Fixtures,
    @Autowired private val projects: ProjectService,
    @Autowired private val elements: ElementService,
    @Autowired private val reviews: ReviewService,
    @Autowired private val paths: PathService,
) {
    private fun login(user: ReqlithOidcUser) = oidcLogin().oidcUser(user)

    @Test
    fun `editors create a map with default phases and teams, linked to the latest approved version`() {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        elements.create(owner, project, ElementType.FR, ElementContent("Refund", "Pay back", null, emptySet(), emptySet()))
        val base = "/p/${project.key}/path"

        mvc.get(base) { with(login(reviewer)) }.andExpect {
            status { isOk() }
            content { string(containsString("No path map yet.")) }
            content { string(not(containsString("Create path map"))) }
            content { string(containsString("Path to Production")) }
        }
        mvc.post(base) {
            with(login(reviewer))
            with(csrf())
        }.andExpect { status { isForbidden() } }
        mvc.post(base) {
            with(login(owner))
            with(csrf())
        }.andExpect { redirectedUrl(base) }

        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("No approved version yet: this path has no approved basis.")) }
            content { string(containsString("Requirements processing")) }
            content { string(containsString("Cadence per squad")) }
            content { string(containsString("Architecture &amp; Solution Design")) }
        }
        assertEquals(null, paths.map(project)!!.versionNo)

        reviews.submit(owner, projects.get(project.key), listOf(reviewer.userId))
        reviews.decide(reviewer, projects.get(project.key), Decision.ACCEPT, null)
        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("Not linked to an approved version yet.")) }
        }
        mvc.post("$base/version") {
            with(login(owner))
            with(csrf())
            param("version", "1")
        }.andExpect { redirectedUrl(base) }
        assertEquals(1, paths.map(project)!!.versionNo)
        mvc.post("$base/version") {
            with(login(owner))
            with(csrf())
            param("version", "7")
        }.andExpect { status { isBadRequest() } }
        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("1 requirements")) }
            content { string(containsString("/p/${project.key}/v/1")) }
            content { string(not(containsString("was approved since"))) }
        }
        assertFalse(projects.get(project.key).latestApprovedVersion == null)
    }

    @Test
    fun `the board and the target state show steps, numbers and totals`() {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val map = paths.create(owner, project)
        val plan = paths.plan(map)
        val review = plan.columns.first { it.name == "Review" }.id
        val product = plan.lanes.first { it.name == "Product" }.id
        val qa = plan.lanes.first { it.name == "QA" }.id
        val head = paths.addStep(owner, project, StepValues(review, product, "Requirements review", false, BigDecimal(3), BigDecimal(5)))
        paths.addStep(
            owner,
            project,
            StepValues(
                review, qa, "Test design", true, BigDecimal(2), BigDecimal(1), bottleneck = true, parallelWith = head.id,
                targetWorkDays = BigDecimal(1), targetWaitDays = BigDecimal.ZERO, targetChange = "Tests generated from criteria",
            ),
        )
        val base = "/p/${project.key}/path"

        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("Step 1A")) }
            content { string(containsString("Step 1B")) }
            content { string(containsString("Parallel with 1A")) }
            content { string(containsString("Work 3d · Wait 5d")) }
            content { string(containsString("1 flagged bottleneck")) }
        }
        mvc.get("$base/target") { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(containsString("""8 → <span data-live="lead">8</span>""")) }
            content { string(containsString("Tests generated from criteria")) }
            content { string(containsString("· parallel with 1A")) }
        }
    }

    @Test
    fun `steps, phases and teams are edited from the map page`() {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        paths.create(owner, project)
        val plan = paths.plan(project)!!
        val review = plan.columns.first { it.name == "Review" }
        val qa = plan.lanes.first { it.name == "QA" }
        val base = "/p/${project.key}/path"

        mvc.get("$base?add=${qa.id}:${review.id}") { with(login(owner)) }.andExpect {
            content { string(containsString("New step")) }
            content { string(containsString("""<a class="btn" href="/p/${project.key}/path">Close</a>""")) }
            content { string(containsString("""<option value="${qa.id}" selected="selected">QA</option>""")) }
        }
        val created = mvc.post("$base/steps") {
            with(login(owner))
            with(csrf())
            param("title", "Test design")
            param("laneId", qa.id.toString())
            param("columnId", review.id.toString())
            param("automated", "true")
            param("workDays", "2,5")
            param("waitDays", "")
            param("bottleneck", "true")
        }.andReturn().response.redirectedUrl!!
        val step = paths.plan(project)!!.steps.single().step
        assertEquals("$base?step=${step.id}#step-editor", created)
        assertEquals(BigDecimal("2.5") to BigDecimal("0.0"), step.workDays to step.waitDays)

        mvc.post("$base/steps/${step.id}") {
            with(login(owner))
            with(csrf())
            param("title", "Test design")
            param("laneId", qa.id.toString())
            param("columnId", review.id.toString())
            param("workDays", "two")
            param("waitDays", "1")
        }.andExpect {
            status { isOk() }
            content { string(containsString("Work: enter days as a number, e.g. 3 or 0.5")) }
            content { string(containsString("""value="two"""")) }
        }

        mvc.get("$base?structure=true") { with(login(owner)) }.andExpect {
            content { string(containsString("Phases and teams")) }
            content { string(containsString("Remove Review and its 1 step?")) }
        }
        mvc.post("$base/columns") {
            with(login(owner))
            with(csrf())
            param("name", "Operate")
            param("note", "After release")
        }.andExpect { redirectedUrl("$base?structure=true#structure") }
        mvc.post("$base/lanes") {
            with(login(owner))
            with(csrf())
            param("name", " ")
        }.andExpect { flash { attribute("structureError", "Give it a name") } }
        assertEquals("Operate", paths.plan(project)!!.columns.last().name)

        mvc.post("$base/steps/${step.id}/delete") {
            with(login(owner))
            with(csrf())
        }.andExpect { redirectedUrl(base) }
        assertEquals(emptyList(), paths.plan(project)!!.steps)
    }

    @Test
    fun `targets are edited on the target state page`() {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        paths.create(owner, project)
        val plan = paths.plan(project)!!
        val step = paths.addStep(
            owner,
            project,
            StepValues(plan.columns.first().id, plan.lanes.first().id, "Security review", false, BigDecimal(5), BigDecimal(15)),
        )
        val base = "/p/${project.key}/path/target"
        val version = paths.map(project)!!.rowVersion

        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("""name="targets[0].work"""")) }
            content { string(containsString("Save targets")) }
        }
        mvc.get(base) { with(login(reviewer)) }.andExpect {
            content { string(not(containsString("targets[0].work"))) }
        }

        mvc.post(base) {
            with(login(owner))
            with(csrf())
            param("rowVersion", version.toString())
            param("targets[0].stepId", step.id.toString())
            param("targets[0].work", "2")
            param("targets[0].wait", "soon")
            param("targets[0].change", "SAST/DAST scans in pipeline")
        }.andExpect {
            status { isOk() }
            content { string(containsString("Target wait: enter days as a number")) }
            content { string(containsString("""value="soon"""")) }
        }

        mvc.post(base) {
            with(login(owner))
            with(csrf())
            param("rowVersion", version.toString())
            param("targets[0].stepId", step.id.toString())
            param("targets[0].work", "2")
            param("targets[0].wait", "4")
            param("targets[0].change", "SAST/DAST scans in pipeline")
        }.andExpect { redirectedUrl(base) }
        val saved = paths.plan(project)!!.step(step.id)!!
        assertEquals(BigDecimal("-14.0"), saved.delta)

        // The same (now stale) form again: rejected, entries kept, and saving the returned form goes through.
        mvc.post(base) {
            with(login(owner))
            with(csrf())
            param("rowVersion", version.toString())
            param("targets[0].stepId", step.id.toString())
            param("targets[0].work", "1")
        }.andExpect {
            status { isOk() }
            content { string(containsString("changed by someone else")) }
            content { string(containsString("""name="targets[0].work" value="1"""")) }
            content { string(containsString("""name="rowVersion" value="${paths.map(project)!!.rowVersion}"""")) }
        }
    }
}
