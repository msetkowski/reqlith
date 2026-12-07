package io.reqlith.service

import io.reqlith.exception.ConcurrentEditException
import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.ElementContent
import io.reqlith.model.entity.Decision
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.MemberRole
import io.reqlith.spectest.SpecTest
import io.reqlith.support.Fixtures
import io.reqlith.support.IntegrationTest
import io.reqlith.support.TestUsers
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.access.AccessDeniedException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@IntegrationTest
class VerificationServiceIT(
    @Autowired private val verification: VerificationService,
    @Autowired private val projects: ProjectService,
    @Autowired private val elements: ElementService,
    @Autowired private val reviews: ReviewService,
    @Autowired private val versions: VersionService,
    @Autowired private val users: TestUsers,
    @Autowired private val fixtures: Fixtures,
    @Autowired private val documents: ProjectDocumentService,
) {
    @Test
    fun `specs start from a valid template and keep what was typed, errors included`() {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val spec = verification.create(owner, project, "  Refund rules ")
        assertEquals("VS-01", spec.key)
        assertEquals("Refund rules", spec.title)
        assertEquals(0, spec.problemCount)
        assertTrue(SpecTest.analyze(spec.source).isValid)
        assertEquals("VS-02", verification.create(owner, project, "Second").key)

        val broken = "spec \"Refunds, renamed\"\r\nrule r covers FR-01:\r\n   a == 1\r\n"
        val saved = verification.update(owner, project, "vs-01", broken, spec.rowVersion)
        assertEquals("spec \"Refunds, renamed\"\nrule r covers FR-01:\n   a == 1\n", saved.source)
        assertEquals("Refunds, renamed", saved.title, "read from the spec line even while the text does not parse")
        assertEquals(1, saved.problemCount)
        assertFailsWith<ValidationException> { verification.update(owner, project, "VS-01", broken, saved.rowVersion, format = true) }
        assertFailsWith<ConcurrentEditException> { verification.update(owner, project, "VS-01", broken, spec.rowVersion) }

        val formatted = verification.update(owner, project, "VS-01", "spec \"R\"\nrule r:\n  a==1   # note\n", saved.rowVersion, format = true)
        assertEquals("spec \"R\"\n\nrule r:\n  a == 1\n", formatted.source)
        assertEquals("R", formatted.title)
        assertEquals(0, formatted.problemCount)

        verification.delete(owner, project, "VS-01")
        assertEquals(listOf("VS-02"), verification.all(project).map { it.key })
        assertEquals("VS-03", verification.create(owner, project, "Third").key, "keys are never reused")
    }

    @Test
    fun `editors change specs in any state without changing the project, others only read`() {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        elements.create(owner, project, ElementType.FR, ElementContent("Refund", "Customers get money back", null, emptySet(), emptySet()))
        val spec = verification.create(owner, project, "Refunds")
        reviews.submit(owner, project, listOf(reviewer.userId))

        val inReview = projects.get(project.key)
        val saved = verification.update(owner, inReview, spec.key, spec.source.replace("First example", "During review"), spec.rowVersion)
        reviews.decide(reviewer, projects.get(project.key), Decision.ACCEPT, null)
        val approved = projects.get(project.key)
        verification.update(owner, approved, spec.key, saved.source.replace("During review", "After approval"), saved.rowVersion)
        assertFalse(versions.hasChangesSinceApproval(projects.get(project.key)), "specs are not part of versions")
        assertEquals(approved.updatedAt, projects.get(project.key).updatedAt)

        assertFalse(verification.canEdit(approved, reviewer))
        assertFailsWith<AccessDeniedException> { verification.create(reviewer, approved, "Mine") }
        assertFailsWith<AccessDeniedException> { verification.update(reviewer, approved, spec.key, "spec \"x\"", 0) }
        assertFailsWith<AccessDeniedException> { verification.delete(reviewer, approved, spec.key) }
        assertFailsWith<ValidationException> { verification.create(owner, approved, " ") }
        assertFailsWith<ValidationException> {
            verification.update(owner, approved, spec.key, "x".repeat(VerificationService.MAX_LENGTH + 1), verification.get(approved, spec.key).rowVersion)
        }
    }

    @Test
    fun `requirement changes show on covering specs until dismissed`() {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        val refund = elements.create(owner, project, ElementType.FR, ElementContent("Refund", "Pay back the amount", null, emptySet(), emptySet()))
        val deadline = elements.create(owner, project, ElementType.FR, ElementContent("Deadline", "Within 14 days", null, emptySet(), emptySet()))
        val spec = verification.create(owner, project, "Refunds", covers = refund.key)
        assertTrue(spec.source.contains("example \"First example\" covers ${refund.key}:"))
        fun row() = verification.row(verification.get(project, spec.key), documents.fromWorkingCopy(projects.get(project.key)))
        assertEquals(listOf(refund.key), row().covered.map { it.key })
        assertEquals(emptyList(), row().changes)

        elements.update(
            owner,
            projects.get(project.key),
            refund.key,
            ElementContent("Refund", "Pay back the full amount", null, emptySet(), emptySet()),
            refund.rowVersion,
        )
        assertEquals(listOf(refund.key), row().changes.map { it.key })
        val withDeadline = verification.get(project, spec.key).let {
            verification.update(
                owner,
                project,
                spec.key,
                it.source.replace("covers ${refund.key}:", "covers ${refund.key}, ${deadline.key}, FR-99:"),
                it.rowVersion,
            )
        }
        assertEquals(1, withDeadline.problemCount, "FR-99 is not a requirement of the project")
        assertEquals(listOf(refund.key), row().changes.map { it.key }, "saving does not dismiss; the new requirement starts confirmed")

        verification.dismiss(owner, project, spec.key, refund.key)
        assertEquals(emptyList(), row().changes)
        elements.update(
            owner,
            projects.get(project.key),
            deadline.key,
            ElementContent("Deadline", "Within 30 days", null, emptySet(), emptySet()),
            deadline.rowVersion,
        )
        verification.dismiss(owner, project, spec.key, null)
        assertEquals(emptyList(), row().changes)

        assertFailsWith<ValidationException> { verification.create(owner, project, "Nope", covers = "SC-01") }
    }
}
