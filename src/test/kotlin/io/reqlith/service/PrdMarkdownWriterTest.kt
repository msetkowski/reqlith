package io.reqlith.service

import io.reqlith.model.dto.ApprovalRow
import io.reqlith.model.dto.BaselineItem
import io.reqlith.model.dto.DocElement
import io.reqlith.model.dto.DocLink
import io.reqlith.model.dto.DocProject
import io.reqlith.model.dto.DocRole
import io.reqlith.model.dto.ExportOptions
import io.reqlith.model.dto.PrdInput
import io.reqlith.model.dto.ProjectDocument
import io.reqlith.model.dto.ReviewNote
import io.reqlith.model.dto.VerificationAppendix
import io.reqlith.model.dto.VerificationSpecText
import io.reqlith.model.dto.VerifiedRequirement
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.LinkKind
import io.reqlith.model.entity.Priority
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrdMarkdownWriterTest {

    private val document = ProjectDocument(
        project = DocProject("PRJ-PAY-001", "Self-service refunds", "Refunds without support", "Payments", listOf("refunds"), listOf("Payments")),
        basicInfo = "## Problem statement\nSlow.\n\n## Scope\nRefunds",
        elements = listOf(
            DocElement("BR-01", ElementType.BR, "Fewer contacts", "## Goal\n-30%", Priority.MUST, emptyList(), emptyList(), 1),
            DocElement(
                "FR-01",
                ElementType.FR,
                "Request refund",
                "## Flow\n```mermaid\n# not a heading\nflowchart LR\n```",
                null,
                listOf("ux"),
                listOf(DocLink(LinkKind.DERIVED_FROM, "BR-01")),
                1,
            ),
            DocElement("RK-01", ElementType.RK, "Abuse", "Limits", null, emptyList(), listOf(DocLink(LinkKind.MITIGATES, "FR-01")), 1),
        ),
        roles = listOf(DocRole(UUID.randomUUID(), "RO-01", "Customer", "Buys", "Requests refunds")),
        solutionDesign = "## Architecture\n```mermaid\nflowchart TB\n```",
    )

    private fun input(label: String = "v1") = PrdInput(
        document,
        label,
        "Approved",
        "7 Nov 2026",
        "ab".repeat(32),
        approvals = listOf(ApprovalRow("v1", "Approved", "7 Nov by Olive", "Rita: Accepted")),
        notes = listOf(ReviewNote("v1-rc1", "FR-01", "Rita", "Clarify")),
    )

    @Test
    fun `chapters follow the BABOK order with assumptions, risks and dependencies under basic information`() {
        val md = PrdMarkdownWriter.write(input(), ExportOptions())
        val order = listOf(
            "# Self-service refunds", "## Version and approval record", "## 1. Basic information", "### Problem statement",
            "### Risks", "#### RK-01 · Abuse", "## 2. Business requirements", "### BR-01 · Fewer contacts", "## 4. Solution requirements · Functional",
            "## 6. Roles", "### RO-01 · Customer", "## 7. Scenarios", "## 8. Solution design", "### Architecture", "flowchart TB",
            "## Appendix A. Traceability matrix",
        )
        val positions = order.map { md.indexOf(it).also { pos -> assertTrue(pos >= 0, "missing '$it' in\n$md") } }
        assertEquals(positions.sorted(), positions)
        assertFalse(md.contains("Appendix B"), "review comments are opt-in")
    }

    @Test
    fun `the baseline is printed after the project's non-functional requirements`() {
        val md = PrdMarkdownWriter.write(
            input().copy(baseline = listOf(BaselineItem("BL-01", "Performance", "Fast pages", "## Target\nUnder 2 s"))),
            ExportOptions(),
        )
        val order =
            listOf(
                "## 5. Solution requirements · Non-functional",
                "### Baseline",
                "#### BL-01 · Fast pages",
                "**Category:** Performance",
                "##### Target",
                "## 6. Roles",
            )
        val positions = order.map { md.indexOf(it).also { pos -> assertTrue(pos >= 0, "missing '$it' in\n$md") } }
        assertEquals(positions.sorted(), positions)
        assertFalse(PrdMarkdownWriter.write(input(), ExportOptions()).contains("### Baseline"), "no section without a baseline")
    }

    @Test
    fun `baseline requirements the project marked as not relevant are only listed, with their reason`() {
        val md = PrdMarkdownWriter.write(
            input().copy(
                baseline = listOf(
                    BaselineItem("BL-01", "Performance", "Fast pages", "Under 2 s"),
                    BaselineItem("BL-02", "Usability", "Works on mobile", "Down to 360 px", notRelevant = true, reason = "API only"),
                    BaselineItem("BL-03", "Accessibility", "WCAG 2.1 AA", null, notRelevant = true),
                ),
            ),
            ExportOptions(),
        )
        val order = listOf("#### BL-01 · Fast pages", "#### Not relevant for this project", "- BL-02 · Works on mobile (Usability) — API only")
        val positions = order.map { md.indexOf(it).also { pos -> assertTrue(pos >= 0, "missing '$it' in\n$md") } }
        assertEquals(positions.sorted(), positions)
        assertContains(md, "- BL-03 · WCAG 2.1 AA (Accessibility)\n")
        assertFalse(md.contains("Down to 360 px"), "no description for requirements that do not apply")
        assertFalse(md.contains("#### BL-02"))
    }

    @Test
    fun `the verification appendix lists coverage and the specs, only when asked for`() {
        val appendix = VerificationAppendix(
            listOf(
                VerifiedRequirement("FR-01", "Refund", listOf("VS-01 rule refund", "VS-01 example Late refund (via rule)")),
                VerifiedRequirement("FR-02", "Deadline", emptyList()),
            ),
            listOf(
                VerificationSpecText(
                    "VS-01",
                    "Refunds",
                    "spec \"Refunds\"\n# ```not a fence end```\nrule refund covers FR-01:\n  a == 1\n",
                    1,
                    listOf("FR-01"),
                ),
            ),
        )
        val md = PrdMarkdownWriter.write(input().copy(verification = appendix), ExportOptions(verification = true))
        assertContains(md, "## Appendix C. Verification")
        assertContains(md, "| `FR-01` | Refund | VS-01 rule refund · VS-01 example Late refund (via rule) |")
        assertContains(md, "| `FR-02` | Deadline | **Not verified** |")
        assertContains(md, "### VS-01 · Refunds\n\n_1 problem · changed since confirmed: FR-01_\n\n````spectest\nspec \"Refunds\"\n")
        assertContains(md, "  a == 1\n````\n")
        assertFalse(PrdMarkdownWriter.write(input().copy(verification = appendix), ExportOptions()).contains("Appendix C"))
    }

    @Test
    fun `headings inside bodies are shifted below the element heading, code fences untouched`() {
        val md = PrdMarkdownWriter.write(input(), ExportOptions())
        assertContains(md, "#### Goal")
        assertContains(md, "#### Flow")
        assertContains(md, "```mermaid\n# not a heading")
        assertContains(md, "**Traceability:** Derived from `BR-01`")
        assertContains(md, "| `BR-01` | Fewer contacts | — | Derived from · Refined by `FR-01` |".replace("Derived from · ", ""))
    }

    @Test
    fun `drafts are marked and optional parts can be switched off`() {
        val md = PrdMarkdownWriter.write(
            input(PrdMarkdownWriter.DRAFT),
            ExportOptions(traceabilityMatrix = false, approvalRecord = false, reviewComments = true),
        )
        assertContains(md, "**DRAFT**")
        assertFalse(md.contains("Traceability matrix"))
        assertFalse(md.contains("approval record"))
        assertContains(md, "## Appendix B. Review comments")
    }

    @Test
    fun `shiftHeadings caps at level six`() {
        assertEquals("###### deep\nplain", PrdMarkdownWriter.shiftHeadings("##### deep\nplain", 3))
    }
}
