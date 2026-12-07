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
            content { string(containsString("8 → 8")) }
            content { string(containsString("Tests generated from criteria")) }
            content { string(containsString("· parallel with 1A")) }
        }
    }
}
