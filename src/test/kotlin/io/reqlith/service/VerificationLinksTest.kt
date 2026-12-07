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
    fun `requirement keys in covers name requirements of the project, not the baseline`() {
        val analysis = VerificationLinks.analyze(
            SpecTest.analyze(SpecSamples.spec("rule r covers FR-01, FR-99, SC-01, BL-03:\n  a == 1")),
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
    fun `coverage counts direct covers, covers through rules and checked rules`() {
        val spec = SpecTest.parse(
            SpecSamples.spec(
                """
                rule refund covers FR-01:
                  a == 1
                rule speed covers NFR-01:
                  b == 1
                example "Refund" covers refund, FR-02:
                  when:
                    go
                  expect:
                    a == 1
                probe p covers FR-01:
                  vary a in [1]
                  check rules speed
                """,
            ),
        ).document
        val coverage = VerificationCoverage(
            project.elements.filter { it.type in VerificationLinks.REQUIREMENT_TYPES },
            listOf(Triple("VS-01", "Spec", spec), Triple("VS-02", "Broken", null)),
        )
        assertEquals(listOf("refund", "speed", "Refund", "p"), coverage.columns.map { it.section.name })
        assertEquals(listOf(Reach.DIRECT, null, Reach.VIA_RULE, Reach.DIRECT), coverage.columns.indices.map { coverage.cell("FR-01", it) })
        assertEquals(listOf(null, Reach.DIRECT, null, Reach.VIA_RULE), coverage.columns.indices.map { coverage.cell("NFR-01", it) })
        assertEquals(listOf("Refund"), coverage.verifiers("FR-02").map { it.column.section.name })
        assertEquals(emptyList(), coverage.unverified)
        assertEquals(listOf("NFR-01"), coverage.withoutExample.map { it.key })
        assertEquals(listOf(Triple("VS-01", "Spec", 4)), coverage.groups)
    }
}
