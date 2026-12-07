package io.reqlith.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.reqlith.exception.ConcurrentEditException
import io.reqlith.exception.NotFoundException
import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.ProjectDocument
import io.reqlith.model.entity.Project
import io.reqlith.model.entity.VerificationSpec
import io.reqlith.repository.KeyCounter
import io.reqlith.repository.VerificationSpecRepository
import io.reqlith.spectest.Analysis
import io.reqlith.spectest.Layout
import io.reqlith.spectest.SpecDocument
import io.reqlith.spectest.SpecFormatter
import io.reqlith.spectest.SpecTest
import io.reqlith.spectest.Strings
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** Outcome of a structure-editor save: the saved spec, or problems by form field and for the whole form. */
data class SectionSave(val spec: VerificationSpec?, val fieldErrors: Map<String, List<String>> = emptyMap(), val errors: List<String> = emptyList())

/**
 * Verification specs of a project: SpecTest documents that cover its requirements. Owners and contributors change
 * them in any state, also during review, because they are not part of the project's versions. Specs with errors can
 * be saved, so no work is lost; they just do not verify anything until they are fixed.
 *
 * Specs always refer to the working copy. Each spec remembers what its covered requirements looked like when they
 * were first covered or a change was last dismissed, so later changes to a requirement show until someone dismisses
 * them (after updating the spec, or because the change does not affect it).
 */
@Service
class VerificationService(
    private val specs: VerificationSpecRepository,
    private val documents: ProjectDocumentService,
    private val access: ProjectAccess,
    private val keyCounter: KeyCounter,
    private val clock: Clock,
) {
    private val json = jacksonMapperBuilder().build()

    fun all(project: Project): List<VerificationSpec> = specs.findByProjectIdOrderByCreatedAt(project.id)

    fun count(project: Project): Int = specs.countByProjectId(project.id).toInt()

    fun get(project: Project, key: String): VerificationSpec =
        specs.findByProjectIdAndKey(project.id, key.uppercase()) ?: throw NotFoundException("$key not found in ${project.key}")

    fun canEdit(project: Project, user: CurrentUser): Boolean = access.canEdit(project, user)

    /** SpecTest syntax and S1–S10, plus: requirement keys in `covers` are requirements of the project. */
    fun analyze(source: String, document: ProjectDocument): Analysis = VerificationLinks.analyze(SpecTest.analyze(source), document)

    fun row(spec: VerificationSpec, document: ProjectDocument, source: String = spec.source): VerificationRow {
        val analysis = analyze(source, document)
        val covered = VerificationLinks.coveredRequirements(analysis.document, document)
        return VerificationRow(spec, analysis, covered, VerificationLinks.changes(confirmed(spec), covered))
    }

    fun rows(project: Project, document: ProjectDocument): List<VerificationRow> = all(project).map { row(it, document) }

    fun coverage(rows: List<VerificationRow>, document: ProjectDocument) = VerificationCoverage(
        document.elements.filter { it.type in VerificationLinks.REQUIREMENT_TYPES },
        rows.map { Triple(it.spec.key, it.spec.title, it.document) },
    )

    /** Starts from a small example the author replaces; with [covers], the example covers that requirement. */
    @Transactional
    fun create(user: CurrentUser, project: Project, title: String, covers: String? = null): VerificationSpec {
        access.requireEditor(project, user)
        val name = validTitle(title)
        val document = documents.fromWorkingCopy(project)
        val requirement = covers?.trim()?.uppercase()?.ifEmpty { null }?.let { key ->
            document.element(key)?.takeIf { it.type in VerificationLinks.REQUIREMENT_TYPES }
                ?: throw ValidationException("covers", "$key is not a requirement of ${project.key}")
        }
        val source = template(name, requirement?.key)
        val now = Instant.now(clock)
        val key = "VS-%02d".format(keyCounter.next("VERIFICATION_KEY:${project.id}", "VS"))
        val spec = VerificationSpec(project.id, key, name, source, 0, now, user.userId, now, user.userId)
        record(spec, analyze(source, document), document)
        return specs.save(spec).also { logger.info { "Verification spec created project=${project.key} spec=$key" } }
    }

    /** Saves [source] as written; with [format] it is first brought into canonical layout, which needs a valid parse. */
    @Transactional
    fun update(user: CurrentUser, project: Project, key: String, source: String, rowVersion: Int, format: Boolean = false): VerificationSpec {
        access.requireEditor(project, user)
        val spec = get(project, key)
        if (spec.rowVersion != rowVersion) {
            logger.debug { "Stale form rejected project=${project.key} spec=$key formVersion=$rowVersion currentVersion=${spec.rowVersion}" }
            throw ConcurrentEditException(key)
        }
        var text = source.replace("\r\n", "\n")
        if (text.length >
            MAX_LENGTH
        ) {
            throw ValidationException("source", "Keep a verification spec under ${MAX_LENGTH / 1000}k characters; split it into several specs")
        }
        val document = documents.fromWorkingCopy(project)
        var analysis = analyze(text, document)
        if (format) {
            val parsed = analysis.document ?: throw ValidationException("source", "Fix the syntax errors before formatting")
            text = SpecTest.format(parsed)
            analysis = analyze(text, document)
        }
        spec.source = text
        spec.title = titleOf(analysis, text) ?: spec.title
        record(spec, analysis, document)
        touch(spec, user)
        return specs.save(spec).also { logger.info { "Verification spec saved project=${project.key} spec=$key problems=${it.problemCount}" } }
    }

    /**
     * Dismisses the change of [requirementKey], or of every changed requirement when it is null: the spec is from now
     * on confirmed against the requirement as it is.
     */
    @Transactional
    fun dismiss(user: CurrentUser, project: Project, key: String, requirementKey: String?) {
        access.requireEditor(project, user)
        val spec = get(project, key)
        val document = documents.fromWorkingCopy(project)
        val changes = row(spec, document).changes.filter { requirementKey == null || it.key == requirementKey.uppercase() }
        if (changes.isEmpty()) return
        writeConfirmed(spec, confirmed(spec) + changes.associate { it.key to ConfirmedRequirement.of(it.current) })
        touch(spec, user)
        specs.save(spec)
        logger.info { "Requirement changes dismissed project=${project.key} spec=$key requirements=${changes.joinToString(",") { it.key }}" }
    }

    /**
     * Structure editor: replaces section [index] with the [form]'s text, keeping every other line as written. The
     * result must parse (problems the parser reports come back by field and nothing is saved); the section is then
     * formatted and the spec saved like a text save, with any S1–S10 or requirement problems.
     */
    @Transactional
    fun saveSection(user: CurrentUser, project: Project, key: String, index: Int, form: SectionForm, rowVersion: Int): SectionSave {
        access.requireEditor(project, user)
        val spec = get(project, key)
        val (_, layout) = parsed(spec)
        val range = layout.sections.getOrNull(index) ?: throw NotFoundException("Section ${index + 1} not found in $key")
        form.missing().takeIf { it.isNotEmpty() }?.let { missing -> return SectionSave(null, missing.mapValues { listOf(it.value) }) }
        val lines = form.lines()
        return replaced(user, project, spec, range, lines, rowVersion) { it.sections.getOrNull(index)?.let(SpecFormatter::section) }
    }

    /** Structure editor: the spec line's name and the intent lines. */
    @Transactional
    fun saveHeader(user: CurrentUser, project: Project, key: String, name: String, intent: String, rowVersion: Int): SectionSave {
        access.requireEditor(project, user)
        val spec = get(project, key)
        val (document, layout) = parsed(spec)
        if (name.isBlank()) return SectionSave(null, mapOf("name" to listOf("Title is required")))
        val intentLines = intent.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val lines = buildList {
            add(SectionForm.Line("spec ${Strings.encode(name.trim())}" + document.version?.let { " version $it" }.orEmpty(), "name"))
            if (intentLines.isNotEmpty()) {
                add(SectionForm.Line("", "intent"))
                add(SectionForm.Line("intent:", "intent"))
                intentLines.forEach { add(SectionForm.Line("  $it", "intent")) }
            }
        }
        return replaced(user, project, spec, layout.header, lines, rowVersion) { SpecFormatter.header(it) }
    }

    /** Appends a new rule, example, table example ("cases") or probe with a unique name; returns its index. */
    @Transactional
    fun addSection(user: CurrentUser, project: Project, key: String, kind: String): Int {
        access.requireEditor(project, user)
        val spec = get(project, key)
        val (document, _) = parsed(spec)
        val names = document.sections.map { it.name }.toSet()
        fun unique(base: String) = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in names }
        fun uniqueTitle(base: String) = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in names }
        val text = when (kind) {
            "rule" -> "rule ${unique("new-rule")}:\n  result == 1\n"

            "example" -> "example ${Strings.encode(uniqueTitle("New example"))}:\n  when:\n    describe the action\n  expect:\n    result == 1\n"

            "cases" -> "example ${Strings.encode(uniqueTitle("New table"))}:\n  when:\n    use <input>\n  cases:\n" +
                "    | input || result |\n    | 1     || 1      |\n"

            "probe" -> "probe ${unique("new-probe")}:\n  vary input from 1 to 10\n  check result >= 0\n"

            else -> throw ValidationException("kind", "Unknown section kind $kind")
        }
        update(user, project, key, spec.source.trimEnd('\n') + "\n\n" + text, spec.rowVersion)
        return document.sections.size
    }

    /** Removes section [index] and one blank line around it; a spec keeps at least one section. */
    @Transactional
    fun deleteSection(user: CurrentUser, project: Project, key: String, index: Int, rowVersion: Int) {
        access.requireEditor(project, user)
        val spec = get(project, key)
        val (document, layout) = parsed(spec)
        val range = layout.sections.getOrNull(index) ?: throw NotFoundException("Section ${index + 1} not found in $key")
        if (document.sections.size == 1) throw ValidationException("section", "A spec needs at least one section")
        val lines = lines(spec.source).toMutableList()
        repeat(range.last - range.first + 1) { lines.removeAt(range.first - 1) }
        val at = range.first - 1
        if (at > 0 && lines[at - 1].isBlank() && (at == lines.size || lines[at].isBlank())) lines.removeAt(at - 1)
        update(user, project, key, lines.joinToString("\n") + "\n", rowVersion)
    }

    /** Splices [lines] into [range]; on success formats the new part with [format] and saves. */
    private fun replaced(
        user: CurrentUser,
        project: Project,
        spec: VerificationSpec,
        range: IntRange,
        lines: List<SectionForm.Line>,
        rowVersion: Int,
        format: (SpecDocument) -> String?,
    ): SectionSave {
        if (spec.rowVersion != rowVersion) throw ConcurrentEditException(spec.key)
        val candidate = splice(spec.source, range, lines.map { it.text })
        val analysis = analyze(candidate, documents.fromWorkingCopy(project))
        val parsed = analysis.document
        val formatted = parsed?.let(format)
        if (parsed == null || formatted == null || parsed.sections.size != SpecTest.parse(spec.source).document!!.sections.size) {
            val byField = mutableMapOf<String, MutableList<String>>()
            val general = mutableListOf<String>()
            analysis.errors.forEach { problem ->
                val field = lines.getOrNull(problem.line - range.first)?.field?.takeIf { problem.line in range.first until range.first + lines.size }
                if (field != null) byField.getOrPut(field) { mutableListOf() } += problem.message else general += "Line ${problem.line}: ${problem.message}"
            }
            if (byField.isEmpty() && general.isEmpty()) general += "These fields do not make one section; check the names and values"
            return SectionSave(null, byField, general)
        }
        return SectionSave(update(user, project, spec.key, splice(spec.source, range, formatted.trimEnd('\n').split("\n")), rowVersion))
    }

    private fun parsed(spec: VerificationSpec): Pair<SpecDocument, Layout> {
        val document = SpecTest.parse(spec.source).document
            ?: throw ValidationException("source", "The text has syntax errors: fix them in the text view first")
        return document to SpecTest.layout(spec.source, document)
    }

    private fun lines(source: String) = source.removeSuffix("\n").split("\n")

    private fun splice(source: String, range: IntRange, replacement: List<String>): String {
        val lines = lines(source)
        return (lines.subList(0, range.first - 1) + replacement + lines.subList(range.last, lines.size)).joinToString("\n") + "\n"
    }

    /** Its key stays retired, like element keys. */
    @Transactional
    fun delete(user: CurrentUser, project: Project, key: String) {
        access.requireEditor(project, user)
        specs.delete(get(project, key))
        logger.info { "Verification spec removed project=${project.key} spec=$key" }
    }

    fun confirmed(spec: VerificationSpec): Map<String, ConfirmedRequirement> =
        spec.confirmedRequirements?.let { json.readValue<List<ConfirmedRequirement>>(it) }.orEmpty().associateBy { it.key }

    /** Problem count, and confirmations for newly covered requirements. While the text does not parse, they stay. */
    private fun record(spec: VerificationSpec, analysis: Analysis, document: ProjectDocument) {
        spec.problemCount = analysis.errors.size
        if (analysis.document != null) {
            writeConfirmed(spec, VerificationLinks.afterSave(confirmed(spec), VerificationLinks.coveredRequirements(analysis.document, document)))
        }
    }

    private fun writeConfirmed(spec: VerificationSpec, confirmed: Map<String, ConfirmedRequirement>) {
        spec.confirmedRequirements = json.writeValueAsString(confirmed.values.sortedBy { it.key })
    }

    private fun touch(spec: VerificationSpec, user: CurrentUser) {
        spec.updatedAt = Instant.now(clock)
        spec.updatedBy = user.userId
    }

    private fun validTitle(title: String): String {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) throw ValidationException("title", "Title is required")
        if (trimmed.length > 300) throw ValidationException("title", "Keep the title under 300 characters")
        return trimmed
    }

    /** The name in the spec line; while the document does not parse, read from the first line if possible. */
    private fun titleOf(analysis: Analysis, text: String): String? = (
        analysis.document?.name
            ?: SPEC_LINE.find(text)?.let { runCatching { Strings.decode(it.groupValues[1]) }.getOrNull() }
        )?.trim()?.take(300)?.ifEmpty { null }

    companion object {
        const val MAX_LENGTH = 200_000

        private val SPEC_LINE = Regex("""\A\s*spec\s+("(?:[^"\\\n]|\\.)*")""")

        fun template(title: String, covers: String? = null): String = """
            |spec ${Strings.encode(title)} version ${SpecTest.LANGUAGE_VERSION}
            |
            |intent:
            |  What this spec verifies and why.
            |
            |example "First example"${covers?.let { " covers $it" }.orEmpty()}:
            |  given:
            |    order.total = 100 EUR
            |  when:
            |    place the order
            |  expect:
            |    order.status == CONFIRMED
            |
        """.trimMargin()
    }
}
