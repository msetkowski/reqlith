package io.reqlith.service

import io.reqlith.spectest.SpecSamples
import io.reqlith.spectest.SpecTest
import io.reqlith.support.UnitFixtures
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VerificationLinksTest {
    private val project = UnitFixtures.document(
        UnitFixtures.project(),
        UnitFixtures.element("FR-01", "Pay back the full amount", "Refund"),
        UnitFixtures.element("FR-02", "Within 14 days", "Deadline"),
        UnitFixtures.element("NFR-01", "Under 2 s", "Fast"),
        UnitFixtures.element("SC-01", "Customer asks", "Happy path"),
    )

    @Test
    fun `requirement keys on the spec line name requirements of the project, not the baseline`() {
        val analysis = VerificationLinks.analyze(
            SpecTest.analyze("spec \"Test\"\n  covers FR-01, FR-99, SC-01, BL-03\nrule r:\n  a == 1\n"),
            project,
        )
        assertEquals(
            listOf(
                "FR-99 is not a requirement of this project",
                "SC-01 is a scenario: cover business, stakeholder or solution requirements",
                "Baseline requirements cannot be covered yet: cover the project's own requirements",
            ),
            analysis.problems.map { it.message },
        )
        assertTrue(analysis.problems.all { it.rule == VerificationLinks.PROJECT_RULE })
        assertEquals(listOf("FR-01"), VerificationLinks.coveredRequirements(analysis.document, project).map { it.key })
    }

    @Test
    fun `a change shows until it is confirmed, newly covered requirements start confirmed`() {
        val refund = project.element("FR-01")!!
        val deadline = project.element("FR-02")!!
        val saved = VerificationLinks.afterSave(emptyMap(), listOf(refund))
        assertEquals(emptyList(), VerificationLinks.changes(saved, listOf(refund)))

        val edited = refund.copy(title = "Refund in full", body = "Pay back the full amount\nincluding shipping")
        val change = VerificationLinks.changes(saved, listOf(edited)).single()
        assertTrue(change.titleChanged)
        assertEquals(listOf("EQUAL", "ADDED"), change.bodyLines.map { it!!.change.name })

        val resaved = VerificationLinks.afterSave(saved, listOf(edited, deadline))
        assertEquals("Refund", resaved.getValue("FR-01").title, "saving keeps the old confirmation, so the change stays")
        assertEquals(listOf("FR-01"), VerificationLinks.changes(resaved, listOf(edited, deadline)).map { it.key })
        assertEquals(setOf("FR-02"), VerificationLinks.afterSave(resaved, listOf(deadline)).keys, "uncovered requirements are dropped")

        val unconfirmed = VerificationLinks.changes(emptyMap(), listOf(deadline)).single()
        assertNull(unconfirmed.confirmed)
        assertTrue(!unconfirmed.titleChanged)
    }

    @Test
    fun `coverage is per spec, cells show changes and specs with problems`() {
        val requirements = project.elements.filter { it.type in VerificationLinks.REQUIREMENT_TYPES }
        val coverage = VerificationCoverage(
            requirements,
            listOf(
                CoverageColumn("VS-01", "Refunds", setOf("FR-01", "FR-02"), errors = 0, changed = setOf("FR-02")),
                CoverageColumn("VS-02", "Speed", setOf("FR-01", "NFR-01"), errors = 2, changed = emptySet()),
            ),
        )
        assertEquals(listOf(CoverageState.COVERED, CoverageState.PROBLEMS), coverage.columns.indices.map { coverage.cell("FR-01", it) })
        assertEquals(listOf(CoverageState.CHANGED, null), coverage.columns.indices.map { coverage.cell("FR-02", it) })
        assertEquals(listOf("VS-01", "VS-02"), coverage.verifiers("FR-01").map { it.specKey })
        assertEquals(emptyList(), coverage.unverified)
        assertEquals(listOf("NFR-01"), VerificationCoverage(requirements, coverage.columns.take(1)).unverified.map { it.key })
    }
}
