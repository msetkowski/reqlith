package io.reqlith.controller

import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.ProjectDocument
import io.reqlith.model.entity.Project
import io.reqlith.model.entity.VerificationSpec
import io.reqlith.service.AssignmentRow
import io.reqlith.service.ProjectDocumentService
import io.reqlith.service.ProjectService
import io.reqlith.service.SectionForm
import io.reqlith.service.SectionSave
import io.reqlith.service.StatementRow
import io.reqlith.service.VaryRow
import io.reqlith.service.VerificationLinks
import io.reqlith.service.VerificationService
import io.reqlith.spectest.CheckRules
import io.reqlith.spectest.ProbeSection
import io.reqlith.spectest.ProbeValues
import io.reqlith.spectest.RuleSection
import io.reqlith.spectest.SpecTest
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

/** Verification specs of a project: the list, the coverage matrix and the text editor with live checking. */
@Controller
class VerificationController(
    private val projects: ProjectService,
    private val documents: ProjectDocumentService,
    private val verification: VerificationService,
    private val support: ProjectViewSupport,
) {
    @GetMapping("/p/{key}/verification")
    fun list(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, model: Model): String {
        val project = projects.get(key)
        val document = populate(model, project, user)
        val rows = verification.rows(project, document)
        model.addAttribute("rows", rows)
        model.addAttribute("coverage", verification.coverage(rows, document))
        return "verification/list"
    }

    /** Requirements against every section of every spec, with the gaps. */
    @GetMapping("/p/{key}/verification/coverage")
    fun coverage(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, model: Model): String {
        val project = projects.get(key)
        val document = populate(model, project, user, active = "coverage")
        model.addAttribute("coverage", verification.coverage(verification.rows(project, document), document))
        return "verification/coverage"
    }

    /** [covers]: start with an example covering this requirement (from a gap in the coverage matrix). */
    @PostMapping("/p/{key}/verification")
    fun create(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @RequestParam title: String,
        @RequestParam(required = false) covers: String?,
        model: Model,
    ): String = try {
        "redirect:/p/$key/verification/${verification.create(user, projects.get(key), title, covers).key}"
    } catch (e: ValidationException) {
        model.addAttribute("error", e)
        model.addAttribute("newTitle", title)
        list(user, key, model)
    }

    /** The structure view: one section at a time (`section` is its index, or "spec" for the title and intent). */
    @GetMapping("/p/{key}/verification/{spec}")
    fun structure(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable spec: String,
        @RequestParam(required = false) section: String?,
        model: Model,
    ): String {
        val project = projects.get(key)
        return structure(model, project, user, verification.get(project, spec), section ?: "0")
    }

    /** The text view, for any edit the structure view does not offer. */
    @GetMapping("/p/{key}/verification/{spec}/text")
    fun text(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable spec: String, model: Model): String {
        val project = projects.get(key)
        val verificationSpec = verification.get(project, spec)
        return editor(model, project, user, verificationSpec, verificationSpec.source)
    }

    /** Saves the text, or formats and saves it when the Format button was used. */
    @PostMapping("/p/{key}/verification/{spec}")
    fun save(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable spec: String,
        @RequestParam source: String,
        @RequestParam rowVersion: Int,
        @RequestParam(defaultValue = "false") format: Boolean,
        model: Model,
        redirect: RedirectAttributes,
    ): String {
        val project = projects.get(key)
        return try {
            val saved = verification.update(user, project, spec, source, rowVersion, format)
            redirect.addFlashAttribute("saved", if (format) "Formatted and saved" else "Saved")
            "redirect:/p/$key/verification/${saved.key}/text"
        } catch (e: ValidationException) {
            // Keep what the author typed, with the version they started from.
            model.addAttribute("error", e)
            editor(model, project, user, verification.get(project, spec), source, rowVersion)
        }
    }

    /** Structure view save of one section; with problems the form comes back with what was entered. */
    @PostMapping("/p/{key}/verification/{spec}/sections/{index:\\d+}")
    fun saveSection(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable spec: String,
        @PathVariable index: Int,
        @RequestParam params: Map<String, String>,
        model: Model,
        redirect: RedirectAttributes,
    ): String {
        val project = projects.get(key)
        val kind = params["kind"]?.takeIf { it in SectionForm.KINDS } ?: throw ValidationException("kind", "Unknown section kind")
        val form = SectionForm.from(kind, params)
        val result = verification.saveSection(user, project, spec, index, form, params["rowVersion"]?.toIntOrNull() ?: -1)
        if (result.spec != null) {
            redirect.addFlashAttribute("saved", "Saved")
            return "redirect:/p/$key/verification/${result.spec.key}?section=$index"
        }
        model.addAttribute("form", form)
        return structure(model, project, user, verification.get(project, spec), index.toString(), result)
    }

    /** Structure view save of the spec's title and intent. */
    @PostMapping("/p/{key}/verification/{spec}/sections/spec")
    fun saveHeader(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable spec: String,
        @RequestParam name: String,
        @RequestParam(defaultValue = "") covers: String,
        @RequestParam(defaultValue = "") intent: String,
        @RequestParam rowVersion: Int,
        model: Model,
        redirect: RedirectAttributes,
    ): String {
        val project = projects.get(key)
        val result = verification.saveHeader(user, project, spec, name, covers, intent, rowVersion)
        if (result.spec != null) {
            redirect.addFlashAttribute("saved", "Saved")
            return "redirect:/p/$key/verification/${result.spec.key}?section=spec"
        }
        model.addAttribute("headerName", name)
        model.addAttribute("headerCovers", covers)
        model.addAttribute("headerIntent", intent)
        return structure(model, project, user, verification.get(project, spec), "spec", result)
    }

    /** Adds a rule, example, table example ("cases") or probe at the end and opens it. */
    @PostMapping("/p/{key}/verification/{spec}/sections")
    fun addSection(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable spec: String, @RequestParam kind: String): String {
        val index = verification.addSection(user, projects.get(key), spec, kind)
        return "redirect:/p/$key/verification/${spec.uppercase()}?section=$index"
    }

    @PostMapping("/p/{key}/verification/{spec}/sections/{index:\\d+}/delete")
    fun deleteSection(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable spec: String,
        @PathVariable index: Int,
        @RequestParam rowVersion: Int,
    ): String {
        verification.deleteSection(user, projects.get(key), spec, index, rowVersion)
        return "redirect:/p/$key/verification/${spec.uppercase()}?section=${(index - 1).coerceAtLeast(0)}"
    }

    /** Live check while typing: problems, outline and highlighting of the unsaved text (HTMX fragment). */
    @PostMapping("/p/{key}/verification/{spec}/check")
    fun check(@PathVariable key: String, @PathVariable spec: String, @RequestParam source: String, model: Model): String {
        val project = projects.get(key)
        verification.get(project, spec)
        live(model, source, documents.fromWorkingCopy(project))
        return "verification/show :: live"
    }

    /** Dismisses one requirement change, or all of them without [requirement]. */
    @PostMapping("/p/{key}/verification/{spec}/dismiss")
    fun dismiss(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable spec: String,
        @RequestParam(required = false) requirement: String?,
    ): String {
        verification.dismiss(user, projects.get(key), spec, requirement)
        return "redirect:/p/$key/verification/${spec.uppercase()}"
    }

    @PostMapping("/p/{key}/verification/{spec}/delete")
    fun delete(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable spec: String): String {
        verification.delete(user, projects.get(key), spec)
        return "redirect:/p/$key/verification"
    }

    private fun structure(model: Model, project: Project, user: CurrentUser, spec: VerificationSpec, selected: String, result: SectionSave? = null): String {
        val document = populate(model, project, user)
        val row = verification.row(spec, document)
        model.addAttribute("spec", spec)
        model.addAttribute("row", row)
        model.addAttribute("rowVersion", spec.rowVersion)
        model.addAttribute("fieldErrors", result?.fieldErrors.orEmpty())
        model.addAttribute("formErrors", result?.errors.orEmpty())
        val parsed = row.document ?: return "verification/structure"
        val index = if (selected == "spec") null else (selected.toIntOrNull() ?: 0).coerceIn(0, parsed.sections.lastIndex)
        model.addAttribute("selected", index)
        // The spec's requirements, with descriptions, on every view of the spec.
        model.addAttribute("descriptions", row.covered.associate { it.key to support.render(it.body, project, document) })
        model.addAttribute("requirementSuggestions", document.elements.filter { it.type in VerificationLinks.REQUIREMENT_TYPES }.map { it.key to it.title })
        model.addAttribute("ruleSuggestions", parsed.rules.map { it.name })
        model.addAttribute("operators", StatementRow.OPERATORS)
        model.addAttribute("blankGiven", AssignmentRow())
        model.addAttribute("blankVary", VaryRow())
        model.addAttribute("blankStatement", StatementRow())
        if (index == null) {
            if (!model.containsAttribute("headerName")) {
                model.addAttribute("headerName", parsed.name)
                model.addAttribute("headerCovers", parsed.covers.joinToString(", ") { it.text })
                model.addAttribute("headerIntent", parsed.intent.joinToString("\n"))
            }
            return "verification/structure"
        }
        val section = parsed.sections[index]
        if (!model.containsAttribute("form")) model.addAttribute("form", SectionForm.of(section))
        model.addAttribute("section", section)
        model.addAttribute("varyValues", (section as? ProbeSection)?.vary.orEmpty().map { ProbeValues.of(it.variation) })
        // A rule is used by the probes that check it.
        model.addAttribute(
            "usedBy",
            if (section is RuleSection) {
                parsed.sections.withIndex().filter { (_, s) ->
                    (s as? ProbeSection)?.checks.orEmpty().filterIsInstance<CheckRules>().any { check -> check.names.any { it.text == section.name } }
                }
            } else {
                emptyList()
            },
        )
        val range = SpecTest.layout(spec.source, parsed).sections[index]
        model.addAttribute("sectionProblems", row.analysis.problems.filter { it.line in range })
        return "verification/structure"
    }

    private fun editor(model: Model, project: Project, user: CurrentUser, spec: VerificationSpec, source: String, rowVersion: Int = spec.rowVersion): String {
        val document = populate(model, project, user)
        model.addAttribute("spec", spec)
        // Changes are against the saved text: what the spec was confirmed with.
        model.addAttribute("row", verification.row(spec, document))
        model.addAttribute("source", source)
        model.addAttribute("rowVersion", rowVersion)
        model.addAttribute("gutter", (1..source.removeSuffix("\n").count { it == '\n' } + 1).joinToString("\n"))
        live(model, source, document)
        return "verification/show"
    }

    private fun live(model: Model, source: String, document: ProjectDocument) {
        val analysis = verification.analyze(source, document)
        model.addAttribute("analysis", analysis)
        model.addAttribute("document", analysis.document)
        model.addAttribute("highlight", SpecTest.highlight(source))
    }

    private fun populate(model: Model, project: Project, user: CurrentUser, active: String = "verification"): ProjectDocument {
        val document = documents.fromWorkingCopy(project)
        support.populate(model, project, user, document, active = active)
        model.addAttribute("canEditSpecs", verification.canEdit(project, user))
        model.addAttribute("specTestVersion", SpecTest.LANGUAGE_VERSION)
        return document
    }
}
