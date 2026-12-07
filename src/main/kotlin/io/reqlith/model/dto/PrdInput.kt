package io.reqlith.model.dto

/** [verification]: the verification appendix, for working-copy exports only (specs are not versioned). */
data class ExportOptions(
    val traceabilityMatrix: Boolean = true,
    val approvalRecord: Boolean = true,
    val reviewComments: Boolean = false,
    val verification: Boolean = false,
) {
    /** Stable cache key component. */
    val key: String get() = "t${traceabilityMatrix.bit()}a${approvalRecord.bit()}c${reviewComments.bit()}" + if (verification) "v1" else ""

    private fun Boolean.bit() = if (this) 1 else 0
}

/** One row of the version and approval record. */
data class ApprovalRow(val version: String, val status: String, val submitted: String, val decisions: String)

/** One review comment or suggestion for the optional appendix. */
data class ReviewNote(val version: String, val target: String, val author: String, val text: String)

/** A baseline non-functional requirement as printed in the PRD; [notRelevant] when the project marked it so, with an optional [reason]. */
data class BaselineItem(
    val key: String,
    val category: String,
    val title: String,
    val body: String?,
    val notRelevant: Boolean = false,
    val reason: String? = null,
)

data class PrdInput(
    val document: ProjectDocument,
    /** "v2", "v3-rc1" or "DRAFT". */
    val versionLabel: String,
    val status: String,
    val date: String,
    val contentHash: String?,
    val approvals: List<ApprovalRow>,
    val notes: List<ReviewNote>,
    /** The current global baseline and which items the project marked as not relevant; neither is versioned with the project. */
    val baseline: List<BaselineItem> = emptyList(),
    /** Verification coverage and specs; only for the working copy. */
    val verification: VerificationAppendix? = null,
)

/** A requirement with the sections that verify it ("VS-01 example Title (via rule)"); none means not verified. */
data class VerifiedRequirement(val key: String, val title: String, val verifiers: List<String>)

data class VerificationSpecText(val key: String, val title: String, val source: String, val problems: Int, val changedRequirements: List<String>)

data class VerificationAppendix(val requirements: List<VerifiedRequirement>, val specs: List<VerificationSpecText>)
