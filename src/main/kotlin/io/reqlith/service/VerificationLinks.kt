package io.reqlith.service

import io.reqlith.model.dto.DiffLine
import io.reqlith.model.dto.DocElement
import io.reqlith.model.dto.ProjectDocument
import io.reqlith.model.entity.ElementType
import io.reqlith.model.entity.VerificationSpec
import io.reqlith.spectest.Analysis
import io.reqlith.spectest.CheckRules
import io.reqlith.spectest.ExampleSection
import io.reqlith.spectest.ProbeSection
import io.reqlith.spectest.Problem
import io.reqlith.spectest.RuleSection
import io.reqlith.spectest.Section
import io.reqlith.spectest.SpecDocument
import io.reqlith.spectest.SpecTest
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.readValue
import java.security.MessageDigest

/*
 * How verification specs relate to the project's requirements, always the working copy: which keys in `covers`
 * are valid, what a spec was confirmed against, what changed since, and which requirements are verified.
 */

/** The content of a requirement when a spec was saved with it or a change was dismissed. */
data class ConfirmedRequirement(val key: String, val hash: String, val title: String, val body: String?) {
    companion object {
        fun of(element: DocElement) = ConfirmedRequirement(element.key, contentHash(element), element.title, element.body)

        fun contentHash(element: DocElement): String = MessageDigest.getInstance("SHA-256")
            .digest((element.title + "\u0000" + element.body.orEmpty()).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

/** A covered requirement whose title or description changed since the spec was confirmed against it. */
data class RequirementChange(val current: DocElement, val confirmed: ConfirmedRequirement?) {
    val key: String get() = current.key

    /** Confirmed before; null when the requirement did not exist yet when the spec was saved. */
    val titleChanged: Boolean get() = confirmed != null && confirmed.title != current.title

    val bodyLines: List<DiffLine?> get() = TextDiff.withContext(TextDiff.lines(confirmed?.body, current.body))
}

/** A verification spec with its analysis against the working copy: problems, covered requirements, changes. */
data class VerificationRow(val spec: VerificationSpec, val analysis: Analysis, val covered: List<DocElement>, val changes: List<RequirementChange>) {
    val document: SpecDocument? get() = analysis.document

    /** "3 rules · 1 example · 0 probes", or null while the text has syntax errors. */
    val sections: String? get() = document?.let { d ->
        listOf(d.rules.size to "rule", d.examples.size to "example", d.probes.size to "probe")
            .joinToString(" · ") { (count, kind) -> "$count $kind" + if (count == 1) "" else "s" }
    }

    val needsAttention: Boolean get() = analysis.errors.isNotEmpty() || changes.isNotEmpty()
}

object VerificationLinks {
    /** Elements a spec may cover: the project's requirements. Scenarios, risks etc. are not verified this way. */
    val REQUIREMENT_TYPES = setOf(ElementType.BR, ElementType.SR, ElementType.FR, ElementType.NFR)

    /** SpecTest analysis plus the project rule: requirement keys in `covers` name requirements of this project. */
    fun analyze(analysis: Analysis, project: ProjectDocument): Analysis {
        val document = analysis.document ?: return analysis
        val linkProblems = document.covers.filter { it.isRequirement }.mapNotNull { ref ->
            val element = project.element(ref.text)
            when {
                ref.text.startsWith("BL-") -> "Baseline requirements cannot be covered yet: cover the project's own requirements"

                element == null -> "${ref.text} is not a requirement of this project"

                element.type !in REQUIREMENT_TYPES ->
                    "${ref.text} is ${article(element.type.label)} ${element.type.label.lowercase()}: cover business, stakeholder or solution requirements"

                else -> null
            }?.let { Problem(ref.at, it, PROJECT_RULE) }
        }
        return Analysis(document, (analysis.problems + linkProblems).sortedWith(compareBy({ it.line }, { it.column })))
    }

    private val json = jacksonMapperBuilder().build()

    /** Analysis, covered requirements and their changes for a spec's [source] and stored confirmations (JSON). */
    fun inspect(source: String, confirmedJson: String?, project: ProjectDocument): Triple<Analysis, List<DocElement>, List<RequirementChange>> {
        val analysis = analyze(SpecTest.analyze(source), project)
        val covered = coveredRequirements(analysis.document, project)
        return Triple(analysis, covered, changes(readConfirmed(confirmedJson), covered))
    }

    fun readConfirmed(confirmedJson: String?): Map<String, ConfirmedRequirement> =
        confirmedJson?.let { json.readValue<List<ConfirmedRequirement>>(it) }.orEmpty().associateBy { it.key }

    fun writeConfirmed(confirmed: Map<String, ConfirmedRequirement>): String = json.writeValueAsString(confirmed.values.sortedBy { it.key })

    /** Requirement keys a spec covers that are requirements of the project, in order of first mention. */
    fun coveredRequirements(document: SpecDocument?, project: ProjectDocument): List<DocElement> = document?.covers.orEmpty()
        .filter { it.isRequirement }.map { it.text }.distinct()
        .mapNotNull { project.element(it) }.filter { it.type in REQUIREMENT_TYPES }

    /**
     * Confirmations after a save: requirements newly covered are recorded as they are now, those still covered keep
     * what they were confirmed against (so a change stays visible until dismissed), uncovered ones are dropped.
     */
    fun afterSave(confirmed: Map<String, ConfirmedRequirement>, covered: List<DocElement>): Map<String, ConfirmedRequirement> =
        covered.associate { it.key to (confirmed[it.key] ?: ConfirmedRequirement.of(it)) }

    fun changes(confirmed: Map<String, ConfirmedRequirement>, covered: List<DocElement>): List<RequirementChange> = covered.mapNotNull { element ->
        val before = confirmed[element.key]
        if (before != null && before.hash == ConfirmedRequirement.contentHash(element)) null else RequirementChange(element, before)
    }

    private fun article(label: String) = if (label.first().lowercaseChar() in "aeiou") "an" else "a"

    /** Shown as the rule of project-level problems (keys in `covers`). */
    const val PROJECT_RULE = "Project"
}

/**
 * A spec as a column of the coverage matrix: the requirements it covers, whether it has errors, and the covered
 * requirements changed since it was confirmed against them.
 */
data class CoverageColumn(val specKey: String, val specTitle: String, val covers: Set<String>, val errors: Int, val changed: Set<String>) {
    val hasProblems: Boolean get() = errors > 0

    companion object {
        fun of(row: VerificationRow) = CoverageColumn(
            row.spec.key,
            row.spec.title,
            row.covered.map { it.key }.toSet(),
            row.analysis.errors.size,
            row.changes.map { it.key }.toSet(),
        )
    }
}

/** How a spec covers a requirement: [label] explains the cell. */
enum class CoverageState(val label: String) {
    COVERED("covered by this spec"),
    CHANGED("covered; the requirement changed since the spec was confirmed"),
    PROBLEMS("covered, but the spec has problems"),
}

/**
 * Which specs verify which requirements. A spec verifies the requirements listed on its spec line; specs with
 * syntax errors verify nothing until they are fixed (their text cannot be read).
 */
class VerificationCoverage(val requirements: List<DocElement>, val columns: List<CoverageColumn>) {
    fun cell(requirementKey: String, column: Int): CoverageState? {
        val spec = columns[column]
        return when {
            requirementKey !in spec.covers -> null
            spec.hasProblems -> CoverageState.PROBLEMS
            requirementKey in spec.changed -> CoverageState.CHANGED
            else -> CoverageState.COVERED
        }
    }

    /** Specs that cover the requirement. */
    fun verifiers(requirementKey: String): List<CoverageColumn> = columns.filter { requirementKey in it.covers }

    /** Requirements no spec covers. */
    val unverified: List<DocElement> get() = requirements.filter { verifiers(it.key).isEmpty() }
}
