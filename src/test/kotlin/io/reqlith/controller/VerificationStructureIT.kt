package io.reqlith.controller

import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.ElementContent
import io.reqlith.model.dto.ReqlithOidcUser
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.MemberRole
import io.reqlith.model.entity.Project
import io.reqlith.service.ElementService
import io.reqlith.service.VerificationService
import io.reqlith.spectest.SpecSamples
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
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The structure view of verification specs: one form per section, saved into the spec's text. */
@IntegrationTest
@AutoConfigureMockMvc
class VerificationStructureIT(
    @Autowired private val mvc: MockMvc,
    @Autowired private val users: TestUsers,
    @Autowired private val fixtures: Fixtures,
    @Autowired private val verification: VerificationService,
    @Autowired private val elements: ElementService,
) {
    private fun login(user: ReqlithOidcUser) = oidcLogin().oidcUser(user)

    private val source = SpecSamples.CART.replace("REQ-101", "FR-01").replace("REQ-102", "FR-02").replace("REQ-103", "FR-03").replace("REQ-104", "FR-04")

    private fun cart(owner: CurrentUser): Pair<Project, String> {
        val project = fixtures.project(owner)
        listOf("Discount tiers", "Free shipping threshold", "Shipping exceptions", "Order totals consistency").forEach {
            elements.create(owner, project, ElementType.FR, ElementContent(it, null, null, emptySet(), emptySet()))
        }
        val spec = verification.create(owner, project, "Cart")
        verification.update(owner, project, spec.key, source, spec.rowVersion)
        return project to "/p/${project.key}/verification/${spec.key}"
    }

    @Test
    fun `every section kind opens as a form, grouped by requirement in the outline`() {
        val owner = users.create("Olive Owens")
        val (_, base) = cart(owner)

        mvc.get(base) { with(login(owner)) }.andExpect {
            status { isOk() }
            content { string(containsString("rule · invariant")) }
            content { string(containsString("""value="cart.subtotal &gt;= 500 EUR and customer.tier in [GOLD, PLATINUM]"""")) }
            content { string(containsString("Illustrated by")) }
            content { string(containsString("""<span class="se-gap">No example covers FR-04</span>""")) }
            content { string(containsString("Structure</a>")) }
        }
        mvc.get("$base?section=3") { with(login(owner)) }.andExpect {
            content { string(containsString("example · scenario")) }
            // Rows added in the browser get their index from this placeholder; without it they would never be saved.
            content { string(containsString("""name="statements[NEW_ROW].left"""")) }
            content { string(containsString("""name="given[NEW_ROW].text"""")) }
            content { string(containsString("""name="actions[NEW_ROW]"""")) }
            content { string(containsString("""name="given[1].value" value="&quot;PL&quot;"""")) }
            content { string(containsString("""name="statements[1].within" value="0.01 EUR"""")) }
            content { string(containsString("""<span class="se-via">via rule</span>""")) }
        }
        mvc.get("$base?section=4") { with(login(owner)) }.andExpect {
            content { string(containsString("example · cases")) }
            content { string(containsString("""<th class="in" data-group="in" colspan="2">GIVEN · inputs</th>""")) }
            content { string(containsString("""<th class="out" data-group="out" colspan="2">THEN · expected (==)</th>""")) }
            content { string(containsString("""name="cases.inputs[1]" value="cart.oversized"""")) }
            content { string(containsString("""name="cases.rows[0].note" value="just below the threshold"""")) }
        }
        mvc.get("$base?section=5") { with(login(owner)) }.andExpect {
            content { string(containsString("Values (S9)")) }
            content { string(containsString("""<span class="mono se-value">499.5 EUR</span>""")) }
            content { string(containsString("""name="statements[0].rules" value="discount-tiers, totals-consistent"""")) }
        }
        mvc.get("$base?section=spec") { with(login(owner)) }.andExpect {
            content { string(containsString("Discounts and free shipping for the cart.\nPrices in EUR.")) }
        }
    }

    @Test
    fun `a section saves into the text, everything else stays as written`() {
        val owner = users.create("Olive Owens")
        val (project, base) = cart(owner)
        val key = base.substringAfterLast('/')
        mvc.post("$base/sections/3") {
            with(login(owner))
            with(csrf())
            param("rowVersion", verification.get(project, key).rowVersion.toString())
            param("kind", "example")
            param("mode", "scenario")
            param("name", "Gold customer")
            param("covers", "discount-tiers")
            param("given[0].path", "customer.tier")
            param("given[0].value", "GOLD")
            param("given[4].path", "")
            param("given[4].value", "")
            param("actions[0]", "confirm the order")
            param("statements[0].kind", "assert")
            param("statements[0].left", "order.discount")
            param("statements[0].op", "==")
            param("statements[0].right", "60EUR")
            param("statements[0].within", "")
            param("statements[1].kind", "if")
            param("statements[1].condition", "order.coupon-code exists")
            param("statements[1].then", "order.discount >= 60 EUR")
            param("statements[1].otherwise", "")
        }.andExpect { redirectedUrl("$base?section=3") }
        val saved = verification.get(project, key).source
        assertContains(
            saved,
            "example \"Gold customer\" covers discount-tiers:\n  given:\n    customer.tier = GOLD\n  when:\n    confirm the order\n  expect:\n" +
                "    order.discount == 60 EUR\n    if order.coupon-code exists\n    then order.discount >= 60 EUR\n\nexample \"Free shipping threshold\"",
        )
        assertContains(saved, "# Rules hold in every state that contains their paths.", message = "comments outside the section stay")
        assertContains(saved, "| 199.99 EUR | false || 15 EUR | * |   # just below the threshold", message = "other sections stay as written")
        assertEquals(source.substringBefore("example \"Gold"), saved.substringBefore("example \"Gold"))
    }

    @Test
    fun `problems come back by field with what was entered, and nothing is saved`() {
        val owner = users.create("Olive Owens")
        val (project, base) = cart(owner)
        val key = base.substringAfterLast('/')
        val before = verification.get(project, key)
        mvc.post("$base/sections/0") {
            with(login(owner))
            with(csrf())
            param("rowVersion", before.rowVersion.toString())
            param("kind", "rule")
            param("name", "Discount Tiers")
            param("statements[0].kind", "assert")
            param("statements[0].left", "order.discount")
            param("statements[0].op", ">=")
            param("statements[0].right", "0 EUR EUR")
        }.andExpect {
            status { isOk() }
            content { string(containsString("""<div class="field-error">Use a lower-case name such as discount-tiers""")) }
            content { string(containsString("""value="0 EUR EUR"""")) }
            content { string(containsString("""value="Discount Tiers"""")) }
        }
        // vary lines stay formal (statements would be read as natural language instead).
        mvc.post("$base/sections/5") {
            with(login(owner))
            with(csrf())
            param("rowVersion", before.rowVersion.toString())
            param("kind", "probe")
            param("name", "discount-boundary")
            param("vary[3].path", "cart.subtotal")
            param("vary[3].form", "range")
            param("vary[3].a", "1 EUR")
            param("vary[3].b", "")
            param("statements[0].kind", "text")
            param("statements[0].text", "the discount never goes negative")
        }.andExpect {
            status { isOk() }
            content { string(containsString("""<div class="field-error">The document ends too early""").let { not(it) }) }
            content { string(containsString("Not saved: fix the marked fields.")) }
            content { string(containsString("""name="vary[0].a" value="1 EUR"""")) }
        }
        mvc.post("$base/sections/3") {
            with(login(owner))
            with(csrf())
            param("rowVersion", before.rowVersion.toString())
            param("kind", "example")
            param("mode", "scenario")
            param("name", "Gold")
            param("statements[0].kind", "assert")
            param("statements[0].left", "a")
            param("statements[0].op", "exists")
        }.andExpect { content { string(containsString("Add at least one action")) } }
        assertEquals(before.source, verification.get(project, key).source)
        assertEquals(before.rowVersion, verification.get(project, key).rowVersion)
    }

    @Test
    fun `sections are added and deleted, the title and intent edited`() {
        val owner = users.create("Olive Owens")
        val (project, base) = cart(owner)
        val key = base.substringAfterLast('/')
        mvc.post("$base/sections") {
            with(login(owner))
            with(csrf())
            param("kind", "probe")
        }.andExpect { redirectedUrl("$base?section=6") }
        mvc.post("$base/sections") {
            with(login(owner))
            with(csrf())
            param("kind", "cases")
        }.andExpect { redirectedUrl("$base?section=7") }
        assertContains(
            verification.get(project, key).source,
            "\n\nprobe new-probe:\n  vary input from 1 to 10\n  check result >= 0\n\nexample \"New table\":\n",
        )

        mvc.post("$base/sections/6/delete") {
            with(login(owner))
            with(csrf())
            param("rowVersion", verification.get(project, key).rowVersion.toString())
        }.andExpect { redirectedUrl("$base?section=5") }
        val afterDelete = verification.get(project, key).source
        assertFalse(afterDelete.contains("new-probe"))
        assertContains(afterDelete, "check order.discount >= 0 EUR and order.total > 0 EUR\n\nexample \"New table\":")

        mvc.post("$base/sections/spec") {
            with(login(owner))
            with(csrf())
            param("rowVersion", verification.get(project, key).rowVersion.toString())
            param("name", "Cart rules")
            param("intent", "  Discounts.\r\n\r\nShipping.  ")
        }.andExpect { redirectedUrl("$base?section=spec") }
        val renamed = verification.get(project, key)
        assertEquals("Cart rules", renamed.title)
        assertContains(renamed.source, "spec \"Cart rules\" version 0.5\n\nintent:\n  Discounts.\n  Shipping.\n\n# Rules hold")
    }

    @Test
    fun `readers see the forms disabled, broken text points to the text view`() {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val (project, base) = cart(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        mvc.get(base) { with(login(reviewer)) }.andExpect {
            content { string(containsString("""<fieldset class="se-fieldset" disabled="disabled">""")) }
            content { string(containsString("Read only: owners and contributors of this project can change its verification specs.")) }
            content { string(not(containsString("+ Probe"))) }
        }
        mvc.post("$base/sections") {
            with(login(reviewer))
            with(csrf())
            param("kind", "rule")
        }.andExpect { status { isForbidden() } }

        val key = base.substringAfterLast('/')
        verification.update(owner, project, key, "spec \"Cart\"\nrule r:\n   a == 1\n", verification.get(project, key).rowVersion)
        mvc.get(base) { with(login(owner)) }.andExpect {
            content { string(containsString("The text has syntax errors, so it cannot be shown as structure.")) }
        }
    }
}
