package io.reqlith.spectest

import org.junit.jupiter.api.Test
import org.springframework.web.util.HtmlUtils
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NaturalLanguageTest {
    private val mixed = SpecSamples.spec(
        """
        rule discount-tiers covers FR-01:
          Gold and platinum customers get 10% off carts of at least 500 EUR
          if the customer is GOLD or PLATINUM
          then order.discount == cart.subtotal * 0.1 within 0.01 EUR
          order.discount >= 0 EUR
        example "Gold customer's large cart" covers discount-tiers:
          given:
            a gold customer with a full cart
            cart.subtotal = 600 EUR
          when:
            confirm the order
          expect:
            the confirmation shows the discount (60 EUR)
            order.total == 540 EUR
        probe boundary:
          vary cart.subtotal from 499 EUR to 501 EUR
          check the discount never jumps by more than 10%
          check order.discount >= 0 EUR
        """,
    )

    @Test
    fun `lines that are not formal are natural language, formal ones stay checked`() {
        val analysis = SpecTest.analyze(mixed)
        assertEquals(emptyList(), analysis.problems)
        val doc = analysis.document!!
        val rule = doc.rules.single()
        assertEquals(NaturalText("Gold and platinum customers get 10% off carts of at least 500 EUR", Pos(0, 0)), (rule.statements[0] as Assertion).expression)
        val conditional = rule.statements[1] as Conditional
        assertEquals("the customer is GOLD or PLATINUM", (conditional.condition as NaturalText).text)
        assertTrue(conditional.then is Relational, "a formal then part stays formal")
        assertTrue((rule.statements[2] as Assertion).expression is Relational)

        val example = doc.examples.single()
        assertEquals(GivenText("a gold customer with a full cart", Pos(0, 0)), example.given[0])
        assertTrue(example.given[1] is Assignment)
        assertEquals("the confirmation shows the discount (60 EUR)", ((example.expect!![0] as Assertion).expression as NaturalText).text)
        assertEquals("the discount never jumps by more than 10%", ((doc.probes.single().checks[0] as CheckExpression).expression as NaturalText).text)

        val text = (rule.statements[0] as Assertion).expression
        assertEquals(text.at.line to text.at.column, 3 to 3)
    }

    @Test
    fun `a section may be written entirely in words`() {
        val analysis = SpecTest.analyze(
            SpecSamples.spec(
                """
                rule refunds covers FR-01:
                  A refund is paid within 14 days
                  if the payment failed
                  then nothing is refunded
                  else the full amount is refunded
                example "Late refund" covers refunds:
                  given:
                    a payment made 20 days ago
                  when:
                    the customer asks for a refund
                  expect:
                    the refund is refused politely
                """,
            ),
        )
        assertEquals(emptyList(), analysis.problems)
        assertTrue(analysis.document!!.rules.single().statements.all { s -> s is Conditional || (s as Assertion).expression is NaturalText })
    }

    @Test
    fun `lines that look formal but are not are read as text with a warning`() {
        val analysis = SpecTest.analyze(
            SpecSamples.spec(
                """
                rule r:
                  order.discount >= 0 EUR EUR
                  order.discount exists
                example "E":
                  given:
                    cart.subtotal = 600 EUR EUR
                  when:
                    go
                  expect:
                    the customer.loyaltyPoints changed a lot
                """,
            ),
        )
        assertTrue(analysis.isValid, "warnings do not make a spec invalid")
        assertEquals(
            listOf(
                3 to "Read as natural language: this is not a valid formal statement",
                7 to "Read as natural language: this is not a valid formal assignment (path = value)",
            ),
            analysis.problems.map { it.line to it.message },
        )
        assertTrue(analysis.problems.all { it.severity == Severity.WARNING })
    }

    @Test
    fun `natural language formats and highlights as written`() {
        val document = SpecTest.parse(mixed).document!!
        val formatted = SpecTest.format(document)
        assertContains(formatted, "\n  Gold and platinum customers get 10% off carts of at least 500 EUR\n")
        assertContains(formatted, "\n    a gold customer with a full cart\n")
        assertEquals(document, SpecTest.parse(formatted).document)

        val html = SpecTest.highlight(mixed)
        assertEquals(mixed.removeSuffix("\n"), HtmlUtils.htmlUnescape(html.replace(Regex("</?span[^>]*>"), "")), "the same text, lines without the final break")
        assertContains(html, """<span class="tk-kw">if</span> <span class="tk-text">the customer is GOLD or PLATINUM</span>""")
        assertContains(html, """<span class="tk-text">a gold customer with a full cart</span>""")
    }

    @Test
    fun `cases columns may have titles in words, rows stay formal`() {
        val source = SpecSamples.spec(
            "example \"E\":\n  when:\n    check out <cart.subtotal>\n  cases:\n" +
                "    | cart.subtotal | customer is a member || shipping cost |\n    | 100 EUR | true || 0 EUR |\n",
        )
        val analysis = SpecTest.analyze(source)
        assertEquals(emptyList(), analysis.problems)
        val table = analysis.document!!.examples.single().cases!!
        assertEquals(listOf("cart.subtotal", "customer is a member"), table.inputs.map { it.text })
        assertEquals(listOf(false, true), table.inputs.map { it.isTitle })
        assertEquals("shipping cost", table.outputs.single().text)
        assertEquals(analysis.document, SpecTest.parse(SpecTest.format(analysis.document!!)).document)
        assertContains(SpecTest.highlight(source), """<span class="tk-text">customer is a member </span>""")
        assertTrue(SpecTest.parse(source.replace("| 100 EUR | true ||", "| 100 EUR | yes please ||")).document == null, "row values stay formal")
    }
}
