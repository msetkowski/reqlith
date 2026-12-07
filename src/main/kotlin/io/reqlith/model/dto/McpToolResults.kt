package io.reqlith.model.dto

import java.time.Instant

// ------------------------------------------------------------------ tool results

data class ProjectSummary(
    val key: String,
    val title: String,
    val summary: String?,
    val workspace: String,
    val state: String,
    val latestApprovedVersion: String?,
    val owners: List<String>,
    val tags: List<String>,
    val domains: List<String>,
    val url: String,
    val updatedAt: Instant,
)

data class RequirementHit(
    val project: String,
    val version: String,
    val key: String,
    val type: String,
    val title: String,
    val priority: String?,
    val tags: List<String>,
    val excerpt: String,
)

data class TraceLinkOut(val kind: String, val target: String)

data class RequirementDetail(
    val project: String,
    val version: String,
    val key: String,
    val type: String,
    val title: String,
    val priority: String?,
    val tags: List<String>,
    val bodyMarkdown: String?,
    val linksTo: List<TraceLinkOut>,
    val linkedFrom: List<TraceLinkOut>,
    val externalLinks: List<LinkRow>,
    val url: String,
    /** Only for baseline requirements the project marked as not relevant: "Not relevant for PRJ-…", with the reason if given. */
    val relevance: String? = null,
)

data class TraceNode(val key: String, val type: String, val title: String)

data class TraceEdge(val from: String, val kind: String, val to: String)

data class Traceability(
    val project: String,
    val version: String,
    val nodes: List<TraceNode>,
    val edges: List<TraceEdge>,
    val functionalWithoutScenario: List<String>,
    val brokenLinks: List<TraceEdge>,
    /** Sections of the current verification specs that verify requirements of this version. */
    val verifiedBy: List<TraceVerification> = emptyList(),
    /** Business, stakeholder and solution requirements no section verifies. */
    val unverifiedRequirements: List<String> = emptyList(),
)

/** [via]: the rule through which the section reaches the requirement, or null when `covers` names it directly. */
data class TraceVerification(val requirement: String, val spec: String, val kind: String, val section: String, val via: String?)

data class VerificationSpecSummary(
    val key: String,
    val title: String,
    val rules: Int?,
    val examples: Int?,
    val probes: Int?,
    val covers: List<String>,
    val problems: Int,
    /** Covered requirements changed since the spec was confirmed against them. */
    val changedRequirements: List<String>,
    val updatedAt: Instant,
    val url: String,
)

data class SpecProblem(val line: Int, val column: Int, val rule: String?, val severity: String, val message: String)

/** A covered requirement changed since the spec was confirmed: earlier title (null if never confirmed) and a unified diff. */
data class RequirementChangeOut(val key: String, val title: String, val titleBefore: String?, val descriptionDiff: String)

data class VerificationSpecDetail(
    val project: String,
    val key: String,
    val title: String,
    val language: String,
    /** The SpecTest document as stored. */
    val source: String,
    val problems: List<SpecProblem>,
    val covers: List<String>,
    val changedRequirements: List<RequirementChangeOut>,
    val url: String,
)

data class VersionSummary(
    val version: String,
    val status: String,
    val basedOn: String?,
    val submittedBy: String,
    val submittedAt: Instant,
    val closedAt: Instant?,
    val contentHash: String,
    val decisions: List<String>,
    val url: String,
)

data class ItemChange(val key: String, val type: String, val title: String, val change: String, val properties: List<String>, val unifiedDiff: String)

data class VersionDiff(
    val project: String,
    val from: String,
    val to: String,
    val summary: String,
    val basicInformationDiff: String?,
    val solutionDesignDiff: String?,
    val changes: List<ItemChange>,
)

data class ReviewerDecision(val reviewer: String, val decision: String, val comment: String?)

data class SuggestionOut(val round: String, val target: String, val author: String, val status: String, val comment: String?, val proposedMarkdown: String?)

data class ReviewStatus(
    val project: String,
    val state: String,
    val openReview: String?,
    val reviewers: List<ReviewerDecision>,
    val openSuggestions: List<SuggestionOut>,
    val lastRounds: List<VersionSummary>,
)
