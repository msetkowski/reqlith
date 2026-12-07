package io.reqlith.controller

import io.reqlith.exception.ConcurrentEditException
import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.dto.PathStepForm
import io.reqlith.model.dto.PathTargetForm
import io.reqlith.model.entity.Project
import io.reqlith.service.PathPlan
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
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import java.util.UUID

/** Path to production: the path map (current state) and the target state of a project. */
@Controller
class PathController(
    private val projects: ProjectService,
    private val documents: ProjectDocumentService,
    private val versions: VersionService,
    private val paths: PathService,
    private val support: ProjectViewSupport,
) {
    /** [step]: a step to show in the editor; [add]: "laneId:columnId" of a new step's cell. */
    @GetMapping("/p/{key}/path")
    fun map(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @RequestParam(required = false) step: UUID?,
        @RequestParam(required = false) add: String?,
        @RequestParam(defaultValue = "false") structure: Boolean,
        model: Model,
    ): String {
        val project = projects.get(key)
        populate(model, project, user, "path-map")
        val plan = model.getAttribute("plan") as? PathPlan ?: return "path/map"
        model.addAttribute("editStructure", structure)
        model.addAttribute(
            "stepCounts",
            plan.steps.groupingBy { it.step.columnId }.eachCount() + plan.steps.groupingBy { it.step.laneId }.eachCount(),
        )
        if (!model.containsAttribute("stepForm")) {
            val form = step?.let { plan.step(it) }?.let(PathStepForm::of)
                ?: add?.let {
                    PathStepForm(
                        laneId = it.substringBefore(':').toUuid() ?: plan.lanes.firstOrNull()?.id,
                        columnId = it.substringAfter(':').toUuid() ?: plan.columns.firstOrNull()?.id,
                    )
                }
            form?.let { model.addAttribute("stepForm", it) }
        }
        (model.getAttribute("stepForm") as? PathStepForm)?.let { form ->
            model.addAttribute("stepNumber", form.id?.let { plan.step(it)?.number })
            // A step can run parallel to a main step other than itself, unless steps run parallel to it.
            val hasParallels = form.id != null && plan.steps.any { it.step.parallelWith == form.id }
            model.addAttribute("parallelCandidates", if (hasParallels) emptyList() else plan.groups.map { it.head }.filter { it.step.id != form.id })
        }
        return "path/map"
    }

    @PostMapping("/p/{key}/path/steps")
    fun addStep(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, form: PathStepForm, model: Model, redirect: RedirectAttributes): String {
        val project = projects.get(key)
        return try {
            val step = paths.addStep(user, project, form.values())
            redirect.addFlashAttribute("saved", "Step added")
            "redirect:/p/$key/path?step=${step.id}#step-editor"
        } catch (e: ValidationException) {
            invalid(model, project, user, form, e)
        }
    }

    @PostMapping("/p/{key}/path/steps/{id}")
    fun updateStep(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable id: UUID,
        form: PathStepForm,
        model: Model,
        redirect: RedirectAttributes,
    ): String {
        val project = projects.get(key)
        return try {
            paths.updateStep(user, project, id, form.values())
            redirect.addFlashAttribute("saved", "Step saved")
            "redirect:/p/$key/path?step=$id#step-editor"
        } catch (e: ValidationException) {
            invalid(model, project, user, form.copy(id = id), e)
        }
    }

    @PostMapping("/p/{key}/path/steps/{id}/move")
    fun moveStep(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable id: UUID, @RequestParam up: Boolean): String {
        paths.moveStep(user, projects.get(key), id, up)
        return "redirect:/p/$key/path?step=$id#step-editor"
    }

    @PostMapping("/p/{key}/path/steps/{id}/delete")
    fun deleteStep(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, @PathVariable id: UUID, redirect: RedirectAttributes): String {
        paths.deleteStep(user, projects.get(key), id)
        redirect.addFlashAttribute("saved", "Step removed")
        return "redirect:/p/$key/path"
    }

    /** Phases (columns) and teams (lanes): add, change, move and remove, from the "phases and teams" panel. */
    @PostMapping("/p/{key}/path/{kind:columns|lanes}")
    fun addPart(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable kind: String,
        @RequestParam name: String,
        @RequestParam(required = false) note: String?,
        redirect: RedirectAttributes,
    ): String = structure(key, redirect) { project ->
        if (kind == "columns") paths.addColumn(user, project, name, note) else paths.addLane(user, project, name, note)
    }

    @PostMapping("/p/{key}/path/{kind:columns|lanes}/{id}")
    fun updatePart(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable kind: String,
        @PathVariable id: UUID,
        @RequestParam name: String,
        @RequestParam(required = false) note: String?,
        redirect: RedirectAttributes,
    ): String = structure(key, redirect) { project ->
        if (kind == "columns") paths.updateColumn(user, project, id, name, note) else paths.updateLane(user, project, id, name, note)
    }

    @PostMapping("/p/{key}/path/{kind:columns|lanes}/{id}/move")
    fun movePart(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable kind: String,
        @PathVariable id: UUID,
        @RequestParam up: Boolean,
        redirect: RedirectAttributes,
    ): String = structure(key, redirect) { project ->
        if (kind == "columns") paths.moveColumn(user, project, id, up) else paths.moveLane(user, project, id, up)
    }

    @PostMapping("/p/{key}/path/{kind:columns|lanes}/{id}/delete")
    fun deletePart(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        @PathVariable kind: String,
        @PathVariable id: UUID,
        redirect: RedirectAttributes,
    ): String = structure(key, redirect) { project ->
        if (kind == "columns") paths.deleteColumn(user, project, id) else paths.deleteLane(user, project, id)
    }

    /** Runs a phase or team change and returns to the panel; a validation problem shows as a banner there. */
    private fun structure(key: String, redirect: RedirectAttributes, change: (Project) -> Unit): String {
        try {
            change(projects.get(key))
        } catch (e: ValidationException) {
            redirect.addFlashAttribute("structureError", e.message)
        }
        return "redirect:/p/$key/path?structure=true#structure"
    }

    private fun invalid(model: Model, project: Project, user: CurrentUser, form: PathStepForm, e: ValidationException): String {
        model.addAttribute("stepForm", form)
        model.addAttribute("stepError", e.message)
        return map(user, project.key, null, null, false, model)
    }

    @GetMapping("/p/{key}/path/target")
    fun target(@AuthenticationPrincipal user: CurrentUser, @PathVariable key: String, model: Model): String {
        val project = projects.get(key)
        populate(model, project, user, "path-target")
        val plan = model.getAttribute("plan") as? PathPlan
        if (plan != null && !model.containsAttribute("targetForm")) model.addAttribute("targetForm", PathTargetForm.of(plan))
        return "path/target"
    }

    @PostMapping("/p/{key}/path/target")
    fun saveTargets(
        @AuthenticationPrincipal user: CurrentUser,
        @PathVariable key: String,
        form: PathTargetForm,
        model: Model,
        redirect: RedirectAttributes,
    ): String {
        val project = projects.get(key)
        return try {
            paths.updateTargets(user, project, form.rowVersion, form.values())
            redirect.addFlashAttribute("saved", "Target state saved")
            "redirect:/p/$key/path/target"
        } catch (e: RuntimeException) {
            if (e !is ValidationException && e !is ConcurrentEditException) throw e
            // Keep what was entered. After a concurrent change the form is rebuilt on the current map (its version and
            // steps) with the entries of the steps still there, so saving again keeps them.
            model.addAttribute("targetError", e.message)
            model.addAttribute("targetStale", e is ConcurrentEditException)
            populate(model, project, user, "path-target")
            val plan = model.getAttribute("plan") as? PathPlan
            model.addAttribute("targetForm", if (e is ConcurrentEditException && plan != null) PathTargetForm.of(plan).keeping(form) else form)
            "path/target"
        }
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

    private fun String.toUuid(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()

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
