package io.reqlith.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.ElementContent
import io.reqlith.model.dto.ProjectDetails
import io.reqlith.model.entity.AppUser
import io.reqlith.model.entity.BaselineCategory
import io.reqlith.model.entity.BaselineRequirement
import io.reqlith.model.entity.Decision
import io.reqlith.model.entity.Element
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.LinkKind
import io.reqlith.model.entity.MemberRole
import io.reqlith.model.entity.PathStep
import io.reqlith.model.entity.Priority
import io.reqlith.model.entity.Project
import io.reqlith.model.entity.TraceLink
import io.reqlith.repository.WorkspaceRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

private val logger = KotlinLogging.logger {}

/**
 * Sample data for local development and manual testing (`reqlith.dev.sample-data`, on in the `local` profile):
 * the Keycloak test users, an NFR baseline and two projects that show most features. It goes through the normal
 * services, so it always matches the current code. Each part is skipped when it is already there (the baseline when
 * any baseline requirement exists, a project when one with its title exists), so restarts add nothing twice.
 */
@Component
class SampleData(
    @param:Value("\${reqlith.dev.sample-data:false}") private val enabled: Boolean,
    private val users: UserService,
    private val workspaces: WorkspaceRepository,
    private val projects: ProjectService,
    private val memberships: MembershipService,
    private val elements: ElementService,
    private val roles: RoleService,
    private val reviews: ReviewService,
    private val baseline: BaselineService,
    private val verification: VerificationService,
    private val paths: PathService,
    private val transactions: TransactionTemplate,
) {
    /** A test user of the dev realm (src/main/dev/keycloak); the id is the Keycloak subject. */
    private class Person(val subject: String, email: String, name: String, override val isArchitect: Boolean = false) : CurrentUser {
        override val emailAddress: String = email
        override val displayName: String = name
        override val initials: String = AppUser.initialsOf(name)
        override lateinit var userId: UUID
    }

    private val owner1 = Person("50d6a495-9c56-4965-88c7-2141eebe12a2", "owner1@reqlith.local", "Olive Owens")
    private val owner2 = Person("c5c7a97c-6a10-44a8-8775-937a529d68b7", "owner2@reqlith.local", "Oscar Ortiz")
    private val contrib1 = Person("a461d807-0eed-49ad-a522-adcfdb38e78c", "contrib1@reqlith.local", "Carla Conti")
    private val reviewer1 = Person("4cc14bab-9db0-4205-813b-493127097847", "reviewer1@reqlith.local", "Rita Reyes")
    private val reviewer2 = Person("f169468c-8b0f-4ae5-96a2-a037870a14d8", "reviewer2@reqlith.local", "Raj Rao")
    private val viewer1 = Person("30ac119d-c71a-4971-93fe-cf7d6025292f", "viewer1@reqlith.local", "Vera Voss")
    private val architect1 = Person("8e3b6f0a-2c4d-4b7e-9a51-6d2f0c9e7b13", "architect1@reqlith.local", "Ada Archer", isArchitect = true)
    private val people = listOf(owner1, owner2, contrib1, reviewer1, reviewer2, viewer1, architect1)

    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        if (!enabled) return
        runCatching { load() }.onFailure { logger.error(it) { "Sample data could not be loaded" } }
    }

    /** Loads whatever is missing; safe to call again. */
    fun load() {
        people.forEach { it.userId = users.provision(it.subject, it.emailAddress, it.displayName).id }
        val requirements = transactions.execute { baselineRequirements() }!!
        transactions.execute { if (!exists(SHOP)) shop(requirements) }
        transactions.execute { if (!exists(PAYMENTS)) payments(requirements) }
        transactions.execute { projects.all().firstOrNull { it.title == SHOP }?.takeIf { paths.map(it) == null }?.let(::shopPath) }
        // Members added to the samples later reach existing databases too.
        transactions.execute {
            projects.all().filter { it.title in MEMBERS }.forEach { project -> join(project, *MEMBERS.getValue(project.title).invoke(this)) }
        }
    }

    private fun exists(title: String) = projects.all().any { it.title == title }

    private fun baselineRequirements(): Map<BaselineCategory, BaselineRequirement> {
        if (baseline.all().isEmpty()) {
            BASELINE.forEach { (category, title, body) -> baseline.create(architect1, category, title, body) }
            logger.info { "Sample data: NFR baseline created requirements=${BASELINE.size}" }
        }
        return baseline.all().groupBy { it.category }.mapValues { it.value.first() }
    }

    // ------------------------------------------------------------------ online shop: approved v1, then a change

    private fun shop(requirements: Map<BaselineCategory, BaselineRequirement>) {
        val project = projects.create(
            owner1,
            general(),
            ProjectDetails(SHOP, "Discount tiers and free shipping in the web shop cart.", setOf("cart", "pricing"), setOf("Sales")),
        )
        join(project, *MEMBERS.getValue(SHOP).invoke(this))
        projects.updateBasicInfo(owner1, project, SHOP_BASIC_INFO, project.rowVersion)
        projects.updateSolutionDesign(owner1, projects.get(project.key), SHOP_SOLUTION_DESIGN, projects.get(project.key).rowVersion)
        role(project, "Customer", "Buys products in the web shop.", "Fills the cart and checks out; gets tier discounts.")
        role(project, "Shop manager", "Runs the web shop: prices, promotions and shipping.", "Sets the discount tiers and the free shipping threshold.")

        val br =
            add(
                project,
                ElementType.BR,
                "Raise the average order value",
                "Raise the average order value by **8%** within two quarters.",
                Priority.MUST,
                setOf("kpi"),
            )
        val loyal = add(
            project,
            ElementType.SR,
            "Loyal customers get a discount",
            "GOLD and PLATINUM customers expect a reward for large orders.",
            Priority.MUST,
            links = setOf(link(LinkKind.DERIVED_FROM, br)),
        )
        val cost = add(
            project,
            ElementType.SR,
            "Customers know the shipping cost before paying",
            "The cart shows shipping cost and any free shipping before checkout.",
            Priority.SHOULD,
            links = setOf(link(LinkKind.DERIVED_FROM, br)),
        )
        add(
            project,
            ElementType.FR,
            "Discount tiers",
            "GOLD and PLATINUM customers get a **10%** discount on carts of at least 500 EUR. Other customers get at most 5%.",
            Priority.MUST,
            setOf("pricing"),
            setOf(link(LinkKind.DERIVED_FROM, loyal)),
        )
        val threshold = add(
            project,
            ElementType.FR,
            "Free shipping threshold",
            "Carts of at least **200 EUR** ship for free.",
            Priority.MUST,
            links = setOf(link(LinkKind.DERIVED_FROM, cost)),
        )
        add(
            project,
            ElementType.FR,
            "Shipping exceptions",
            "Oversized carts never ship for free.",
            Priority.SHOULD,
            links = setOf(link(LinkKind.DERIVED_FROM, cost)),
        )
        add(project, ElementType.FR, "Order totals consistency", "The total is the subtotal minus the discount plus shipping, to the cent.", Priority.MUST)
        add(
            project,
            ElementType.NFR,
            "Cart total updates within 300 ms",
            "Changing a quantity updates discount, shipping and total within 300 ms (p95).",
            Priority.SHOULD,
            links = setOfNotNull(requirements[BaselineCategory.PERFORMANCE]?.let { TraceLink(LinkKind.DERIVED_FROM, it.key) }),
        )
        add(project, ElementType.AS, "Prices include VAT", "All amounts in the cart are gross prices in EUR.")
        val abuse = add(project, ElementType.RK, "Discount abuse with shared accounts", "Several people may share a GOLD account to get the discount.")
        add(
            project,
            ElementType.SC,
            "Gold customer checks out a large cart",
            "1. A GOLD customer adds goods worth 600 EUR.\n2. The cart shows 60 EUR discount and free shipping.\n3. The customer pays 540 EUR.",
            links = setOf(TraceLink(LinkKind.VERIFIED_BY, "FR-01"), TraceLink(LinkKind.VERIFIED_BY, "FR-02")),
        )
        add(
            project,
            ElementType.DP,
            "Pricing service provides customer tiers",
            "The cart reads the customer tier from the pricing service.",
            links = setOf(TraceLink(LinkKind.MITIGATES, abuse.key)),
        )

        val spec = verification.create(contrib1, project, "Cart: discounts and shipping")
        verification.update(contrib1, project, spec.key, SHOP_SPEC, spec.rowVersion)

        reviews.submit(owner1, projects.get(project.key), listOf(reviewer1.userId, reviewer2.userId))
        reviews.decide(reviewer1, projects.get(project.key), Decision.ACCEPT, "Clear tiers and thresholds.")
        reviews.decide(reviewer2, projects.get(project.key), Decision.ACCEPT, null)

        // After approval: the threshold changes, so the project is "Draft after v1" and the spec shows the change.
        elements.update(
            contrib1,
            projects.get(project.key),
            threshold.key,
            ElementContent(
                "Free shipping threshold",
                "Carts of at least **150 EUR** ship for free.",
                Priority.MUST,
                emptySet(),
                setOf(link(LinkKind.DERIVED_FROM, cost)),
            ),
            elements.get(projects.get(project.key), threshold.key).rowVersion,
        )
        logger.info { "Sample data: project ${project.key} created (approved v1 with a change after it)" }
    }

    // ------------------------------------------------------------------ payment API: a draft, baseline partly not relevant

    private fun payments(requirements: Map<BaselineCategory, BaselineRequirement>) {
        val project = projects.create(
            owner2,
            general(),
            ProjectDetails(PAYMENTS, "Partners read the status of their payments through an API.", setOf("api"), setOf("Payments")),
        )
        join(project, *MEMBERS.getValue(PAYMENTS).invoke(this))
        projects.updateBasicInfo(owner2, project, PAYMENTS_BASIC_INFO, project.rowVersion)
        val br =
            add(
                project,
                ElementType.BR,
                "Fewer status calls to support",
                "Partners find payment status themselves, halving support calls about it.",
                Priority.MUST,
            )
        add(
            project,
            ElementType.FR,
            "Get the status of a payment",
            "`GET /payments/{id}` returns PENDING, PAID, FAILED or REFUNDED.",
            Priority.MUST,
            links = setOf(link(LinkKind.DERIVED_FROM, br)),
        )
        add(
            project,
            ElementType.FR,
            "Notify partners of status changes",
            "A webhook posts every status change to the partner's URL.",
            Priority.SHOULD,
            links = setOf(link(LinkKind.DERIVED_FROM, br)),
        )
        add(
            project,
            ElementType.NFR,
            "Status answers within 300 ms",
            "95% of status requests are answered within 300 ms with 50 concurrent requests.",
            Priority.MUST,
            links = setOfNotNull(requirements[BaselineCategory.PERFORMANCE]?.let { TraceLink(LinkKind.DERIVED_FROM, it.key) }),
        )
        listOf(BaselineCategory.USABILITY, BaselineCategory.ACCESSIBILITY).mapNotNull { requirements[it] }.forEach {
            baseline.markNotRelevant(owner2, project, it.key, "API only, no user interface")
        }
        val spec = verification.create(contrib1, project, "Payment status")
        verification.update(contrib1, project, spec.key, PAYMENTS_SPEC, spec.rowVersion)
        logger.info { "Sample data: project ${project.key} created (draft)" }
    }

    // ------------------------------------------------------------------ online shop: path to production (the design's map)

    private fun shopPath(project: Project) {
        val owner = ownerOf(project)
        val map = paths.create(owner, project)
        val plan = paths.plan(map)
        fun column(name: String) = plan.columns.first { it.name == name }.id
        fun lane(name: String) = plan.lanes.first { it.name == name }.id
        fun step(
            column: String,
            lane: String,
            title: String,
            work: Int,
            wait: Int,
            target: Pair<Int, Int>?,
            change: String? = null,
            automated: Boolean = false,
            bottleneck: Boolean = false,
            parallelWith: PathStep? = null,
            waitReason: String? = null,
            environment: String? = null,
        ): PathStep = paths.addStep(
            owner,
            project,
            StepValues(
                column(column), lane(lane), title, automated, work.toBigDecimal(), wait.toBigDecimal(), waitReason, environment, bottleneck, parallelWith?.id,
                target?.first?.toBigDecimal(), target?.second?.toBigDecimal(), change,
            ),
        )
        val requirements = "Requirements processing"
        val analysis = step(requirements, "Product", "Requirements analysis", 5, 7, 4 to 4, "Acceptance criteria written as executable tests")
        step(requirements, "UX", "User research & prototypes", 5, 3, 3 to 2, "Prototypes tested with the acceptance criteria", parallelWith = analysis)
        step(
            requirements,
            "Architecture & Solution Design",
            "Solution design & ADRs",
            4,
            6,
            3 to 3,
            "ADRs reviewed in the squads' rhythm",
            parallelWith = analysis,
        )
        step("Review", "Product", "Requirements review", 3, 5, 3 to 3, "Review with squads as requirements land")
        val build = step("Develop", "Development", "Build & unit test", 20, 0, 20 to 0, "No change", automated = true)
        step("Develop", "UX", "Design reviews with squads", 4, 2, null, parallelWith = build)
        step("Develop", "Architecture & Solution Design", "Architecture & API reviews", 3, 4, null, parallelWith = build)
        step("Develop", "QA", "Test automation with squads", 6, 1, null, parallelWith = build)
        step("Develop", "Security", "Threat modelling", 2, 5, null, parallelWith = build)
        step("Develop", "Development", "Functional test", 10, 2, 8 to 0, "Regression suite runs on every merge", automated = true)
        val test = "Test & harden"
        step(
            test, "QA", "Integration test (SIT)", 8, 12, 3 to 2, "Integration tests in squad pipelines", bottleneck = true,
            waitReason = "Queued for the shared SIT environment; defects found here go back to squads late in the cycle.", environment = "SIT (shared)",
        )
        step(test, "Security", "Security review", 5, 15, 2 to 4, "SAST/DAST scans in pipeline", bottleneck = true)
        step(test, "QA", "Performance test", 4, 8, 2 to 3, "Load test stage in pipeline")
        step(test, "Product", "User acceptance", 6, 10, 6 to 8, "Regular demos with business users")
        step("Release", "Operations", "Change approval", 1, 14, 1 to 8, "Standard change, auto-approved", bottleneck = true)
        step("Release", "Operations", "Deploy to prod", 1, 3, 1 to 1, "Pipeline deploy")
        logger.info { "Sample data: path map for ${project.key} created" }
    }

    // ------------------------------------------------------------------ helpers

    private fun general(): UUID = workspaces.findAll().first { it.key == "GEN" }.id

    /** Adds those who are not members yet (invited by the owner, then accepted). */
    private fun join(project: Project, vararg members: Pair<Person, MemberRole>) {
        val current = memberships.members(project).map { it.id.userId }.toSet()
        members.filter { it.first.userId !in current }.forEach { (person, role) ->
            val invitation = memberships.invite(ownerOf(project), project, person.emailAddress, role)
            memberships.accept(person, invitation.id)
        }
    }

    private fun role(project: Project, name: String, description: String, context: String) {
        val owner = ownerOf(project)
        val existing = roles.all().firstOrNull { it.name == name }
        if (existing !=
            null
        ) {
            roles.addExisting(owner, projects.get(project.key), existing.id, context)
        } else {
            roles.createAndAdd(owner, projects.get(project.key), name, description, context)
        }
    }

    private fun add(
        project: Project,
        type: ElementType,
        title: String,
        body: String,
        priority: Priority? = null,
        tags: Set<String> = emptySet(),
        links: Set<TraceLink> = emptySet(),
    ): Element = elements.create(ownerOf(project), projects.get(project.key), type, ElementContent(title, body, priority, tags, links))

    private fun ownerOf(project: Project): Person = people.first { it.userId == project.createdBy }

    private fun link(kind: LinkKind, to: Element) = TraceLink(kind, to.key)

    companion object {
        const val SHOP = "Online shop: cart discounts and shipping"
        const val PAYMENTS = "Payment status API"

        /** Members besides the creator; owner1 contributes to the payment API so one user can edit every sample. */
        private val MEMBERS: Map<String, SampleData.() -> Array<Pair<Person, MemberRole>>> = mapOf(
            SHOP to
                { arrayOf(owner2 to MemberRole.OWNER, contrib1 to MemberRole.CONTRIBUTOR, reviewer1 to MemberRole.REVIEWER, reviewer2 to MemberRole.REVIEWER) },
            PAYMENTS to { arrayOf(owner1 to MemberRole.CONTRIBUTOR, contrib1 to MemberRole.CONTRIBUTOR, reviewer1 to MemberRole.REVIEWER) },
        )

        private val BASELINE = listOf(
            Triple(BaselineCategory.PERFORMANCE, "Pages respond within 2 seconds", "95% of page loads complete within **2 s**, measured at the server."),
            Triple(BaselineCategory.AVAILABILITY, "99.9% monthly availability", "Planned maintenance is announced a week ahead and not counted."),
            Triple(BaselineCategory.RELIABILITY, "Recovery within one hour", "Recovery time objective 1 hour, recovery point objective 5 minutes."),
            Triple(BaselineCategory.SECURITY, "Encrypt data at rest", "All data stores use AES-256 encryption with managed keys."),
            Triple(BaselineCategory.SECURITY, "Single sign-on", "Users sign in through the company identity provider (OIDC)."),
            Triple(BaselineCategory.USABILITY, "Works on screens down to 360 px", "Every page is usable on phones without horizontal scrolling."),
            Triple(BaselineCategory.ACCESSIBILITY, "WCAG 2.1 level AA", "User interfaces meet WCAG 2.1 AA; checked before each release."),
            Triple(BaselineCategory.MAINTAINABILITY, "Structured logs with a correlation id", "Every log line carries the request id and the user id."),
            Triple(
                BaselineCategory.COMPLIANCE,
                "Personal data deleted within 30 days",
                "On request, personal data is deleted or anonymized within 30 days (GDPR).",
            ),
        )

        private val SHOP_BASIC_INFO = """
            |## Problem statement
            |
            |Large orders are rare: customers with high spending see no reward, and shipping costs show up only at payment.
            |
            |## Scope
            |
            |### In scope
            |
            |- Discount tiers by customer tier and cart value
            |- Free shipping above a threshold, with exceptions
            |
            |### Out of scope
            |
            |- Coupon codes
            |
            |## Success metrics
            |
            |- Average order value +8% within two quarters
            |- Fewer abandoned carts at the shipping step
            |
        """.trimMargin()

        private val SHOP_SOLUTION_DESIGN = """
            |## Architecture overview
            |
            |The cart asks the pricing service for discounts and shipping whenever it changes.
            |
            |```mermaid
            |flowchart LR
            |  Cart[Web shop cart] -->|cart, customer| Pricing[Pricing service]
            |  Pricing -->|tier| CRM[(Customer data)]
            |  Pricing -->|discount, shipping| Cart
            |```
            |
            |## Key decisions
            |
            |- Discounts are computed on the server, never in the browser.
            |
        """.trimMargin()

        private val SHOP_SPEC = """
            |spec "Cart: discounts and shipping" version 0.5
            |  covers FR-01, FR-02, FR-03, FR-04
            |
            |intent:
            |  Discounts and free shipping for the cart.
            |  Prices in EUR.
            |
            |rule discount-tiers:
            |  Large carts of loyal customers are rewarded, never penalized
            |  if cart.subtotal >= 500 EUR and customer.tier in [GOLD, PLATINUM]
            |  then order.discount == cart.subtotal * 0.1 within 0.01 EUR
            |  else order.discount <= cart.subtotal * 0.05
            |  order.discount >= 0 EUR
            |
            |rule free-shipping:
            |  if cart.subtotal >= 200 EUR and not cart.oversized == true
            |  then order.shipping == 0 EUR
            |
            |rule totals-consistent:
            |  order.total == cart.subtotal - order.discount + order.shipping within 0.01 EUR
            |
            |example "Gold customer with a large cart":
            |  given:
            |    customer.tier = GOLD
            |    customer.country = "PL"
            |    cart.subtotal = 600 EUR
            |    cart.oversized = false
            |  when:
            |    add the customer's cart to checkout
            |    confirm the order
            |  expect:
            |    order.discount == 60 EUR
            |    order.total == 540 EUR within 0.01 EUR
            |    order.status == CONFIRMED
            |    customer.loyaltyPoints changed
            |    the confirmation shows the discount next to the total
            |
            |example "Free shipping threshold":
            |  given:
            |    customer.tier = STANDARD
            |    shipping.base-rate = 15 EUR
            |  when:
            |    check out a cart worth <cart.subtotal> (oversized: <cart.oversized>)
            |  cases:
            |    | cart.subtotal | cart.oversized || order.shipping | order.discount |
            |    | 199.99 EUR    | false          || 15 EUR         | *              |  # just below the threshold
            |    | 200 EUR       | false          || 0 EUR          | *              |  # exactly at the threshold
            |    | 450 EUR       | true           || 15 EUR         | 0 EUR          |  # oversized never ships free
            |
            |probe discount-boundary:
            |  given:
            |    customer.country = "PL"
            |  when:
            |    check out the cart
            |  vary cart.subtotal around 500 EUR by 1 EUR step 0.5 EUR
            |  vary customer.tier in [STANDARD, SILVER, GOLD, PLATINUM]
            |  check rules discount-tiers, totals-consistent
            |  check order.discount >= 0 EUR and order.total > 0 EUR
            |
        """.trimMargin()

        private val PAYMENTS_BASIC_INFO = """
            |## Problem statement
            |
            |Partners call support to learn whether a payment went through.
            |
            |## Scope
            |
            |### In scope
            |
            |- Status lookup and status change notifications for partners
            |
            |### Out of scope
            |
            |- A user interface: partners integrate through the API
            |
            |## Success metrics
            |
            |- Support calls about payment status halved
            |
        """.trimMargin()

        private val PAYMENTS_SPEC = """
            |spec "Payment status" version 0.5
            |  covers FR-01, NFR-01
            |
            |intent:
            |  Partners read the status of their payments.
            |
            |rule status-known:
            |  payment.status in [PENDING, PAID, FAILED, REFUNDED]
            |
            |example "Paid payment":
            |  given:
            |    a partner with one captured payment
            |    payment.id = "PAY-1001"
            |    payment.captured = true
            |  when:
            |    the partner asks for the status of <payment.id>
            |  expect:
            |    response.code == 200
            |    payment.status == PAID
            |
            |probe response-time:
            |  vary request.concurrency from 1 to 50 step 7
            |  check response.duration <= 300 ms
            |
        """.trimMargin()
    }
}
