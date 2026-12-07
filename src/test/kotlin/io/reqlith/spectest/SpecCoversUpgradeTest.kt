package io.reqlith.spectest

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpecCoversUpgradeTest {
    @Test
    fun `requirement keys move from sections to the spec line, everything else stays as written`() {
        val old = """
            |spec "Cart" version 0.5
            |
            |# Rules first.
            |rule discount-tiers covers FR-01:
            |  a == 1
            |
            |example "Who covers shipping" covers discount-tiers, FR-02, FR-01:   # note
            |  when:
            |    go
            |  expect:
            |    a == 1
            |
            |probe p covers NFR-01:
            |  vary a in [1]
            |  check rules discount-tiers
            |
        """.trimMargin()
        val upgraded = SpecCoversUpgrade.upgrade(old)
        assertEquals(
            """
            |spec "Cart" version 0.5
            |  covers FR-01, FR-02, NFR-01
            |
            |# Rules first.
            |rule discount-tiers:
            |  a == 1
            |
            |example "Who covers shipping":   # note
            |  when:
            |    go
            |  expect:
            |    a == 1
            |
            |probe p:
            |  vary a in [1]
            |  check rules discount-tiers
            |
            """.trimMargin(),
            upgraded,
        )
        assertEquals(emptyList(), SpecTest.analyze(upgraded!!).problems)
    }

    @Test
    fun `specs without section covers or that do not parse are left alone`() {
        assertNull(SpecCoversUpgrade.upgrade("spec \"T\"\n  covers FR-01\nrule r:\n  a == 1\n"))
        assertNull(SpecCoversUpgrade.upgrade("spec \"T\"\nrule r covers FR-01:\n   a == 1\n"))
    }

    @Test
    fun `keys merge with an existing spec line list`() {
        assertEquals(
            "spec \"T\"\n  covers FR-01, FR-02\nrule r:\n  a == 1\n",
            SpecCoversUpgrade.upgrade("spec \"T\"\n  covers FR-01\nrule r covers FR-02, FR-01:\n  a == 1\n"),
        )
    }
}
