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
import io.reqlith.spectest.SpecTest
import io.reqlith.spectest.Strings
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonMapperBuilder
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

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
