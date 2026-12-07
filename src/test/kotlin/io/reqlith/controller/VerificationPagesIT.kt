package io.reqlith.controller

import io.reqlith.model.dto.ReqlithOidcUser
import io.reqlith.model.entity.MemberRole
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

        mvc.get("$base/VS-01") { with(login(owner)) }.andExpect {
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
        }.andExpect { redirectedUrl("$base/VS-01") }
        assertEquals("spec \"Cart\"\n\nrule r:\n  a == 1\n", verification.get(project, "VS-01").source)
        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("1 rule · 0 examples · 0 probes")) }
            content { string(containsString("Valid")) }
            content {
                string(
                    containsString(
                        """Verification
            <span class="count">1</span>""",
                    ),
                )
            }
        }

        // A save that cannot go through keeps what was typed.
        mvc.post("$base/VS-01") {
            with(login(owner))
            with(csrf())
            param("source", "spec \"Cart\"\nrule r:\n  a ==\n")
            param("rowVersion", verification.get(project, "VS-01").rowVersion.toString())
            param("format", "true")
        }.andExpect {
            status { isOk() }
            content { string(containsString("Fix the syntax errors before formatting")) }
            content { string(containsString("  a ==\n</textarea>")) }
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
        mvc.get("$base/${spec.key}") { with(login(reviewer)) }.andExpect {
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
}
