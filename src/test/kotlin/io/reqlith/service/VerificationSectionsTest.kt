package io.reqlith.service

import io.reqlith.spectest.SpecSamples
import io.reqlith.spectest.SpecTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VerificationSectionsTest {
    @Test
    fun `every section survives the trip through the form`() {
        val document = SpecTest.parse(SpecSamples.CART).document!!
        document.sections.forEach { section ->
            val text = SectionForm.of(section).lines().joinToString("\n") { it.text }
            val reparsed = SpecTest.parse("spec \"T\"\n$text\n")
            assertEquals(emptyList(), reparsed.problems, text)
            assertEquals(section, reparsed.document!!.sections.single(), text)
        }
    }

    @Test
    fun `fields are read by index, gaps and blank rows are fine`() {
        val form = SectionForm.from(
            "example",
            mapOf(
                "name" to "Free \"shipping\"",
                "covers" to " free-shipping ,, FR-02 ",
                "given[7].path" to "customer.tier", "given[7].value" to "GOLD",
                "given[12].path" to "", "given[12].value" to "",
                "actions[3]" to "check out <cart.subtotal>",
                "mode" to "cases",
                "cases.inputs[0]" to "cart.subtotal", "cases.inputs[5]" to "cart.oversized", "cases.outputs[2]" to "order.shipping",
                "cases.rows[9].in[0]" to "200 EUR", "cases.rows[9].in[5]" to "", "cases.rows[9].out[2]" to "0 EUR", "cases.rows[9].note" to "at the threshold",
                "cases.rows[1].in[0]" to "199 EUR", "cases.rows[1].in[5]" to "false", "cases.rows[1].out[2]" to "15 EUR",
                "cases.rows[20].in[0]" to " ", "cases.rows[20].in[5]" to "*", "cases.rows[20].out[2]" to "",
            ),
        )
        assertEquals(emptyMap(), form.missing())
        assertEquals(
            listOf(
                "example \"Free \\\"shipping\\\"\" covers free-shipping, FR-02:",
                "  given:",
                "    customer.tier = GOLD",
                "  when:",
                "    check out <cart.subtotal>",
                "  cases:",
                "    | cart.subtotal | cart.oversized || order.shipping |",
                "    | 199 EUR | false || 15 EUR |",
                "    | 200 EUR | * || 0 EUR |  # at the threshold",
            ),
            form.lines().map { it.text },
        )
        // Fields are named by position in the form, which is how the form is rendered again with its errors.
        assertEquals(
            listOf("name", "given", "given[0]", "actions", "actions[0]", "cases", "cases.header", "cases.rows[0]", "cases.rows[1]"),
            form.lines().map {
                it.field
            },
        )
    }

    @Test
    fun `statements are split into fields when simple, whole expressions otherwise`() {
        val rule = SpecTest.parse(
            SpecSamples.spec("rule r:\n  a == 1 EUR within 0.1 EUR\n  b not in [X, Y]\n  c missing\n  a > 1 or b exists"),
        ).document!!.rules[0]
        val rows = SectionForm.of(rule).statements
        assertEquals(StatementRow(left = "a", op = "==", right = "1 EUR", within = "0.1 EUR"), rows[0])
        assertEquals(StatementRow(left = "b", op = "not in", right = "[X, Y]"), rows[1])
        assertEquals(StatementRow(left = "c", op = "missing"), rows[2])
        assertEquals(StatementRow(left = "a > 1 or b exists", op = "expression"), rows[3])
        assertEquals("c missing", rows[2].copy(right = "ignored", within = "ignored").expression())
        assertEquals("a > 1 within 2", StatementRow(left = "a", op = ">", right = "1", within = "2").expression().let { "$it within 2" })
    }

    @Test
    fun `missing parts are named per field`() {
        assertEquals(
            mapOf("name" to "Give the probe a name, e.g. free-shipping", "vary" to "Add at least one vary line", "statements" to "Add at least one check"),
            SectionForm("probe").missing(),
        )
        assertEquals(setOf("actions", "cases"), SectionForm("example", "E", cases = CasesForm(listOf("a"), emptyList(), emptyList())).missing().keys)
        assertNull(SectionForm("rule", "r", statements = listOf(StatementRow(left = "a", right = "1"))).missing()["statements"])
    }
}
