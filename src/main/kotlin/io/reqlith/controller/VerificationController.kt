package io.reqlith.controller

import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.ProjectDocument
import io.reqlith.model.entity.Project
import io.reqlith.model.entity.VerificationSpec
import io.reqlith.service.ProjectDocumentService
import io.reqlith.service.ProjectService
import io.reqlith.service.VerificationService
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
        val document = populate(model, project, user)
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

    @GetMapping("/p/{key}/verification/{spec}")
    fun show(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable spec: String, model: Model): String {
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
            "redirect:/p/$key/verification/${saved.key}"
        } catch (e: ValidationException) {
            // Keep what the author typed, with the version they started from.
            model.addAttribute("error", e)
            editor(model, project, user, verification.get(project, spec), source, rowVersion)
        }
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

    private fun populate(model: Model, project: Project, user: CurrentUser): ProjectDocument {
        val document = documents.fromWorkingCopy(project)
        support.populate(model, project, user, document, active = "verification")
        model.addAttribute("canEditSpecs", verification.canEdit(project, user))
        model.addAttribute("specTestVersion", SpecTest.LANGUAGE_VERSION)
        return document
    }
}
