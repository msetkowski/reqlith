package io.reqlith.controller

import io.reqlith.model.dto.ElementContent
import io.reqlith.model.dto.ReqlithOidcUser
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.MemberRole
import io.reqlith.service.ElementService
import io.reqlith.service.ProjectService
import io.reqlith.service.VerificationService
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
import kotlin.test.assertEquals

@IntegrationTest
@AutoConfigureMockMvc
class VerificationPagesIT(
    @Autowired private val mvc: MockMvc,
    @Autowired private val users: TestUsers,
    @Autowired private val fixtures: Fixtures,
    @Autowired private val verification: VerificationService,
    @Autowired private val elements: ElementService,
    @Autowired private val projects: ProjectService,
) {
    private fun login(user: ReqlithOidcUser) = oidcLogin().oidcUser(user)

    @Test
    fun `editors create, check, format and delete verification specs`() {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val base = "/p/${project.key}/verification"

        mvc.get(base) { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(containsString("No verification specs yet.")) }
            content { string(containsString("Create and edit")) }
        }
        mvc.post(base) {
            with(login(owner))
            with(csrf())
            param("title", "")
        }.andExpect { content { string(containsString("Title is required")) } }
        mvc.post(base) {
            with(login(owner))
            with(csrf())
            param("title", "Cart rules")
        }.andExpect { redirectedUrl("$base/VS-01") }

        mvc.get("$base/VS-01/text") { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(containsString("data-spec-editor")) }
            content { string(containsString("""<span class="tk-kw">example</span> <span class="tk-str">&quot;First example&quot;</span>""")) }
            content { string(containsString("Syntax and static rules S1–S10 pass.")) }
            content { string(containsString("""<span class="mono xs muted">example</span>""")) }
        }

        mvc.post("$base/VS-01/check") {
            with(login(owner))
            with(csrf())
            param("source", "spec \"Cart\"\nrule free-shipping:\n  a == 1\nexample \"E\" covers free-shiping:\n  when:\n    go\n  expect:\n    a == 1\n")
        }.andExpect {
            status { isOk() }
            content { string(containsString("free-shiping in covers does not name a rule in this spec. Did you mean free-shipping?")) }
            content { string(containsString("""data-goto-line="4" data-goto-column="20"""")) }
            content { string(containsString("""id="spec-outline" hx-swap-oob="true"""")) }
            content { string(containsString("""<template id="spec-highlight-next" hx-swap-oob="true">""")) }
        }

        val rowVersion = verification.get(project, "VS-01").rowVersion
        mvc.post("$base/VS-01") {
            with(login(owner))
            with(csrf())
            param("source", "spec \"Cart\"\nrule r:\n  a==1\n")
            param("rowVersion", rowVersion.toString())
            param("format", "true")
        }.andExpect { redirectedUrl("$base/VS-01/text") }
        assertEquals("spec \"Cart\"\n\nrule r:\n  a == 1\n", verification.get(project, "VS-01").source)
        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("1 rule · 0 examples · 0 probes")) }
            content { string(containsString("Valid")) }
            content {
                string(
                    containsString(
                        """<span>Verification specs</span>
            <span class="count">1</span>""",
                    ),
                )
            }
        }

        // A save that cannot go through keeps what was typed.
        mvc.post("$base/VS-01") {
            with(login(owner))
            with(csrf())
            param("source", "spec \"Cart\"\nrule r:\n   a == 1\n")
            param("rowVersion", verification.get(project, "VS-01").rowVersion.toString())
            param("format", "true")
        }.andExpect {
            status { isOk() }
            content { string(containsString("Fix the syntax errors before formatting")) }
            content { string(containsString("   a == 1\n</textarea>")) }
        }

        mvc.post("$base/VS-01/delete") {
            with(login(owner))
            with(csrf())
        }.andExpect { redirectedUrl(base) }
        assertEquals(emptyList(), verification.all(project))
    }

    @Test
    fun `reviewers read specs without an editor and cannot change them`() {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        val spec = verification.create(owner, project, "Cart rules")
        val base = "/p/${project.key}/verification"

        mvc.get(base) { with(login(reviewer)) }.andExpect {
            content { string(containsString("Cart rules")) }
            content { string(not(containsString("Create and edit"))) }
        }
        mvc.get("$base/${spec.key}/text") { with(login(reviewer)) }.andExpect {
            status { isOk() }
            content { string(containsString("data-spec-highlight")) }
            content { string(not(containsString("data-spec-editor"))) }
            content { string(not(containsString("Delete ${spec.key}"))) }
        }
        mvc.post("$base/${spec.key}") {
            with(login(reviewer))
            with(csrf())
            param("source", "spec \"x\"")
            param("rowVersion", spec.rowVersion.toString())
        }.andExpect { status { isForbidden() } }
        mvc.get("$base/VS-99") { with(login(reviewer)) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `coverage, requirement changes and gaps show across project pages`() {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val refund = elements.create(owner, project, ElementType.FR, ElementContent("Refund", "Pay back the amount", null, emptySet(), emptySet()))
        val deadline = elements.create(owner, project, ElementType.FR, ElementContent("Deadline", "Within 14 days", null, emptySet(), emptySet()))
        val spec = verification.create(owner, project, "Refunds")
        verification.update(
            owner,
            project,
            spec.key,
            "spec \"Refunds\"\nrule refund covers ${refund.key}:\n  a == 1\nexample \"Full refund\" covers refund:\n  when:\n    go\n  expect:\n    a == 1\n",
            spec.rowVersion,
        )
        val base = "/p/${project.key}/verification"

        mvc.get("$base/coverage") { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(containsString("""class="reach DIRECT" title="covers names it directly"""")) }
            content { string(containsString("""class="reach VIA_RULE" title="through a rule it covers or checks"""")) }
            content { string(containsString("Gaps · 1")) }
            content { string(containsString("New example covering ${deadline.key}")) }
        }
        mvc.get("/p/${project.key}/e/${refund.key}") { with(login(owner)) }.andExpect {
            content { string(containsString("Verified by")) }
            content { string(containsString("${spec.key} · Full refund")) }
        }
        mvc.get("/p/${project.key}/draft") { with(login(owner)) }.andExpect {
            content { string(containsString("Requirements without verification")) }
            content { string(containsString(deadline.key)) }
        }

        elements.update(
            owner,
            projects.get(project.key),
            refund.key,
            ElementContent("Full refund", "Pay back the full amount", null, emptySet(), emptySet()),
            refund.rowVersion,
        )
        mvc.get(base) { with(login(owner)) }.andExpect { content { string(containsString("1 changed")) } }
        mvc.get("/p/${project.key}/e/${refund.key}") { with(login(owner)) }.andExpect {
            content { string(containsString("Changed since ${spec.key} confirmed it")) }
        }
        mvc.get("$base/${spec.key}") { with(login(owner)) }.andExpect {
            content { string(containsString("1 covered requirement changed")) }
            content { string(containsString("Title: <del>Refund</del> <ins>Full refund</ins>")) }
            content { string(containsString("""name="requirement" value="${refund.key}">Dismiss</button>""")) }
        }
        mvc.post("$base/${spec.key}/dismiss") {
            with(login(owner))
            with(csrf())
            param("requirement", refund.key)
        }.andExpect { redirectedUrl("$base/${spec.key}") }
        mvc.get("$base/${spec.key}") { with(login(owner)) }.andExpect {
            content { string(not(containsString("covered requirement changed"))) }
        }

        mvc.get("/p/${project.key}/export/download?version=draft&format=md&verification=true") { with(login(owner)) }.andExpect {
            content { string(containsString("## Appendix C. Verification")) }
            content { string(containsString("| `${deadline.key}` | Deadline | **Not verified** |")) }
            content { string(containsString("```spectest\nspec \"Refunds\"")) }
        }
        mvc.get("/p/${project.key}/export") { with(login(owner)) }.andExpect {
            content { string(containsString("""name="verification" value="true"""")) }
        }

        mvc.post(base) {
            with(login(owner))
            with(csrf())
            param("title", "${deadline.key} · Deadline")
            param("covers", deadline.key)
        }.andExpect { redirectedUrl("$base/VS-02") }
        mvc.get("$base/coverage") { with(login(owner)) }.andExpect { content { string(not(containsString("Gaps ·"))) } }
    }
}
