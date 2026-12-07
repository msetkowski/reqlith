package io.reqlith.model.dto

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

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
    /** Current verification specs that cover requirements of this version. */
    val verifiedBy: List<TraceVerification> = emptyList(),
    /** Business, stakeholder and solution requirements no section verifies. */
    val unverifiedRequirements: List<String> = emptyList(),
)

/** A verification spec that covers [requirement] (listed on its spec line). */
data class TraceVerification(val requirement: String, val spec: String, val title: String)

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
    /** The covered requirements as they read now, so tests can be written against their wording. */
    val requirements: List<CoveredRequirementOut>,
    val changedRequirements: List<RequirementChangeOut>,
    /** The spec split into its parts, one line of canonical SpecTest per entry; null while the spec has syntax errors. */
    val structure: SpecStructureOut?,
    val url: String,
)

data class CoveredRequirementOut(val key: String, val type: String, val title: String, val description: String?)

/** A line of a spec; [natural] is true for plain language (no formal SpecTest), which a test has to interpret. */
data class SpecLineOut(val text: String, val natural: Boolean)

data class SpecStructureOut(val intent: List<String>, val rules: List<SpecRuleOut>, val examples: List<SpecExampleOut>, val probes: List<SpecProbeOut>)

data class SpecRuleOut(val name: String, val covers: List<String>, val statements: List<SpecLineOut>)

data class SpecExampleOut(
    val name: String,
    val covers: List<String>,
    val given: List<SpecLineOut>,
    val actions: List<String>,
    val expect: List<SpecLineOut>,
    /** Data-driven example: one test case per row, with the given, actions and the row's values. */
    val cases: SpecCasesOut?,
)

/** A cases table; a column has a [SpecColumnOut.path] when it is formal, or only a title in plain language. */
data class SpecCasesOut(val inputs: List<SpecColumnOut>, val outputs: List<SpecColumnOut>, val rows: List<SpecCaseRowOut>)

data class SpecColumnOut(val title: String, val path: String?)

/** Cell values as SpecTest literals; "*" is any value. */
data class SpecCaseRowOut(val inputs: List<String>, val outputs: List<String>, val comment: String?)

data class SpecProbeOut(
    val name: String,
    val covers: List<String>,
    val given: List<SpecLineOut>,
    val actions: List<String>,
    val vary: List<String>,
    val checks: List<String>,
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

/** Lead time and its parts in days for one estimate; efficiency is work ÷ lead time in percent. */
data class PathTotalsOut(
    val leadTimeDays: BigDecimal,
    val workDays: BigDecimal,
    val waitDays: BigDecimal,
    val flowEfficiencyPercent: Int?,
    val automatedMainSteps: Int,
    val mainSteps: Int,
)

/** Days from the start of the path: waiting from startDay, working from workStartDay until endDay. */
data class PathScheduleOut(val startDay: BigDecimal, val workStartDay: BigDecimal, val endDay: BigDecimal)

data class PathStepOut(
    /** Stable id of the step, e.g. to match rows of a tracker across exports. */
    val id: UUID,
    val number: String,
    val title: String,
    val phase: String?,
    val team: String?,
    val automated: Boolean,
    val workDays: BigDecimal,
    val waitDays: BigDecimal,
    val waitReason: String?,
    val environment: String?,
    val bottleneck: Boolean,
    /** Number of the main step this one runs parallel to. */
    val parallelWith: String?,
    /** Null: stays as today. */
    val targetWorkDays: BigDecimal?,
    val targetWaitDays: BigDecimal?,
    val targetDeltaDays: BigDecimal,
    val whatChanges: String?,
    val currentSchedule: PathScheduleOut,
    val targetSchedule: PathScheduleOut,
)

data class PathPhaseOut(val name: String, val note: String?)

data class PathToProduction(
    val project: String,
    /** Approved version of the requirements the path is based on; null when none is linked yet. */
    val basedOnVersion: Int?,
    val newerApprovedVersion: Int?,
    val phases: List<PathPhaseOut>,
    val teams: List<PathPhaseOut>,
    val current: PathTotalsOut,
    val target: PathTotalsOut,
    val steps: List<PathStepOut>,
    val note: String,
    val url: String,
)
