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
        val linkProblems = document.sections.flatMap { it.covers }.filter { it.isRequirement }.mapNotNull { ref ->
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
    fun coveredRequirements(document: SpecDocument?, project: ProjectDocument): List<DocElement> = document?.sections.orEmpty()
        .flatMap { it.covers }.filter { it.isRequirement }.map { it.text }.distinct()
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

/** A section of a verification spec ([index] within the spec), as a column of the coverage matrix. */
data class CoverageColumn(val specKey: String, val specTitle: String, val index: Int, val section: Section, val rules: Map<String, RuleSection> = emptyMap()) {
    val kind: String get() = section.kind
}

/** How a section reaches a requirement; the matrix draws DIRECT as a full and VIA_RULE as a half circle. */
enum class Reach(val label: String) {
    DIRECT("covers names it directly"),
    VIA_RULE("through a rule it covers or checks"),
}

/** A section that verifies a requirement, and how. */
data class Verifier(val column: CoverageColumn, val reach: Reach)

/**
 * Which sections verify which requirements. Rules verify what they cover; examples and probes verify what they cover
 * directly and, through each rule they cover or check (`check rules`), what that rule covers. Rules applying as
 * invariants after every example (S11) are not counted. Specs with syntax errors verify nothing until fixed.
 */
class VerificationCoverage(val requirements: List<DocElement>, specs: List<Triple<String, String, SpecDocument?>>) {
    val columns: List<CoverageColumn> = specs.flatMap { (key, title, document) ->
        document?.sections.orEmpty().mapIndexed { index, section -> CoverageColumn(key, title, index, section, document!!.rules.associateBy { it.name }) }
    }

    // Declared before [reach], which uses it while the object is constructed.
    private val requirementKeys = requirements.map { it.key }.toSet()

    private val reach: List<Map<String, Reach>> = specs.flatMap { (_, _, document) ->
        document?.sections.orEmpty().map { section -> reached(section, document!!) }
    }

    fun cell(requirementKey: String, column: Int): Reach? = reach[column][requirementKey]

    fun verifiers(requirementKey: String): List<Verifier> = columns.indices.mapNotNull { i -> reach[i][requirementKey]?.let { Verifier(columns[i], it) } }

    /** Requirements no section reaches. */
    val unverified: List<DocElement> get() = requirements.filter { verifiers(it.key).isEmpty() }

    /** Requirements reached only by rules and probes: no concrete example shows them. */
    val withoutExample: List<DocElement>
        get() = requirements.filter { r -> verifiers(r.key).let { v -> v.isNotEmpty() && v.none { it.column.section is ExampleSection } } }

    /** Requirements a column reaches, and how. */
    fun reached(column: Int): List<Pair<DocElement, Reach>> = requirements.mapNotNull { r -> cell(r.key, column)?.let { r to it } }

    /** Columns that reach no requirement. */
    val unlinked: List<CoverageColumn> get() = columns.filterIndexed { i, _ -> requirements.none { cell(it.key, i) != null } }

    /** Unverified requirements, then those without an example. */
    val gaps: List<DocElement> get() = unverified + withoutExample

    /** Column groups for the matrix header: spec key and title with the number of its columns. */
    val groups: List<Triple<String, String, Int>>
        get() = columns.groupBy { it.specKey }.map { (key, cols) -> Triple(key, cols.first().specTitle, cols.size) }

    private fun reached(section: Section, document: SpecDocument): Map<String, Reach> {
        val rules = document.rules.associateBy { it.name }
        fun requirementsOf(rule: RuleSection?) = rule?.covers.orEmpty().filter { it.isRequirement }.map { it.text }
        val direct = section.covers.filter { it.isRequirement }.map { it.text }
        val viaRules = when (section) {
            is RuleSection -> emptyList()

            is ExampleSection -> section.covers.filterNot { it.isRequirement }.flatMap { requirementsOf(rules[it.text]) }

            is ProbeSection -> (
                section.covers.filterNot { it.isRequirement }.map { it.text } +
                    section.checks.filterIsInstance<CheckRules>().flatMap { c -> c.names.map { it.text } }
                ).flatMap { requirementsOf(rules[it]) }
        }
        return (viaRules.map { it to Reach.VIA_RULE } + direct.map { it to Reach.DIRECT })
            .filter { it.first in requirementKeys }
            .toMap() // direct entries come last, so they win
    }
}
