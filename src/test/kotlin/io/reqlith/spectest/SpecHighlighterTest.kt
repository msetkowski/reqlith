package io.reqlith.spectest

import org.junit.jupiter.api.Test
import org.springframework.web.util.HtmlUtils
import kotlin.test.assertContains
import kotlin.test.assertEquals

class SpecHighlighterTest {
    private fun plain(html: String) = HtmlUtils.htmlUnescape(html.replace(Regex("</?span[^>]*>"), ""))

    @Test
    fun `the highlighted text is exactly the source, line by line`() {
        val html = SpecTest.highlight(SpecSamples.CART)
        assertEquals(SpecSamples.CART, plain(html))
        assertEquals(SpecSamples.CART.lines().size, html.lines().size)
    }

    @Test
    fun `tokens get classes from the lexer`() {
        val html = SpecTest.highlight(SpecSamples.CART)
        assertContains(html, """  <span class="tk-kw">covers</span> <span class="tk-req">REQ-101</span>, <span class="tk-req">REQ-102</span>""")
        assertContains(html, """<span class="tk-kw">rule</span> discount-tiers:""")
        assertContains(html, """<span class="tk-num">600</span> <span class="tk-sym">EUR</span>""")
        assertContains(html, """<span class="tk-str">&quot;PL&quot;</span>""")
        assertContains(html, """<span class="tk-com"># just below the threshold</span>""")
        assertContains(html, """<span class="tk-com"># Rules hold in every state that contains their paths.</span>""")
        assertContains(html, """check out a cart worth <span class="tk-ph">&lt;cart.subtotal&gt;</span>""")
        assertContains(html, """add the customer&#39;s cart to checkout   # kept: free text""")
    }

    @Test
    fun `broken input is still shown in full`() {
        val source = "spec \"T\"\r\nrule r:\n  a == @ <b>\n\tx"
        assertEquals(source.replace("\r\n", "\n"), plain(SpecTest.highlight(source)))
    }
}
