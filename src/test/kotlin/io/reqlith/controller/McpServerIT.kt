package io.reqlith.controller

import io.modelcontextprotocol.client.McpClient
import io.modelcontextprotocol.client.McpSyncClient
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport
import io.modelcontextprotocol.spec.McpSchema
import io.reqlith.config.McpReadOnlyDatabase
import io.reqlith.model.dto.ElementContent
import io.reqlith.model.entity.BaselineCategory
import io.reqlith.model.entity.Decision
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.LinkKind
import io.reqlith.model.entity.MemberRole
import io.reqlith.model.entity.TraceLink
import io.reqlith.repository.McpAccessLog
import io.reqlith.service.AccessTokenService
import io.reqlith.service.BaselineService
import io.reqlith.service.ElementService
import io.reqlith.service.PathService
import io.reqlith.service.ProjectService
import io.reqlith.service.ReviewService
import io.reqlith.service.StepValues
import io.reqlith.service.VerificationService
import io.reqlith.support.Fixtures
import io.reqlith.support.MsSqlContainerConfig
import io.reqlith.support.TestUsers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The MCP server over real HTTP, used by the MCP Java SDK client like an agent would. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(MsSqlContainerConfig::class, TestUsers::class, Fixtures::class)
class McpServerIT(
    @LocalServerPort private val port: Int,
    @Autowired private val users: TestUsers,
    @Autowired private val fixtures: Fixtures,
    @Autowired private val projects: ProjectService,
    @Autowired private val elements: ElementService,
    @Autowired private val reviews: ReviewService,
    @Autowired private val tokens: AccessTokenService,
    @Autowired private val accessLog: McpAccessLog,
    @Autowired private val paths: PathService,
    @Autowired private val readOnly: McpReadOnlyDatabase,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val baseline: BaselineService,
    @Autowired private val verification: VerificationService,
) {
    private val clients = mutableListOf<McpSyncClient>()

    @AfterEach
    fun closeClients() = clients.forEach { it.closeGracefully() }

    private fun client(token: String): McpSyncClient {
        val transport = HttpClientStreamableHttpTransport.builder("http://localhost:$port")
            .endpoint("/mcp")
            .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer $token"))
            .build()
        return McpClient.sync(transport)
            .clientInfo(McpSchema.Implementation("backlog-agent", "1.0"))
            .requestTimeout(Duration.ofSeconds(30))
            .build()
            .also {
                it.initialize()
                clients += it
            }
    }

    private fun McpSyncClient.call(tool: String, vararg args: Pair<String, Any>): McpSchema.CallToolResult =
        callTool(McpSchema.CallToolRequest(tool, mapOf(*args)))

    private fun McpSchema.CallToolResult.text(): String = content().filterIsInstance<McpSchema.TextContent>().joinToString("\n") { it.text() }

    /** v1 approved (BR-01, FR-01 "14 days"), then FR-01 changed to "30 days" in the draft. */
    private fun approvedProject(): Pair<String, String> {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        elements.create(owner, project, ElementType.BR, ElementContent("Fewer contacts", "Goal", null, setOf("kpi"), emptySet()))
        val fr = elements.create(
            owner,
            project,
            ElementType.FR,
            ElementContent("Request refund", "Refund within 14 days", null, setOf("ux"), setOf(TraceLink(LinkKind.DERIVED_FROM, "BR-01"))),
        )
        reviews.submit(owner, project, listOf(reviewer.userId))
        reviews.decide(reviewer, projects.get(project.key), Decision.ACCEPT, null)
        elements.update(
            owner,
            projects.get(project.key),
            fr.key,
            ElementContent("Request refund", "Refund within 30 days", null, setOf("ux"), setOf(TraceLink(LinkKind.DERIVED_FROM, "BR-01"))),
            elements.get(projects.get(project.key), fr.key).rowVersion,
        )
        return project.key to tokens.create(owner, "Backlog agent").value
    }

    @Test
    fun `agents read verification specs and coverage, against the current specs`() {
        val (key, token) = approvedProject()
        val project = projects.get(key)
        val author = users.create("Vera Verifier")
        fixtures.addMember(project, author, MemberRole.CONTRIBUTOR)
        val spec = verification.create(author, project, "Refunds")
        verification.update(
            author,
            project,
            spec.key,
            "spec \"Refunds\"\n  covers FR-01\nrule refund:\n  refund.days <= 30\nexample \"Late refund\":\n  when:\n    ask after 20 days\n" +
                "  expect:\n    refund.status == PAID\n",
            spec.rowVersion,
        )
        elements.update(
            author,
            projects.get(key),
            "FR-01",
            ElementContent("Request refund", "Refund within 45 days", null, setOf("ux"), setOf(TraceLink(LinkKind.DERIVED_FROM, "BR-01"))),
            elements.get(projects.get(key), "FR-01").rowVersion,
        )
        val mcp = client(token)

        val list = mcp.call("list_verification_specs", "project" to key).text()
        assertContains(list, "\"key\":\"VS-01\"")
        assertContains(list, "\"rules\":1,\"examples\":1,\"probes\":0,\"covers\":[\"FR-01\"],\"problems\":0,\"changedRequirements\":[\"FR-01\"]")

        val detail = mcp.call("get_verification_spec", "project" to key, "key" to "vs-01").text()
        assertContains(detail, "  covers FR-01\\nrule refund:")
        assertContains(detail, "\"requirements\":[{\"key\":\"FR-01\",\"type\":\"FR\",\"title\":\"Request refund\",\"description\":\"Refund within 45 days\"}]")
        assertContains(detail, "\"structure\":{\"intent\":")
        assertContains(detail, "\"rules\":[{\"name\":\"refund\",\"covers\":[],\"statements\":[{\"text\":\"refund.days <= 30\",\"natural\":false}]}]")
        assertContains(detail, "{\"name\":\"Late refund\",\"covers\":[],\"given\":[],\"actions\":[\"ask after 20 days\"],\"expect\":[{\"text\":")
        assertContains(detail, "\"titleBefore\":\"Request refund\"")
        assertContains(detail, "-Refund within 30 days")
        assertContains(detail, "+Refund within 45 days")
        assertTrue(mcp.call("get_verification_spec", "project" to key, "key" to "VS-99").isError)

        val trace = mcp.call("get_traceability", "project" to key).text()
        assertContains(trace, "{\"requirement\":\"FR-01\",\"spec\":\"VS-01\",\"title\":\"Refunds\"}")
        assertContains(trace, "\"unverifiedRequirements\":[\"BR-01\"]")
    }

    @Test
    fun `agents read the path to production with current and target lead time`() {
        val owner = users.create("Olive Owens")
        val reviewer = users.create("Rita Reyes")
        val project = fixtures.project(owner)
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        elements.create(owner, project, ElementType.BR, ElementContent("Fewer contacts", "Goal", null, emptySet(), emptySet()))
        reviews.submit(owner, project, listOf(reviewer.userId))
        reviews.decide(reviewer, projects.get(project.key), Decision.ACCEPT, null)
        val mcp = client(tokens.create(owner, "Planning agent").value)
        assertTrue(mcp.call("get_path_to_production", "project" to project.key).isError)

        paths.create(owner, projects.get(project.key))
        val plan = paths.plan(projects.get(project.key))!!
        fun values(lane: String, title: String, work: Int, wait: Int, parallelWith: UUID? = null) = StepValues(
            plan.columns.first { it.name == "Develop" }.id, plan.lanes.first { it.name == lane }.id, title, false, BigDecimal(work), BigDecimal(wait),
            parallelWith = parallelWith, targetWorkDays = if (title == "Build") BigDecimal(4) else null,
            targetChange = if (title == "Build") "Smaller increments" else null,
        )
        val build = paths.addStep(owner, projects.get(project.key), values("Development", "Build", 20, 0))
        paths.addStep(owner, projects.get(project.key), values("QA", "Test automation", 6, 1, parallelWith = build.id))

        val path = mcp.call("get_path_to_production", "project" to project.key).text()
        assertContains(path, "\"basedOnVersion\":1,\"newerApprovedVersion\":null")
        assertContains(path, "\"current\":{\"leadTimeDays\":20.0,\"workDays\":20.0,\"waitDays\":0.0,\"flowEfficiencyPercent\":100")
        assertContains(path, "\"target\":{\"leadTimeDays\":7.0,\"workDays\":6.0,\"waitDays\":1.0")
        assertContains(path, "\"number\":\"1B\",\"title\":\"Test automation\",\"phase\":\"Develop\",\"team\":\"QA\"")
        assertContains(path, "\"parallelWith\":\"1A\"")
        assertContains(path, "\"targetDeltaDays\":-16.0,\"whatChanges\":\"Smaller increments\"")
        assertContains(path, "\"id\":\"${build.id}\",\"number\":\"1A\"")
        assertContains(
            path,
            "\"currentSchedule\":{\"startDay\":0,\"workStartDay\":1.0,\"endDay\":7.0},\"targetSchedule\":{\"startDay\":0,\"workStartDay\":1.0,\"endDay\":7.0}",
        )
    }

    @Test
    fun `agents read approved content by default and the draft only on request`() {
        val (key, token) = approvedProject()
        val mcp = client(token)

        assertEquals(
            setOf(
                "list_projects", "get_prd", "search_requirements", "get_requirement", "get_traceability", "list_versions",
                "diff_versions", "get_review_status", "get_external_links", "list_roles", "list_baseline_requirements",
                "list_verification_specs", "get_verification_spec", "get_path_to_production",
            ),
            mcp.listTools().tools().map { it.name() }.toSet(),
        )
        assertTrue(mcp.listTools().tools().all { it.annotations()?.readOnlyHint() == true })

        val prd = mcp.call("get_prd", "project" to key).text()
        assertContains(prd, "Refund within 14 days")
        assertFalse(prd.contains("30 days"))

        val draft = mcp.call("get_requirement", "project" to key, "key" to "FR-01", "version" to "draft").text()
        assertContains(draft, "Refund within 30 days")

        val hits = mcp.call("search_requirements", "tag" to "ux").text()
        assertContains(hits, key)
        assertContains(hits, "FR-01")

        val diff = mcp.call("diff_versions", "project" to key, "from" to "1", "to" to "draft").text()
        assertContains(diff, "-Refund within 14 days")
        assertContains(diff, "+Refund within 30 days")

        val trace = mcp.call("get_traceability", "project" to key).text()
        assertContains(trace, "\"functionalWithoutScenario\":[\"FR-01\"]")

        assertContains(mcp.call("list_versions", "project" to key).text(), "\"version\":\"v1\"")
        assertContains(mcp.call("get_review_status", "project" to key).text(), "draft after v1")

        val unknown = mcp.call("get_requirement", "project" to key, "key" to "FR-99")
        assertTrue(unknown.isError)

        val log = accessLog.recent(projectKey = key)
        assertTrue(log.any { it.tool == "get_prd" && it.clientName == "backlog-agent" && it.tokenName == "Backlog agent" }, log.toString())
    }

    @Test
    fun `agents get the NFR baseline with every project`() {
        val (key, token) = approvedProject()
        val architect = users.create("Ada Archer", architect = true)
        val marker = UUID.randomUUID().toString().take(8)
        val security = baseline.create(architect, BaselineCategory.SECURITY, "Encrypt data at rest $marker", "AES-256 for all stores")
        val performance = baseline.create(architect, BaselineCategory.PERFORMANCE, "Fast pages $marker", "Under 2 s")
        val mcp = client(token)

        val all = mcp.call("list_baseline_requirements", "query" to marker).text()
        assertContains(all, security.key)
        assertContains(all, performance.key)
        assertTrue(all.indexOf(performance.key) < all.indexOf(security.key), "performance is listed before security: $all")
        val onlySecurity = mcp.call("list_baseline_requirements", "category" to "security", "query" to marker).text()
        assertContains(onlySecurity, "\"category\":\"Security\"")
        assertFalse(onlySecurity.contains(performance.key))
        assertTrue(mcp.call("list_baseline_requirements", "category" to "speed").isError)

        assertContains(mcp.call("get_prd", "project" to key).text(), "#### ${security.key} · Encrypt data at rest $marker")

        val hits = mcp.call("search_requirements", "project" to key, "text" to marker).text()
        assertContains(hits, "\"project\":\"baseline\"")
        assertContains(hits, security.key)
        assertFalse(mcp.call("search_requirements", "project" to key, "type" to "FR", "text" to marker).text().contains(security.key))

        val editor = users.create("Carla Conti")
        val project = projects.get(key)
        fixtures.addMember(project, editor, MemberRole.CONTRIBUTOR)
        val nfr = elements.create(
            editor,
            project,
            ElementType.NFR,
            ElementContent("Encrypt refund photos", null, null, emptySet(), setOf(TraceLink(LinkKind.DERIVED_FROM, security.key))),
        )
        val trace = mcp.call("get_traceability", "project" to key, "version" to "draft").text()
        assertContains(trace, "{\"from\":\"${nfr.key}\",\"kind\":\"Derived from\",\"to\":\"${security.key}\"}")
        assertContains(trace, "{\"key\":\"${security.key}\",")
        assertContains(trace, "\"brokenLinks\":[]")

        val detail = mcp.call("get_requirement", "project" to key, "key" to security.key.lowercase()).text()
        assertContains(detail, "AES-256 for all stores")
        assertContains(detail, "/baseline/${security.key}")
        assertTrue(mcp.call("get_requirement", "project" to key, "key" to "BL-9999").isError)

        baseline.markNotRelevant(editor, project, performance.key, "Batch interface only")
        val prd = mcp.call("get_prd", "project" to key).text()
        assertFalse(prd.contains("#### ${performance.key}"))
        assertContains(prd, "- ${performance.key} · Fast pages $marker (Performance) — Batch interface only")
        val scopedHits = mcp.call("search_requirements", "project" to key, "text" to marker).text()
        assertContains(scopedHits, security.key)
        assertFalse(scopedHits.contains(performance.key), "not relevant for this project: $scopedHits")
        assertContains(mcp.call("search_requirements", "text" to marker).text(), performance.key)
        assertContains(
            mcp.call("get_requirement", "project" to key, "key" to performance.key).text(),
            "\"relevance\":\"Not relevant for $key: Batch interface only\"",
        )
    }

    @Test
    fun `requests without a valid token are rejected with a pointer to the resource metadata`() {
        val (_, token) = approvedProject()
        val http = HttpClient.newHttpClient()
        fun post(auth: String?) = http.send(
            HttpRequest.newBuilder(URI("http://localhost:$port/mcp"))
                .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
                .apply { auth?.let { header("Authorization", it) } }
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        val anonymous = post(null)
        assertEquals(401, anonymous.statusCode())
        assertContains(anonymous.headers().firstValue("WWW-Authenticate").orElse(""), "/.well-known/oauth-protected-resource")
        assertEquals(401, post("Bearer rql_not-a-real-token").statusCode())

        val owner = users.create("Oscar Ortiz")
        val revoked = tokens.create(owner, "old")
        tokens.revoke(owner, revoked.token.id)
        assertEquals(401, post("Bearer ${revoked.value}").statusCode())
        assertEquals(401, post("Bearer $token-tampered").statusCode())

        val metadata = http.send(
            HttpRequest.newBuilder(URI("http://localhost:$port/.well-known/oauth-protected-resource")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(200, metadata.statusCode())
        assertContains(metadata.body(), "authorization_servers")
    }

    @Test
    fun `the MCP database connection cannot write`() {
        assertTrue(readOnly.jdbc.sql("select count(*) from project").query(Int::class.java).single() >= 0)
        assertFailsWith<DataAccessException> { readOnly.jdbc.sql("update project set title = title").update() }
        assertFailsWith<DataAccessException> { readOnly.jdbc.sql("delete from mcp_access_log").update() }
        assertEquals("reqlith_mcp", readOnly.jdbc.sql("select user_name()").query(String::class.java).single())
        assertTrue(jdbc.sql("select count(*) from project").query(Int::class.java).single() >= 0)
    }
}
