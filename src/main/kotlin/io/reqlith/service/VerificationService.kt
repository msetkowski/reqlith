package io.reqlith.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.reqlith.exception.ConcurrentEditException
import io.reqlith.exception.NotFoundException
import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.entity.Project
import io.reqlith.model.entity.VerificationSpec
import io.reqlith.repository.KeyCounter
import io.reqlith.repository.VerificationSpecRepository
import io.reqlith.spectest.Analysis
import io.reqlith.spectest.SpecTest
import io.reqlith.spectest.Strings
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Verification specs of a project: SpecTest documents that cover its requirements. Owners and contributors change
 * them in any state, also during review, because they are not part of the project's versions. Specs with errors can
 * be saved, so no work is lost; they just do not verify anything until they are fixed.
 */
@Service
class VerificationService(
    private val specs: VerificationSpecRepository,
    private val access: ProjectAccess,
    private val keyCounter: KeyCounter,
    private val clock: Clock,
) {
    fun all(project: Project): List<VerificationSpec> = specs.findByProjectIdOrderByCreatedAt(project.id)

    fun count(project: Project): Int = specs.countByProjectId(project.id).toInt()

    fun get(project: Project, key: String): VerificationSpec =
        specs.findByProjectIdAndKey(project.id, key.uppercase()) ?: throw NotFoundException("$key not found in ${project.key}")

    fun canEdit(project: Project, user: CurrentUser): Boolean = access.canEdit(project, user)

    /** Starts from a small example the author replaces. */
    @Transactional
    fun create(user: CurrentUser, project: Project, title: String): VerificationSpec {
        access.requireEditor(project, user)
        val name = validTitle(title)
        val source = template(name)
        val now = Instant.now(clock)
        val key = "VS-%02d".format(keyCounter.next("VERIFICATION_KEY:${project.id}", "VS"))
        return specs.save(VerificationSpec(project.id, key, name, source, SpecTest.analyze(source).errors.size, now, user.userId, now, user.userId))
            .also { logger.info { "Verification spec created project=${project.key} spec=$key" } }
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
        var analysis = SpecTest.analyze(text)
        if (format) {
            val document = analysis.document ?: throw ValidationException("source", "Fix the syntax errors before formatting")
            text = SpecTest.format(document)
            analysis = SpecTest.analyze(text)
        }
        spec.source = text
        spec.title = titleOf(analysis, text) ?: spec.title
        spec.problemCount = analysis.errors.size
        spec.updatedAt = Instant.now(clock)
        spec.updatedBy = user.userId
        return specs.save(spec).also { logger.info { "Verification spec saved project=${project.key} spec=$key problems=${it.problemCount}" } }
    }

    /** Its key stays retired, like element keys. */
    @Transactional
    fun delete(user: CurrentUser, project: Project, key: String) {
        access.requireEditor(project, user)
        specs.delete(get(project, key))
        logger.info { "Verification spec removed project=${project.key} spec=$key" }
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

        fun template(title: String): String = """
            |spec ${Strings.encode(title)} version ${SpecTest.LANGUAGE_VERSION}
            |
            |intent:
            |  What this spec verifies and why.
            |
            |example "First example":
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
