package io.reqlith.controller

import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.entity.Project
import io.reqlith.service.PathService
import io.reqlith.service.ProjectDocumentService
import io.reqlith.service.ProjectService
import io.reqlith.service.VerificationLinks
import io.reqlith.service.VersionService
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam

/** Path to production: the path map (current state) and the target state of a project. */
@Controller
class PathController(
    private val projects: ProjectService,
    private val documents: ProjectDocumentService,
    private val versions: VersionService,
    private val paths: PathService,
    private val support: ProjectViewSupport,
) {
    @GetMapping("/p/{key}/path")
    fun map(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, model: Model): String {
        val project = projects.get(key)
        populate(model, project, user, "path-map")
        return "path/map"
    }

    @GetMapping("/p/{key}/path/target")
    fun target(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, model: Model): String {
        val project = projects.get(key)
        populate(model, project, user, "path-target")
        return "path/target"
    }

    @PostMapping("/p/{key}/path")
    fun create(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String): String {
        paths.create(user, projects.get(key))
        return "redirect:/p/$key/path"
    }

    /** Links the map to an approved version of the requirements. */
    @PostMapping("/p/{key}/path/version")
    fun linkVersion(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @RequestParam version: Int): String {
        paths.linkVersion(user, projects.get(key), version)
        return "redirect:/p/$key/path"
    }

    private fun populate(model: Model, project: Project, user: CurrentUser, active: String) {
        support.populate(model, project, user, documents.fromWorkingCopy(project), active)
        model.addAttribute("canEditPath", paths.canEdit(project, user))
        val plan = paths.plan(project) ?: return
        model.addAttribute("plan", plan)
        val approved = versions.approved(project).sortedByDescending { it.versionNo }
        model.addAttribute("approvedVersions", approved)
        val linked = plan.map.versionNo?.let { n -> approved.firstOrNull { it.versionNo == n } }
        model.addAttribute("linkedVersion", linked)
        model.addAttribute("newerVersion", approved.firstOrNull()?.takeIf { linked == null || it.versionNo!! > linked.versionNo!! })
        model.addAttribute(
            "linkedRequirements",
            linked?.let { versions.document(it).elements.count { e -> e.type in VerificationLinks.REQUIREMENT_TYPES } },
        )
    }
}
