package io.reqlith.spectest

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpecParserTest {
    @Test
    fun `the design's cart specification parses into rules, examples and a probe`() {
        val analysis = SpecTest.analyze(SpecSamples.CART)
        assertEquals(emptyList(), analysis.problems)
        val doc = assertNotNull(analysis.document)
        assertEquals("Cart: discounts and shipping", doc.name)
        assertEquals("0.5", doc.version)
        assertEquals(listOf("Discounts and free shipping for the cart.", "Prices in EUR."), doc.intent)
        assertEquals(listOf("discount-tiers", "free-shipping", "totals-consistent"), doc.rules.map { it.name })
        assertEquals(listOf("Gold customer with a large cart", "Free shipping threshold"), doc.examples.map { it.name })

        val gold = doc.examples[0]
        assertEquals(listOf("discount-tiers", "free-shipping"), gold.covers.map { it.text })
        assertTrue(gold.covers.none { it.isRequirement })
        assertEquals(listOf("add the customer's cart to checkout   # kept: free text", "confirm the order"), gold.actions.map { it.text })
        assertEquals(5, gold.expect!!.size)
        assertTrue(gold.expect!!.last() is Conditional)

        val table = doc.examples[1].cases!!
        assertEquals(listOf("cart.subtotal", "cart.oversized"), table.inputs.map { it.text })
        assertEquals(listOf("just below the threshold", null, "oversized never ships free"), table.rows.map { it.comment })
        assertNull(table.rows[0].outputs[1], "the wildcard")
        assertEquals(NumberValue("199.99", "EUR", Pos(0, 0)), table.rows[0].inputs[0])
        assertEquals(listOf("REQ-102"), doc.examples[1].covers.filter { it.isRequirement }.map { it.text })

        val probe = doc.probes.single()
        assertEquals(
            AroundVariation(NumberValue("500", "EUR", Pos(0, 0)), NumberValue("1", "EUR", Pos(0, 0)), NumberValue("0.5", "EUR", Pos(0, 0))),
            probe.vary[0].variation,
        )
        assertEquals(listOf("discount-tiers", "totals-consistent"), (probe.checks[0] as CheckRules).names.map { it.text })
    }

    @Test
    fun `precedence is not over and over or, arithmetic as usual`() {
        val doc = SpecTest.parse(SpecSamples.spec("rule r:\n  not a == 1 and b == 2 or c == 3 + 4 * 5")).document!!
        val or = (doc.rules[0].statements[0] as Assertion).expression as Or
        val and = or.left as And
        assertTrue(and.left is Not)
        val sum = (or.right as Relational).right as Binary
        assertEquals("+", sum.operator)
        assertEquals("*", (sum.right as Binary).operator)
    }

    @Test
    fun `positions refer to the author's lines, also after blank lines, comments and CR LF`() {
        val source = "spec \"T\"\r\n\r\n# comment\r\nrule r:\r\n\r\n  a == 1\r\n  b ==\r\n"
        val problem = SpecTest.parse(source).problems.single()
        assertEquals(7, problem.line)
        val ok = SpecTest.parse("spec \"T\"\n\n# comment\nrule r:\n   # indented comment\n  a == 1").document!!
        assertEquals(6, ok.rules[0].statements[0].at.line)
        assertEquals(3, ok.rules[0].statements[0].at.column)
    }

    @Test
    fun `syntax errors read like advice`() {
        fun problem(body: String) = SpecTest.parse(SpecSamples.spec(body)).problems.first()

        val indent = problem("rule r:\n   a == 1")
        assertEquals("Indent with 2 spaces (section content) or 4 spaces (block content), not 3", indent.message)
        assertEquals(3, indent.line)

        val tab = SpecTest.parse("spec \"T\"\nrule r:\n\ta == 1\n").problems.first()
        assertEquals("P4", tab.rule)

        val missingWhen = problem("example \"E\":\n  expect:\n    a == 1")
        assertEquals("Unexpected 'expect:'. An example has an optional given:, then when:, then expect: or cases:", missingWhen.message)

        assertEquals(
            "The document ends too early: expected 'intent:' or 'rule' or 'example' or 'probe'",
            SpecTest.parse("spec \"T\"\n").problems.single().message,
        )
        assertEquals("Unexpected character '@'", problem("example \"E\":\n  when:\n    go\n  cases:\n    | a || b |\n    | @ || 1 |").message)
    }

    @Test
    fun `only the first error of a line is reported, and no tree without a valid parse`() {
        val analysis = SpecTest.analyze(SpecSamples.spec("probe p:\n  vary a from from from 1\n  check a == 1"))
        assertEquals(1, analysis.problems.size)
        assertNull(analysis.document)
    }
}
