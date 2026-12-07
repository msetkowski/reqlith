package io.reqlith.spectest

import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SpecFormatterTest {
    private fun format(source: String) = SpecTest.format(SpecTest.parse(source).document ?: error(SpecTest.parse(source).problems.toString()))

    @Test
    fun `formatting keeps the tree and is stable`() {
        val original = SpecTest.parse(SpecSamples.CART).document!!
        val formatted = SpecTest.format(original)
        assertEquals(original, SpecTest.parse(formatted).document)
        assertEquals(formatted, format(formatted))
    }

    @Test
    fun `canonical layout - spacing, blank lines between sections, aligned tables with notes`() {
        val formatted = format(SpecSamples.CART)
        assertContains(
            formatted,
            """
              cases:
                | cart.subtotal | cart.oversized || order.shipping | order.discount |
                | 199.99 EUR    | false          || 15 EUR         | *              |  # just below the threshold
                | 200 EUR       | false          || 0 EUR          | *              |
                | 450 EUR       | true           || 15 EUR         | 0 EUR          |  # oversized never ships free
            """.trimIndent().prependIndent("  ").removePrefix("  "),
        )
        assertContains(formatted, "\n\nrule free-shipping:\n  if cart.subtotal >= 200 EUR and not cart.oversized == true\n")
        assertContains(
            formatted,
            "spec \"Cart: discounts and shipping\" version 0.5\n  covers REQ-101, REQ-102, REQ-103, REQ-104\n\nintent:\n  Discounts and free shipping for the cart.\n",
        )
        assertFalse(formatted.contains("# Rules hold"), "full-line comments are removed by preprocessing")
        assertFalse(formatted.lines().any { it.endsWith(" ") }, "no trailing spaces")
    }

    @Test
    fun `operators get single spaces, parentheses and literals stay as written`() {
        val formatted = format("spec \"T\"\nrule r:\n  ( a==1  or b==2 )and c ==  ( x+ 2.50 )*3\n  s == \"tab\\t\\u0041\"\n")
        assertEquals("spec \"T\"\n\nrule r:\n  (a == 1 or b == 2) and c == (x + 2.50) * 3\n  s == \"tab\\t\\u0041\"\n", formatted)
    }

    @Test
    fun `names are re-escaped`() {
        assertEquals(
            "spec \"Say \\\"hi\\\"\"\n\nexample \"A \\\\ B\":\n  when:\n    go\n  expect:\n    a == 1\n",
            format("spec \"Say \\\"hi\\\"\"\nexample \"A \\\\ B\":\n  when:\n    go\n  expect:\n    a == 1\n"),
        )
    }
}
