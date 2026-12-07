package io.reqlith.service

import io.reqlith.model.entity.BaselineCategory
import io.reqlith.model.entity.MemberRole
import io.reqlith.model.entity.ProjectStatus
import io.reqlith.repository.AppUserRepository
import io.reqlith.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@IntegrationTest
class SampleDataIT(
    @Autowired private val sampleData: SampleData,
    @Autowired private val projects: ProjectService,
    @Autowired private val documents: ProjectDocumentService,
    @Autowired private val versions: VersionService,
    @Autowired private val verification: VerificationService,
    @Autowired private val baseline: BaselineService,
    @Autowired private val roles: RoleService,
    @Autowired private val memberships: MembershipService,
    @Autowired private val appUsers: AppUserRepository,
) {
    @Test
    fun `sample data shows the main features and is loaded only once`() {
        sampleData.load()

        assertNotNull(appUsers.findBySubject("8e3b6f0a-2c4d-4b7e-9a51-6d2f0c9e7b13"), "architect1 exists before signing in")
        assertTrue(baseline.all().isNotEmpty())

        val shop = projects.all().single { it.title == SampleData.SHOP }
        assertEquals(1, shop.latestApprovedVersion)
        assertEquals(ProjectStatus.DRAFT, shop.status)
        assertTrue(versions.hasChangesSinceApproval(shop), "a change after v1")
        assertEquals(5, memberships.members(shop).size)
        assertEquals(listOf("Customer", "Shop manager"), roles.forProject(shop).map { it.role.name })
        val shopDocument = documents.fromWorkingCopy(shop)
        assertEquals(12, shopDocument.elements.size)
        assertEquals(emptyList(), shopDocument.brokenLinks(baseline.keys()))
        val shopSpec = verification.rows(shop, shopDocument).single()
        assertEquals(emptyList(), shopSpec.analysis.problems)
        assertEquals(listOf("FR-02"), shopSpec.changes.map { it.key })
        assertEquals(listOf("BR-01", "SR-01", "SR-02", "NFR-01"), verification.coverage(listOf(shopSpec), shopDocument).unverified.map { it.key })

        val payments = projects.all().single { it.title == SampleData.PAYMENTS }
        assertEquals(null, payments.latestApprovedVersion)
        val owner1 = appUsers.findBySubject("50d6a495-9c56-4965-88c7-2141eebe12a2")!!
        assertEquals(MemberRole.CONTRIBUTOR, memberships.members(payments).single { it.id.userId == owner1.id }.role, "owner1 can edit every sample")
        val paymentsDocument = documents.fromWorkingCopy(payments)
        val paymentsSpec = verification.rows(payments, paymentsDocument).single()
        assertEquals(emptyList(), paymentsSpec.analysis.errors)
        assertEquals(listOf("BR-01", "FR-02"), verification.coverage(listOf(paymentsSpec), paymentsDocument).unverified.map { it.key })
        val usability = baseline.all().firstOrNull { it.category == BaselineCategory.USABILITY }
        if (usability != null) assertEquals("API only, no user interface", baseline.notRelevant(payments)[usability.key]?.reason)

        val count = projects.all().size
        val baselineSize = baseline.all().size
        sampleData.load()
        assertEquals(count, projects.all().size)
        assertEquals(baselineSize, baseline.all().size)
        assertFalse(projects.all().count { it.title == SampleData.SHOP } > 1)
    }
}
