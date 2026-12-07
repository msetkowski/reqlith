package io.reqlith.controller

import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.VerificationRow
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

/** Verification specs of a project: the list and the text editor with live checking. */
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
        populate(model, project, user)
        model.addAttribute("rows", verification.all(project).map { VerificationRow(it, SpecTest.parse(it.source).document) })
        return "verification/list"
    }

    @PostMapping("/p/{key}/verification")
    fun create(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @RequestParam title: String, model: Model): String = try {
        "redirect:/p/$key/verification/${verification.create(user, projects.get(key), title).key}"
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
        verification.get(projects.get(key), spec)
        live(model, source)
        return "verification/show :: live"
    }

    @PostMapping("/p/{key}/verification/{spec}/delete")
    fun delete(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable spec: String): String {
        verification.delete(user, projects.get(key), spec)
        return "redirect:/p/$key/verification"
    }

    private fun editor(model: Model, project: Project, user: CurrentUser, spec: VerificationSpec, source: String, rowVersion: Int = spec.rowVersion): String {
        populate(model, project, user)
        model.addAttribute("spec", spec)
        model.addAttribute("source", source)
        model.addAttribute("rowVersion", rowVersion)
        model.addAttribute("gutter", (1..source.removeSuffix("\n").count { it == '\n' } + 1).joinToString("\n"))
        live(model, source)
        return "verification/show"
    }

    private fun live(model: Model, source: String) {
        val analysis = SpecTest.analyze(source)
        model.addAttribute("analysis", analysis)
        model.addAttribute("document", analysis.document)
        model.addAttribute("highlight", SpecTest.highlight(source))
    }

    private fun populate(model: Model, project: Project, user: CurrentUser) {
        support.populate(model, project, user, documents.fromWorkingCopy(project), active = "verification")
        model.addAttribute("canEditSpecs", verification.canEdit(project, user))
        model.addAttribute("specTestVersion", SpecTest.LANGUAGE_VERSION)
    }
}
