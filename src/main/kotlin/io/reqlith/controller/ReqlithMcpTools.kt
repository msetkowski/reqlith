package io.reqlith.controller

import com.github.difflib.DiffUtils
import com.github.difflib.UnifiedDiffUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import io.reqlith.config.ReqlithProperties
import io.reqlith.exception.NotFoundException
import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.ApprovalRow
import io.reqlith.model.dto.BaselineItem
import io.reqlith.model.dto.BaselineRow
import io.reqlith.model.dto.ChangeKind
import io.reqlith.model.dto.CoveredRequirementOut
import io.reqlith.model.dto.DocElement
import io.reqlith.model.dto.ExportOptions
import io.reqlith.model.dto.ItemChange
import io.reqlith.model.dto.LinkRow
import io.reqlith.model.dto.McpPrincipal
import io.reqlith.model.dto.PathPhaseOut
import io.reqlith.model.dto.PathScheduleOut
import io.reqlith.model.dto.PathStepOut
import io.reqlith.model.dto.PathToProduction
import io.reqlith.model.dto.PathTotalsOut
import io.reqlith.model.dto.PrdInput
import io.reqlith.model.dto.ProjectDocument
import io.reqlith.model.dto.ProjectRow
import io.reqlith.model.dto.ProjectSummary
import io.reqlith.model.dto.RequirementChangeOut
import io.reqlith.model.dto.RequirementDetail
import io.reqlith.model.dto.RequirementHit
import io.reqlith.model.dto.ReviewNote
import io.reqlith.model.dto.ReviewStatus
import io.reqlith.model.dto.ReviewerDecision
import io.reqlith.model.dto.RoleRow
import io.reqlith.model.dto.SpecProblem
import io.reqlith.model.dto.SuggestionOut
import io.reqlith.model.dto.TraceEdge
import io.reqlith.model.dto.TraceLinkOut
import io.reqlith.model.dto.TraceNode
import io.reqlith.model.dto.TraceVerification
import io.reqlith.model.dto.Traceability
import io.reqlith.model.dto.VerificationSpecDetail
import io.reqlith.model.dto.VerificationSpecSummary
import io.reqlith.model.dto.VersionDiff
import io.reqlith.model.dto.VersionRow
import io.reqlith.model.dto.VersionSummary
import io.reqlith.model.entity.BaselineCategory
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.Suggestion
import io.reqlith.repository.McpAccessLog
import io.reqlith.repository.McpReadModel
import io.reqlith.service.CoverageColumn
import io.reqlith.service.Estimate
import io.reqlith.service.PathTotals
import io.reqlith.service.PrdMarkdownWriter
import io.reqlith.service.ProjectDiff
import io.reqlith.service.StepTiming
import io.reqlith.service.VerificationCoverage
import io.reqlith.service.VerificationLinks
import io.reqlith.spectest.CheckRules
import io.reqlith.spectest.ProbeSection
import io.reqlith.spectest.SpecTest
import org.springframework.ai.mcp.annotation.McpTool
import org.springframework.ai.mcp.annotation.McpToolParam
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Read-only MCP tools for agents (assess requirements, suggest improvements, build a backlog elsewhere).
 * Every tool defaults to the latest approved version, reads only through [McpReadModel] and is logged.
 */
@Component
class ReqlithMcpTools(private val read: McpReadModel, private val log: McpAccessLog, private val properties: ReqlithProperties) {
    @McpTool(
        name = "list_projects",
        description = "List requirement projects with state, latest approved version, owners, tags and domains.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun listProjects(
        @McpToolParam(description = "Optional text to match in key, title, tags or domains", required = false) query: String?,
        context: McpSyncRequestContext,
    ): List<ProjectSummary> = tool("list_projects") {
        audit(context, "list_projects", null, mapOf("query" to query))
        val needle = query?.trim()?.lowercase().orEmpty()
        read.projects()
            .filter { p -> needle.isEmpty() || (listOf(p.key, p.title, p.summary.orEmpty()) + p.tags + p.domains).any { it.lowercase().contains(needle) } }
            .map { p ->
                ProjectSummary(
                    p.key, p.title, p.summary, p.workspace, if (p.status == "IN_REVIEW") "in review" else "draft",
                    p.latestApprovedVersion?.let { "v$it" }, p.owners, p.tags, p.domains, url("/p/${p.key}"), p.updatedAt,
                )
            }
    }

    @McpTool(
        name = "get_prd",
        description = "The whole specification of a project as one PRD in Markdown " +
            "(basic information, business, stakeholder and solution requirements including the NFR baseline, roles, scenarios, " +
            "solution design, traceability). Baseline requirements the project marked as not relevant are listed separately.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getPrd(
        @McpToolParam(description = "Project key, e.g. PRJ-PAY-014") project: String,
        @McpToolParam(description = "Version: omit for the latest approved version, \"2\", \"3-rc1\" or \"draft\"", required = false) version: String?,
        @McpToolParam(description = "Include review comments and suggestions (default false)", required = false) includeReviewComments: Boolean?,
        context: McpSyncRequestContext,
    ): String = tool("get_prd") {
        val p = read.project(project)
        audit(context, "get_prd", p.key, mapOf("version" to version, "includeReviewComments" to includeReviewComments))
        val resolved = read.document(p, version)
        val history = read.versions(p).filter { resolved.version == null || !it.submittedAt.isAfter(resolved.version.submittedAt) }
        val ids = history.map { it.id }
        val decisions = read.decisions(ids).groupBy { it.versionId }
        val labels = history.associate { it.id to it.label }
        val notes = read.suggestions(ids).map { s ->
            ReviewNote(
                labels[s.versionId].orEmpty(),
                target(s.elementKey),
                s.author,
                listOfNotNull(s.comment, s.proposedMd?.let { "Suggested wording: $it" }).joinToString(" — ") + " [${s.status.lowercase()}]",
            )
        } + read.comments(ids).map { c -> ReviewNote(labels[c.versionId].orEmpty(), c.elementKey?.let(::target) ?: "General", c.author, c.body) }
        val input = PrdInput(
            document = resolved.document,
            versionLabel = resolved.label,
            status = resolved.status,
            date = (resolved.version?.closedAt ?: resolved.version?.submittedAt ?: p.updatedAt).toString(),
            contentHash = resolved.version?.contentHash,
            approvals = history.sortedBy { it.submittedAt }.map { v ->
                ApprovalRow(
                    v.label,
                    v.status.lowercase().replace('_', ' '),
                    "${v.submittedAt} by ${v.submittedBy}",
                    decisions[v.id].orEmpty().joinToString("; ") { "${it.reviewer}: ${it.decision.lowercase()}" },
                )
            },
            notes = notes,
            baseline = read.notRelevantBaseline(p).let { excluded ->
                read.baseline().map { BaselineItem(it.key, it.category, it.title, it.bodyMarkdown, it.key in excluded, excluded[it.key]) }
            },
        )
        PrdMarkdownWriter.write(input, ExportOptions(traceabilityMatrix = true, approvalRecord = true, reviewComments = includeReviewComments == true))
    }

    @McpTool(
        name = "search_requirements",
        description = "Find requirements, scenarios, assumptions, risks and dependencies by type, tag or text. " +
            "Searches the latest approved version of each project unless a version is given. Without a type or with type NFR, " +
            "matching baseline non-functional requirements (keys BL-…, project \"baseline\") are included: they apply to every project, " +
            "except those the given project marked as not relevant.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun searchRequirements(
        @McpToolParam(description = "Project key; omit to search all projects with an approved version", required = false) project: String?,
        @McpToolParam(
            description = "Element type: BR (business), SR (stakeholder), FR (functional), NFR (non-functional), " +
                "SC (scenario), AS (assumption), RK (risk), DP (dependency)",
            required = false,
        ) type: String?,
        @McpToolParam(description = "Text to find in key, title or body", required = false) text: String?,
        @McpToolParam(description = "Tag to match", required = false) tag: String?,
        @McpToolParam(description = "Version (only with a project): omit for latest approved, \"2\", \"3-rc1\" or \"draft\"", required = false) version:
        String?,
        context: McpSyncRequestContext,
    ): List<RequirementHit> = tool("search_requirements") {
        audit(context, "search_requirements", project, mapOf("type" to type, "text" to text, "tag" to tag, "version" to version))
        val wantedType = type?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let {
            runCatching {
                ElementType.valueOf(it)
            }.getOrElse { throw ValidationException("type", "Unknown type $type. Use one of ${ElementType.entries.joinToString()}") }
        }
        val needle = text?.trim()?.lowercase().orEmpty()
        val wantedTag = tag?.trim()?.removePrefix("#")?.lowercase()
        val scoped = project?.let { read.project(it) }
        val sources = if (scoped != null) {
            listOf(read.document(scoped, version))
        } else {
            read.projects().filter { it.latestApprovedVersion != null }.map { read.document(it, null) }
        }
        val projectHits = sources.flatMap { doc ->
            doc.document.elements.filter { e ->
                (wantedType == null || e.type == wantedType) &&
                    (wantedTag.isNullOrEmpty() || e.tags.any { it.lowercase() == wantedTag }) &&
                    (needle.isEmpty() || listOf(e.key, e.title, e.body.orEmpty()).any { it.lowercase().contains(needle) })
            }.map { e -> hit(doc.document.project.key, doc.label, e, needle) }
        }
        // Baseline requirements have no tags, so a tag search never matches them.
        val baselineHits = if ((wantedType == null || wantedType == ElementType.NFR) && wantedTag.isNullOrEmpty()) {
            val excluded = scoped?.let { read.notRelevantBaseline(it) }.orEmpty()
            read.baseline().filter { b ->
                b.key !in excluded &&
                    (needle.isEmpty() || listOf(b.key, b.title, b.category, b.bodyMarkdown.orEmpty()).any { it.lowercase().contains(needle) })
            }
                .map { b -> RequirementHit(BASELINE, CURRENT_BASELINE, b.key, baselineType(b), b.title, null, emptyList(), excerpt(b.bodyMarkdown, needle)) }
        } else {
            emptyList()
        }
        (projectHits + baselineHits).take(200)
    }

    @McpTool(
        name = "get_requirement",
        description = "One element with its Markdown body, priority, tags, traceability in both directions and external links (JIRA, ADO). " +
            "Baseline keys (BL-…) work with any project key: the baseline applies to every project unless it marked the requirement as not relevant.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getRequirement(
        @McpToolParam(description = "Project key") project: String,
        @McpToolParam(description = "Element key, e.g. FR-12") key: String,
        @McpToolParam(description = "Version: omit for latest approved, \"2\", \"3-rc1\" or \"draft\"", required = false) version: String?,
        context: McpSyncRequestContext,
    ): RequirementDetail = tool("get_requirement") {
        val p = read.project(project)
        audit(context, "get_requirement", p.key, mapOf("key" to key, "version" to version))
        val wanted = key.trim().uppercase()
        if (wanted.startsWith("BL-")) {
            val b = read.baseline().firstOrNull { it.key == wanted } ?: throw ValidationException("key", "$key is not in the baseline")
            val excluded = read.notRelevantBaseline(p)
            return@tool RequirementDetail(
                project = p.key, version = CURRENT_BASELINE, key = b.key, type = baselineType(b), title = b.title,
                priority = null, tags = emptyList(), bodyMarkdown = b.bodyMarkdown, linksTo = emptyList(), linkedFrom = emptyList(),
                externalLinks = emptyList(), url = url("/baseline/${b.key}"),
                relevance = if (b.key in excluded) "Not relevant for ${p.key}" + (excluded[b.key]?.let { ": $it" } ?: "") else null,
            )
        }
        val resolved = read.document(p, version)
        val element = resolved.document.element(wanted)
            ?: throw ValidationException("key", "$key is not part of ${p.key} ${resolved.label}")
        val incoming = resolved.document.incomingLinks()[element.key].orEmpty()
        RequirementDetail(
            project = p.key, version = resolved.label, key = element.key, type = element.type.label, title = element.title,
            priority = element.priority?.label, tags = element.tags, bodyMarkdown = element.body,
            linksTo = element.links.map { TraceLinkOut(it.kind.label, it.toKey) },
            linkedFrom = incoming.map { TraceLinkOut(it.first.kind.inverseLabel, it.second) },
            externalLinks = read.links(p).filter { it.elementKey == element.key },
            url = resolved.version?.let { url("/p/${p.key}/v/${it.label.removePrefix("v")}#${element.key}") } ?: url("/p/${p.key}/e/${element.key}"),
        )
    }

    @McpTool(
        name = "get_traceability",
        description = "Traceability graph of a project (BR → SR → FR/NFR → scenarios, risks, dependencies, roles, " +
            "and baseline NFRs it links to) with gaps: functional requirements without a scenario and broken links; " +
            "also which current verification specs cover each requirement.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getTraceability(
        @McpToolParam(description = "Project key") project: String,
        @McpToolParam(description = "Version: omit for latest approved, \"2\", \"3-rc1\" or \"draft\"", required = false) version: String?,
        context: McpSyncRequestContext,
    ): Traceability = tool("get_traceability") {
        val p = read.project(project)
        audit(context, "get_traceability", p.key, mapOf("version" to version))
        val doc = read.document(p, version).let { it.document to it.label }
        val (document, label) = doc
        val targets = document.elements.flatMap { e -> e.links.map { it.toKey } }.toSet()
        val baseline = read.baseline()
        val coverage = coverage(p, document)
        Traceability(
            project = p.key,
            version = label,
            nodes = document.elements.map { TraceNode(it.key, it.type.label, it.title) } + document.roles.map { TraceNode(it.key, "Role", it.name) } +
                baseline.filter { it.key in targets }.map { TraceNode(it.key, baselineType(it), it.title) },
            edges = document.elements.flatMap { e -> e.links.map { TraceEdge(e.key, it.kind.label, it.toKey) } },
            functionalWithoutScenario = document.functionalWithoutScenario().map { it.key },
            brokenLinks = document.brokenLinks(baseline.map { it.key }.toSet()).map { TraceEdge(it.first, it.second.kind.label, it.second.toKey) },
            verifiedBy = coverage.requirements.flatMap { r ->
                coverage.verifiers(r.key).map { TraceVerification(r.key, it.specKey, it.specTitle) }
            },
            unverifiedRequirements = coverage.unverified.map { it.key },
        )
    }

    @McpTool(
        name = "list_verification_specs",
        description = "Verification specs of a project (the test scenarios): SpecTest documents (rules, examples, probes) that cover its requirements, " +
            "with problems and requirements changed since the spec was confirmed. They always refer to the working copy and are not versioned.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun listVerificationSpecs(@McpToolParam(description = "Project key") project: String, context: McpSyncRequestContext): List<VerificationSpecSummary> =
        tool("list_verification_specs") {
            val p = read.project(project)
            audit(context, "list_verification_specs", p.key, emptyMap())
            val document = read.document(p, "draft").document
            read.verificationSpecs(p).map { spec ->
                val (analysis, covered, changes) = VerificationLinks.inspect(spec.source, spec.confirmedRequirements, document)
                val parsed = analysis.document
                VerificationSpecSummary(
                    spec.key, spec.title, parsed?.rules?.size, parsed?.examples?.size, parsed?.probes?.size, covered.map { it.key },
                    analysis.errors.size, changes.map { it.key }, spec.updatedAt, url("/p/${p.key}/verification/${spec.key}"),
                )
            }
        }

    @McpTool(
        name = "get_verification_spec",
        description = "One verification spec as SpecTest ${SpecTest.LANGUAGE_VERSION} text and split into rules, examples (given, when, " +
            "expect, or a cases table with one test case per row) and probes, ready to implement as tests. Lines marked natural are " +
            "plain language to interpret. Also the covered requirements' current text, problems, and requirements changed since " +
            "the spec was confirmed (earlier title and a diff of the description).",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getVerificationSpec(
        @McpToolParam(description = "Project key") project: String,
        @McpToolParam(description = "Spec key, e.g. VS-01") key: String,
        context: McpSyncRequestContext,
    ): VerificationSpecDetail = tool("get_verification_spec") {
        val p = read.project(project)
        audit(context, "get_verification_spec", p.key, mapOf("key" to key))
        val spec = read.verificationSpecs(p).firstOrNull { it.key.equals(key.trim(), ignoreCase = true) }
            ?: throw ValidationException("key", "$key is not a verification spec of ${p.key}")
        val (analysis, covered, changes) = VerificationLinks.inspect(spec.source, spec.confirmedRequirements, read.document(p, "draft").document)
        VerificationSpecDetail(
            project = p.key,
            key = spec.key,
            title = spec.title,
            language = "SpecTest ${SpecTest.LANGUAGE_VERSION}",
            source = spec.source,
            problems = analysis.problems.map { SpecProblem(it.line, it.column, it.rule, it.severity.name.lowercase(), it.message) },
            covers = covered.map { it.key },
            requirements = covered.map { CoveredRequirementOut(it.key, it.type.name, it.title, it.body) },
            changedRequirements = changes.map { c ->
                RequirementChangeOut(c.key, c.current.title, c.confirmed?.title, unified(c.key, c.confirmed?.body, c.current.body))
            },
            structure = analysis.document?.let(McpSpecView::of),
            url = url("/p/${p.key}/verification/${spec.key}"),
        )
    }

    @McpTool(
        name = "get_path_to_production",
        description = "The project's path to production: a planning map of phases, teams and steps with work and wait days, " +
            "current and target lead time, what changes per step, and a schedule per step (start, work start and end day, current " +
            "and target) for a Gantt chart or a tracker. Estimates for planning, not requirements; not part of the PRD. " +
            "Parallel steps start together and count once per group, with the group's longest step.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getPathToProduction(@McpToolParam(description = "Project key") project: String, context: McpSyncRequestContext): PathToProduction =
        tool("get_path_to_production") {
            val p = read.project(project)
            audit(context, "get_path_to_production", p.key, emptyMap())
            val plan = read.pathPlan(p) ?: throw ValidationException("project", "${p.key} has no path to production map yet")
            val approved = read.versions(p).filter { it.status == "APPROVED" }.mapNotNull { it.versionNo }.maxOrNull()
            fun totals(t: PathTotals) = PathTotalsOut(t.lead, t.work, t.wait, t.efficiency, t.automated, t.mainSteps)
            val current = plan.schedule(Estimate.CURRENT)
            val target = plan.schedule(Estimate.TARGET)
            fun timing(t: StepTiming) = PathScheduleOut(t.start, t.workStart, t.end)
            PathToProduction(
                project = p.key,
                basedOnVersion = plan.map.versionNo,
                newerApprovedVersion = approved?.takeIf { it > (plan.map.versionNo ?: 0) },
                phases = plan.columns.map { PathPhaseOut(it.name, it.note) },
                teams = plan.lanes.map { PathPhaseOut(it.name, it.description) },
                current = totals(plan.current),
                target = totals(plan.target),
                steps = plan.steps.map { s ->
                    PathStepOut(
                        s.step.id, s.number, s.step.title, plan.columns.firstOrNull { it.id == s.step.columnId }?.name, plan.lane(s.step.laneId)?.name,
                        s.step.automated, s.step.workDays, s.step.waitDays, s.step.waitReason, s.step.environment, s.step.bottleneck, s.partOf,
                        s.step.targetWorkDays, s.step.targetWaitDays, s.delta, s.step.targetChange,
                        timing(current.getValue(s.step.id)), timing(target.getValue(s.step.id)),
                    )
                },
                note = "Days are estimates. Lead time sums each group of parallel steps once, with its longest step (work + wait).",
                url = url("/p/${p.key}/path"),
            )
        }

    @McpTool(
        name = "list_versions",
        description = "Version history of a project: approved versions (immutable) and review candidates with their decisions.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun listVersions(@McpToolParam(description = "Project key") project: String, context: McpSyncRequestContext): List<VersionSummary> = tool("list_versions") {
        val p = read.project(project)
        audit(context, "list_versions", p.key, emptyMap())
        summaries(p, read.versions(p))
    }

    @McpTool(
        name = "diff_versions",
        description = "What changed between two versions of a project (or a version and the working copy), as unified diffs per element.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun diffVersions(
        @McpToolParam(description = "Project key") project: String,
        @McpToolParam(description = "From version, e.g. \"1\"; omit for the version before `to`", required = false) from: String?,
        @McpToolParam(description = "To version, e.g. \"2\" or \"draft\"; omit for the latest approved version", required = false) to: String?,
        context: McpSyncRequestContext,
    ): VersionDiff = tool("diff_versions") {
        val p = read.project(project)
        audit(context, "diff_versions", p.key, mapOf("from" to from, "to" to to))
        val after = read.document(p, to)
        val before = from?.let { read.document(p, it) }
            ?: after.version?.basedOnVersion?.let { read.document(p, it.toString()) }
            ?: p.latestApprovedVersion?.takeIf { after.version == null }?.let { read.document(p, it.toString()) }
        val diff = ProjectDiff(before?.document, after.document)
        VersionDiff(
            project = p.key,
            from = before?.label ?: "(nothing)",
            to = after.label,
            summary = diff.changes.summary,
            basicInformationDiff = if (diff.changes.basicInfoChanged) {
                unified(
                    "basic-information",
                    before?.document?.basicInfo,
                    after.document.basicInfo,
                )
            } else {
                null
            },
            solutionDesignDiff = if (diff.changes.solutionDesignChanged) {
                unified("solution-design", before?.document?.solutionDesign, after.document.solutionDesign)
            } else {
                null
            },
            changes = diff.items.map { item ->
                ItemChange(
                    item.key,
                    item.typeLabel,
                    item.title,
                    item.kind.label.lowercase(),
                    item.properties,
                    if (item.kind == ChangeKind.UNCHANGED) "" else unified(item.key, item.oldBody, item.newBody),
                )
            },
        )
    }

    @McpTool(
        name = "get_review_status",
        description = "Review state of a project: open review round and reviewer decisions, open suggestions to resolve, recent rounds.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getReviewStatus(@McpToolParam(description = "Project key") project: String, context: McpSyncRequestContext): ReviewStatus = tool("get_review_status") {
        val p = read.project(project)
        audit(context, "get_review_status", p.key, emptyMap())
        val versions = read.versions(p)
        val open = versions.firstOrNull { it.status == "IN_REVIEW" }
        val labels = versions.associate { it.id to it.label }
        val closed = versions.filter { it.status != "IN_REVIEW" }.map { it.id }
        ReviewStatus(
            project = p.key,
            state = when {
                open != null -> "in review (${open.label})"
                p.latestApprovedVersion != null -> "draft after v${p.latestApprovedVersion}"
                else -> "draft"
            },
            openReview = open?.label,
            reviewers = open?.let { v -> read.decisions(listOf(v.id)).map { ReviewerDecision(it.reviewer, it.decision.lowercase(), it.comment) } }.orEmpty(),
            openSuggestions = read.suggestions(closed).filter { it.status == "OPEN" }.map {
                SuggestionOut(labels[it.versionId].orEmpty(), target(it.elementKey), it.author, it.status.lowercase(), it.comment, it.proposedMd)
            },
            lastRounds = summaries(p, versions.take(5)),
        )
    }

    @McpTool(
        name = "get_external_links",
        description = "External references of a project (JIRA epics, ADO features, documents) for the project, specific versions or single elements.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun getExternalLinks(@McpToolParam(description = "Project key") project: String, context: McpSyncRequestContext): List<LinkRow> =
        tool("get_external_links") {
            val p = read.project(project)
            audit(context, "get_external_links", p.key, emptyMap())
            read.links(p)
        }

    @McpTool(
        name = "list_roles",
        description = "Roles (groups of users) shared across projects, with their general description and the projects using them.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun listRoles(
        @McpToolParam(description = "Optional text to match in role name or description", required = false) query: String?,
        context: McpSyncRequestContext,
    ): List<RoleRow> = tool("list_roles") {
        audit(context, "list_roles", null, mapOf("query" to query))
        val needle = query?.trim()?.lowercase().orEmpty()
        read.roles().filter { needle.isEmpty() || it.name.lowercase().contains(needle) || it.description.orEmpty().lowercase().contains(needle) }
    }

    @McpTool(
        name = "list_baseline_requirements",
        description = "The non-functional requirements baseline: global requirements (keys BL-…) by category, e.g. performance, " +
            "availability, security, usability. Every project inherits them; they are maintained by architects and not versioned with projects.",
        annotations = McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true),
    )
    fun listBaselineRequirements(
        @McpToolParam(
            description = "Optional category: PERFORMANCE, AVAILABILITY, RELIABILITY, SCALABILITY, SECURITY, USABILITY, " +
                "ACCESSIBILITY, MAINTAINABILITY, COMPLIANCE or OTHER",
            required = false,
        ) category: String?,
        @McpToolParam(description = "Optional text to match in key, title or description", required = false) query: String?,
        context: McpSyncRequestContext,
    ): List<BaselineRow> = tool("list_baseline_requirements") {
        audit(context, "list_baseline_requirements", null, mapOf("category" to category, "query" to query))
        val wantedCategory = category?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let {
            runCatching { BaselineCategory.valueOf(it) }
                .getOrElse { throw ValidationException("category", "Unknown category $category. Use one of ${BaselineCategory.entries.joinToString()}") }
        }
        val needle = query?.trim()?.lowercase().orEmpty()
        read.baseline().filter { b ->
            (wantedCategory == null || b.category == wantedCategory.label) &&
                (needle.isEmpty() || listOf(b.key, b.title, b.bodyMarkdown.orEmpty()).any { it.lowercase().contains(needle) })
        }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Runs one tool call. Expected problems (unknown project or element, bad arguments) are the agent's
     * to fix and logged at DEBUG; anything else is a defect and logged at ERROR. The agent gets the
     * message either way.
     */
    private fun <T> tool(name: String, block: () -> T): T {
        val started = System.nanoTime()
        try {
            return block().also { logger.debug { "MCP tool $name finished in ${(System.nanoTime() - started) / 1_000_000} ms" } }
        } catch (e: NotFoundException) {
            logger.debug { "MCP tool $name rejected: ${e.message}" }
            throw e
        } catch (e: ValidationException) {
            logger.debug { "MCP tool $name rejected: ${e.message}" }
            throw e
        } catch (e: AccessDeniedException) {
            logger.info { "MCP tool $name denied: ${e.message}" }
            throw e
        } catch (e: Exception) {
            logger.error(e) { "MCP tool $name failed" }
            throw e
        }
    }

    private fun audit(context: McpSyncRequestContext, tool: String, projectKey: String?, args: Map<String, Any?>) {
        val user = SecurityContextHolder.getContext().authentication?.principal as? McpPrincipal
            ?: throw AccessDeniedException("Not authenticated")
        val client = runCatching { context.clientInfo()?.name() }.getOrNull()
        val key = projectKey?.trim()?.uppercase()
        logger.info { "MCP tool call tool=$tool project=${key ?: "-"} client=${client ?: "-"} token=${user.tokenId ?: "jwt"}" }
        log.record(user, client, tool, key, args)
    }

    private fun summaries(p: ProjectRow, versions: List<VersionRow>): List<VersionSummary> {
        val decisions = read.decisions(versions.map { it.id }).groupBy { it.versionId }
        return versions.map { v ->
            VersionSummary(
                v.label, v.status.lowercase().replace('_', ' '), v.basedOnVersion?.let { "v$it" }, v.submittedBy, v.submittedAt, v.closedAt,
                v.contentHash,
                decisions[v.id].orEmpty().map {
                    "${it.reviewer}: ${it.decision.lowercase()}"
                },
                url("/p/${p.key}/v/${v.label.removePrefix("v")}"),
            )
        }
    }

    private fun hit(project: String, version: String, e: DocElement, needle: String): RequirementHit =
        RequirementHit(project, version, e.key, e.type.label, e.title, e.priority?.label, e.tags, excerpt(e.body, needle))

    private fun excerpt(markdown: String?, needle: String): String {
        val body = markdown.orEmpty().replace(Regex("\\s+"), " ").trim()
        val at = if (needle.isEmpty()) 0 else body.lowercase().indexOf(needle).coerceAtLeast(0)
        return body.substring((at - 60).coerceAtLeast(0), (at + 180).coerceAtMost(body.length))
    }

    /** Current verification specs against the requirements of [document] (any version). */
    private fun coverage(p: ProjectRow, document: ProjectDocument): VerificationCoverage = VerificationCoverage(
        document.elements.filter { it.type in VerificationLinks.REQUIREMENT_TYPES },
        read.verificationSpecs(p).map { spec ->
            val (analysis, covered, changes) = VerificationLinks.inspect(spec.source, spec.confirmedRequirements, document)
            CoverageColumn(spec.key, spec.title, covered.map { it.key }.toSet(), analysis.errors.size, changes.map { it.key }.toSet())
        },
    )

    private fun baselineType(b: BaselineRow) = "Baseline non-functional requirement · ${b.category}"

    private fun unified(name: String, before: String?, after: String?): String {
        val old = before.orEmpty().lines()
        val new = after.orEmpty().lines()
        return UnifiedDiffUtils.generateUnifiedDiff("a/$name", "b/$name", old, DiffUtils.diff(old, new), 2).joinToString("\n")
    }

    private fun target(key: String) = Suggestion.targetLabel(key)

    private fun url(path: String) = properties.baseUrl.trimEnd('/') + path

    companion object {
        /** Project and version reported for baseline requirements, which belong to no single project or version. */
        private const val BASELINE = "baseline"
        private const val CURRENT_BASELINE = "current baseline"
    }
}
