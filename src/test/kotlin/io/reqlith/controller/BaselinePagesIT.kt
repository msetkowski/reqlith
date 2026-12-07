package io.reqlith.controller

import io.reqlith.model.dto.ElementContent
import io.reqlith.model.dto.ReqlithOidcUser
import io.reqlith.model.entity.BaselineCategory
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.LinkKind
import io.reqlith.model.entity.MemberRole
import io.reqlith.model.entity.TraceLink
import io.reqlith.service.BaselineService
import io.reqlith.service.ElementService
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
import java.util.UUID
import kotlin.test.assertEquals

@IntegrationTest
@AutoConfigureMockMvc
class BaselinePagesIT(
    @Autowired private val mvc: MockMvc,
    @Autowired private val users: TestUsers,
    @Autowired private val fixtures: Fixtures,
    @Autowired private val baseline: BaselineService,
    @Autowired private val elements: ElementService,
) {
    private fun login(user: ReqlithOidcUser) = oidcLogin().oidcUser(user)

    @Test
    fun `trace links and references to baseline requirements are not broken while the requirement exists`() {
        val architect = users.create("Ada Archer", architect = true)
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val requirement = baseline.create(architect, BaselineCategory.SECURITY, "Encrypt data at rest " + UUID.randomUUID().toString().take(6), null)
        val nfr = elements.create(
            owner,
            project,
            ElementType.NFR,
            ElementContent(
                "Encrypt refund photos",
                "Applies `${requirement.key}` to uploaded photos.",
                null,
                emptySet(),
                setOf(TraceLink(LinkKind.DERIVED_FROM, requirement.key)),
            ),
        )

        mvc.get("/p/${project.key}/draft") { with(login(owner)) }.andExpect {
            content { string(not(containsString("${nfr.key} → ${requirement.key}"))) }
        }
        mvc.get("/p/${project.key}/e/${nfr.key}") { with(login(owner)) }.andExpect {
            content { string(containsString("""title="Baseline requirement">${requirement.key}</a>""")) }
            content { string(containsString("""class="ref" rel="noopener noreferrer"><code>${requirement.key}</code>""")) }
            content { string(not(containsString("${requirement.key} (missing)"))) }
        }

        baseline.delete(architect, requirement)
        mvc.get("/p/${project.key}/draft") { with(login(owner)) }.andExpect {
            content { string(containsString("${nfr.key} → ${requirement.key}")) }
        }
        mvc.get("/p/${project.key}/e/${nfr.key}") { with(login(owner)) }.andExpect {
            content { string(containsString("${requirement.key} (missing)")) }
        }
    }

    @Test
    fun `architects add and edit baseline requirements from the baseline pages`() {
        val architect = users.create("Ada Archer", architect = true)
        val title = "Pages respond within 2 s " + UUID.randomUUID().toString().take(6)

        mvc.get("/") { with(login(architect)) }.andExpect { content { string(containsString("""href="/baseline"""")) } }
        mvc.get("/baseline") { with(login(architect)) }.andExpect {
            status { isOk() }
            content { string(containsString("Add to baseline")) }
        }
        val location = mvc.post("/baseline") {
            with(login(architect))
            with(csrf())
            param("category", "PERFORMANCE")
            param("title", title)
            param("body", "Measured at the 95th percentile")
        }.andExpect { status { is3xxRedirection() } }.andReturn().response.redirectedUrl!!
        val key = location.substringAfterLast('/')

        mvc.get(location) { with(login(architect)) }.andExpect {
            status { isOk() }
            content { string(containsString(title)) }
            content { string(containsString("95th percentile")) }
        }
        mvc.post(location) {
            with(login(architect))
            with(csrf())
            param("category", "SECURITY")
            param("title", "")
        }.andExpect {
            status { isOk() }
            content { string(containsString("Title is required")) }
        }
        mvc.post("$location/delete") {
            with(login(architect))
            with(csrf())
        }.andExpect { status { is3xxRedirection() } }
        assertEquals(null, baseline.all().firstOrNull { it.key == key })
    }

    @Test
    fun `other users read the baseline but cannot change it`() {
        val architect = users.create("Ada Archer", architect = true)
        val owner = users.create("Olive Owens")
        val requirement = baseline.create(architect, BaselineCategory.SECURITY, "Single sign-on " + UUID.randomUUID().toString().take(6), null)

        mvc.get("/baseline") { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(containsString(requirement.title)) }
            content { string(not(containsString("Add to baseline"))) }
        }
        mvc.get("/baseline/${requirement.key}") { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(not(containsString("Remove ${requirement.key}"))) }
        }
        mvc.post("/baseline") {
            with(login(owner))
            with(csrf())
            param("category", "OTHER")
            param("title", "Sneaky")
        }.andExpect { status { isForbidden() } }
        mvc.post("/baseline/${requirement.key}/delete") {
            with(login(owner))
            with(csrf())
        }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `every project shows the baseline as read-only inherited items`() {
        val architect = users.create("Ada Archer", architect = true)
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val requirement = baseline.create(architect, BaselineCategory.AVAILABILITY, "99.9% uptime " + UUID.randomUUID().toString().take(6), "Monthly")

        listOf("/p/${project.key}/draft", "/p/${project.key}/draft?type=NFR", "/p/${project.key}/draft/document").forEach { page ->
            mvc.get(page) { with(login(owner)) }.andExpect {
                status { isOk() }
                content { string(containsString(requirement.title)) }
                content { string(containsString("/baseline/${requirement.key}")) }
                content { string(containsString("Baseline NFRs")) }
            }
        }
        mvc.get("/p/${project.key}/draft?type=FR") { with(login(owner)) }.andExpect {
            content { string(not(containsString(requirement.title))) }
        }
        mvc.get("/p/${project.key}/draft/prd.md") { with(login(owner)) }.andExpect {
            content { string(containsString("#### ${requirement.key} · ${requirement.title}")) }
        }
    }

    @Test
    fun `project editors mark baseline requirements as not relevant for their project`() {
        val architect = users.create("Ada Archer", architect = true)
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        val suffix = UUID.randomUUID().toString().take(6)
        val usability = baseline.create(architect, BaselineCategory.USABILITY, "Works on mobile $suffix", "Down to 360 px wide $suffix")

        mvc.get("/p/${project.key}/draft?type=NFR") { with(login(owner)) }.andExpect {
            content { string(containsString("/p/${project.key}/baseline/${usability.key}/not-relevant")) }
        }
        mvc.get("/p/${project.key}/draft?type=NFR") { with(login(reviewer)) }.andExpect {
            content { string(not(containsString("/baseline/${usability.key}/not-relevant"))) }
        }
        mvc.post("/p/${project.key}/baseline/${usability.key}/not-relevant") {
            with(login(reviewer))
            with(csrf())
        }.andExpect { status { isForbidden() } }

        mvc.post("/p/${project.key}/baseline/${usability.key}/not-relevant") {
            with(login(owner))
            with(csrf())
            param("reason", "API only, no user interface")
        }.andExpect { redirectedUrl("/p/${project.key}/draft?type=NFR#baseline") }

        mvc.get("/p/${project.key}/draft?type=NFR") { with(login(owner)) }.andExpect {
            content { string(containsString("Not relevant</span>")) }
            content { string(containsString("API only, no user interface")) }
            content { string(containsString("/p/${project.key}/baseline/${usability.key}/relevant")) }
        }
        mvc.get("/p/${project.key}/draft/document") { with(login(owner)) }.andExpect {
            content { string(containsString("Not relevant for this project")) }
            content { string(containsString(usability.title)) }
            content { string(not(containsString("Down to 360 px wide $suffix"))) }
        }
        mvc.get("/p/${project.key}/draft/prd.md") { with(login(owner)) }.andExpect {
            content { string(containsString("- ${usability.key} · ${usability.title} (Usability) — API only, no user interface")) }
            content { string(not(containsString("#### ${usability.key}"))) }
        }
        mvc.get("/baseline/${usability.key}") { with(login(reviewer)) }.andExpect {
            content { string(containsString("Not relevant in")) }
            content { string(containsString(project.key)) }
        }

        mvc.post("/p/${project.key}/baseline/${usability.key}/relevant") {
            with(login(owner))
            with(csrf())
        }.andExpect { status { is3xxRedirection() } }
        mvc.get("/p/${project.key}/draft/document") { with(login(owner)) }.andExpect {
            content { string(containsString("Down to 360 px wide $suffix")) }
            content { string(not(containsString("Not relevant for this project"))) }
        }
    }
}
