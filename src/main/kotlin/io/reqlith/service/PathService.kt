package io.reqlith.service

import io.github.oshai.kotlinlogging.KotlinLogging
import io.reqlith.exception.ConcurrentEditException
import io.reqlith.exception.NotFoundException
import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.entity.PathColumn
import io.reqlith.model.entity.PathLane
import io.reqlith.model.entity.PathMap
import io.reqlith.model.entity.PathStep
import io.reqlith.model.entity.Project
import io.reqlith.model.entity.VersionStatus
import io.reqlith.repository.PathColumnRepository
import io.reqlith.repository.PathLaneRepository
import io.reqlith.repository.PathMapRepository
import io.reqlith.repository.PathStepRepository
import io.reqlith.repository.ProjectVersionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.UUID

private val logger = KotlinLogging.logger {}

/** Target estimates of one step; null days mean the step stays as it is today. */
data class TargetValues(val stepId: UUID, val workDays: BigDecimal?, val waitDays: BigDecimal?, val change: String?)

/** What a step says, as entered (see [PathStep]). */
data class StepValues(
    val columnId: UUID,
    val laneId: UUID,
    val title: String,
    val automated: Boolean,
    val workDays: BigDecimal,
    val waitDays: BigDecimal,
    val waitReason: String? = null,
    val environment: String? = null,
    val bottleneck: Boolean = false,
    val parallelWith: UUID? = null,
    val targetWorkDays: BigDecimal? = null,
    val targetWaitDays: BigDecimal? = null,
    val targetChange: String? = null,
) {
    fun applyTo(step: PathStep) {
        step.columnId = columnId
        step.laneId = laneId
        step.title = title
        step.automated = automated
        step.workDays = workDays
        step.waitDays = waitDays
        step.waitReason = waitReason
        step.environment = environment
        step.bottleneck = bottleneck
        step.parallelWith = parallelWith
        step.targetWorkDays = targetWorkDays
        step.targetWaitDays = targetWaitDays
        step.targetChange = targetChange
    }
}

/**
 * The path to production of a project: one map per project for planning and estimation. Owners and contributors
 * change it in any state; it is not part of versions or the PRD and never changes the project's state.
 */
@Service
class PathService(
    private val maps: PathMapRepository,
    private val columns: PathColumnRepository,
    private val lanes: PathLaneRepository,
    private val steps: PathStepRepository,
    private val versions: ProjectVersionRepository,
    private val access: ProjectAccess,
    private val clock: Clock,
) {
    fun map(project: Project): PathMap? = maps.findByProjectId(project.id)

    fun plan(project: Project): PathPlan? = map(project)?.let { plan(it) }

    fun plan(map: PathMap): PathPlan =
        PathPlan(map, columns.findByMapIdOrderByPosition(map.id), lanes.findByMapIdOrderByPosition(map.id), steps.findByMapId(map.id))

    fun stepCount(project: Project): Int = map(project)?.let { steps.countByMapId(it.id).toInt() } ?: 0

    fun canEdit(project: Project, user: CurrentUser): Boolean = access.canEdit(project, user)

    /** Starts the map with the default phases and teams, based on the latest approved version (if any). */
    @Transactional
    fun create(user: CurrentUser, project: Project): PathMap {
        access.requireEditor(project, user)
        map(project)?.let { return it }
        val now = Instant.now(clock)
        val map = maps.save(PathMap(project.id, project.latestApprovedVersion, now, user.userId, now, user.userId))
        DEFAULT_COLUMNS.forEachIndexed { i, (name, note) -> columns.save(PathColumn(map.id, name, note, i)) }
        DEFAULT_LANES.forEachIndexed { i, (name, description) -> lanes.save(PathLane(map.id, name, description, i)) }
        logger.info { "Path map created project=${project.key} version=${map.versionNo}" }
        return map
    }

    /** Links the map to approved version [versionNo] of the requirements. */
    @Transactional
    fun linkVersion(user: CurrentUser, project: Project, versionNo: Int) {
        access.requireEditor(project, user)
        val map = map(project) ?: throw ValidationException("version", "Create the path map first")
        val version = versions.findByProjectIdAndVersionNo(project.id, versionNo)
        if (version == null ||
            version.status != VersionStatus.APPROVED
        ) {
            throw ValidationException("version", "v$versionNo is not an approved version of ${project.key}")
        }
        map.versionNo = versionNo
        touch(map, user)
        logger.info { "Path map linked project=${project.key} version=v$versionNo" }
    }

    /** Adds a step at the end of its column. */
    @Transactional
    fun addStep(user: CurrentUser, project: Project, values: StepValues): PathStep {
        val (map, plan) = editable(user, project)
        val clean = validate(values, plan, stepId = null)
        // Position orders the steps of a column across lanes: a new step comes last in its phase.
        val step = PathStep(map.id, clean.columnId, clean.laneId, endOf(plan, clean.columnId), clean.title, clean.automated, clean.workDays, clean.waitDays)
        clean.applyTo(step)
        touch(map, user)
        return steps.save(step).also { logger.info { "Path step added project=${project.key} step=${it.id}" } }
    }

    /** Changes what a step says; its target estimates stay (they are edited on the target state). */
    @Transactional
    fun updateStep(user: CurrentUser, project: Project, stepId: UUID, values: StepValues): PathStep {
        val (map, plan) = editable(user, project)
        val step = plan.step(stepId)?.step ?: throw NotFoundException("Step not found in ${project.key}")
        val clean = validate(values, plan, stepId)
        if (clean.columnId != step.columnId) step.position = endOf(plan, clean.columnId)
        clean.copy(targetWorkDays = step.targetWorkDays, targetWaitDays = step.targetWaitDays, targetChange = step.targetChange).applyTo(step)
        touch(map, user)
        return steps.save(step).also { logger.info { "Path step changed project=${project.key} step=$stepId" } }
    }

    /** Moves a step one place earlier ([up]) or later in its phase. */
    @Transactional
    fun moveStep(user: CurrentUser, project: Project, stepId: UUID, up: Boolean) {
        val (map, plan) = editable(user, project)
        val step = plan.step(stepId)?.step ?: throw NotFoundException("Step not found in ${project.key}")
        val column = plan.steps.map { it.step }.filter { it.columnId == step.columnId }.sortedBy { it.position }.toMutableList()
        swap(column, column.indexOf(step), up)
        column.forEachIndexed { i, s -> s.position = i }
        steps.saveAll(column)
        touch(map, user)
    }

    /** Removes a step; steps that ran parallel to it become main steps. */
    @Transactional
    fun deleteStep(user: CurrentUser, project: Project, stepId: UUID) {
        val (map, plan) = editable(user, project)
        val step = plan.step(stepId)?.step ?: throw NotFoundException("Step not found in ${project.key}")
        remove(plan, listOf(step))
        touch(map, user)
        logger.info { "Path step removed project=${project.key} step=$stepId" }
    }

    @Transactional
    fun addColumn(user: CurrentUser, project: Project, name: String, note: String?): PathColumn {
        val (map, plan) = editable(user, project)
        touch(map, user)
        return columns.save(PathColumn(map.id, validName(name), validNote(note), plan.columns.size))
    }

    @Transactional
    fun updateColumn(user: CurrentUser, project: Project, id: UUID, name: String, note: String?) {
        val (map, plan) = editable(user, project)
        val column = plan.columns.firstOrNull { it.id == id } ?: throw NotFoundException("Phase not found in ${project.key}")
        column.name = validName(name)
        column.note = validNote(note)
        columns.save(column)
        touch(map, user)
    }

    @Transactional
    fun moveColumn(user: CurrentUser, project: Project, id: UUID, up: Boolean) {
        val (map, plan) = editable(user, project)
        val list = plan.columns.toMutableList()
        swap(list, list.indexOfFirst { it.id == id }, up)
        list.forEachIndexed { i, c -> c.position = i }
        columns.saveAll(list)
        touch(map, user)
    }

    /** Removes a phase with its steps. */
    @Transactional
    fun deleteColumn(user: CurrentUser, project: Project, id: UUID) {
        val (map, plan) = editable(user, project)
        val column = plan.columns.firstOrNull { it.id == id } ?: throw NotFoundException("Phase not found in ${project.key}")
        remove(plan, plan.steps.map { it.step }.filter { it.columnId == id })
        columns.delete(column)
        plan.columns.filter { it.id != id }.forEachIndexed { i, c -> c.position = i }
        touch(map, user)
        logger.info { "Path phase removed project=${project.key} phase=${column.name}" }
    }

    @Transactional
    fun addLane(user: CurrentUser, project: Project, name: String, description: String?): PathLane {
        val (map, plan) = editable(user, project)
        touch(map, user)
        return lanes.save(PathLane(map.id, validName(name), validNote(description), plan.lanes.size))
    }

    @Transactional
    fun updateLane(user: CurrentUser, project: Project, id: UUID, name: String, description: String?) {
        val (map, plan) = editable(user, project)
        val lane = plan.lanes.firstOrNull { it.id == id } ?: throw NotFoundException("Team not found in ${project.key}")
        lane.name = validName(name)
        lane.description = validNote(description)
        lanes.save(lane)
        touch(map, user)
    }

    @Transactional
    fun moveLane(user: CurrentUser, project: Project, id: UUID, up: Boolean) {
        val (map, plan) = editable(user, project)
        val list = plan.lanes.toMutableList()
        swap(list, list.indexOfFirst { it.id == id }, up)
        list.forEachIndexed { i, l -> l.position = i }
        lanes.saveAll(list)
        touch(map, user)
    }

    /** Removes a team with its steps. */
    @Transactional
    fun deleteLane(user: CurrentUser, project: Project, id: UUID) {
        val (map, plan) = editable(user, project)
        val lane = plan.lanes.firstOrNull { it.id == id } ?: throw NotFoundException("Team not found in ${project.key}")
        remove(plan, plan.steps.map { it.step }.filter { it.laneId == id })
        lanes.delete(lane)
        plan.lanes.filter { it.id != id }.forEachIndexed { i, l -> l.position = i }
        touch(map, user)
        logger.info { "Path team removed project=${project.key} team=${lane.name}" }
    }

    /**
     * Saves the target estimates of the listed steps; null days mean "as today". [rowVersion] is the map's version the
     * form was built from: a map changed in the meantime is rejected rather than overwritten.
     */
    @Transactional
    fun updateTargets(user: CurrentUser, project: Project, rowVersion: Int, targets: List<TargetValues>) {
        val (map, plan) = editable(user, project)
        if (map.rowVersion != rowVersion) throw ConcurrentEditException("The path map")
        val changed = targets.map { target ->
            val step = plan.step(target.stepId)?.step ?: throw NotFoundException("Step not found in ${project.key}")
            fun days(value: BigDecimal?, field: String, label: String): BigDecimal? {
                if (value == null) return null
                if (value.signum() < 0 ||
                    value > MAX_DAYS
                ) {
                    throw ValidationException(field, "$label of ${step.title} is between 0 and ${PathPlan.days(MAX_DAYS)} days")
                }
                return value.setScale(1, java.math.RoundingMode.HALF_UP)
            }
            val change = target.change?.trim()?.ifEmpty { null }
            if ((change?.length ?: 0) > 500) throw ValidationException("change", "Keep \"what changes\" of ${step.title} under 500 characters")
            step.targetWorkDays = days(target.workDays, "workDays", "Target work")
            step.targetWaitDays = days(target.waitDays, "waitDays", "Target wait")
            step.targetChange = change
            step
        }
        steps.saveAll(changed)
        touch(map, user)
        logger.info { "Path targets saved project=${project.key} steps=${changed.size}" }
    }

    private fun editable(user: CurrentUser, project: Project): Pair<PathMap, PathPlan> {
        access.requireEditor(project, user)
        val map = map(project) ?: throw ValidationException("map", "Create the path map first")
        return map to plan(map)
    }

    private fun endOf(plan: PathPlan, columnId: UUID) = plan.steps.filter { it.step.columnId == columnId }.maxOfOrNull { it.step.position + 1 } ?: 0

    private fun <T> swap(list: MutableList<T>, index: Int, up: Boolean) {
        val other = if (up) index - 1 else index + 1
        if (index < 0 || other !in list.indices) return
        list[index] = list[other].also { list[other] = list[index] }
    }

    /** Deletes [removed]; steps parallel to one of them (and staying) become main steps. */
    private fun remove(plan: PathPlan, removed: List<PathStep>) {
        val ids = removed.map { it.id }.toSet()
        val freed = plan.steps.map { it.step }.filter { it.id !in ids && it.parallelWith in ids }
        freed.forEach { it.parallelWith = null }
        steps.saveAll(freed)
        steps.flush()
        // Parallel steps first: they reference the others.
        steps.deleteAll(removed.sortedByDescending { it.parallelWith != null })
    }

    /** Trimmed and checked values; days are kept to one decimal. */
    private fun validate(values: StepValues, plan: PathPlan, stepId: UUID?): StepValues {
        val title = values.title.trim()
        if (title.isEmpty()) throw ValidationException("title", "Give the step a title")
        if (title.length > 200) throw ValidationException("title", "Keep the title under 200 characters")
        if (plan.columns.none { it.id == values.columnId }) throw ValidationException("columnId", "Choose a phase of this map")
        if (plan.lanes.none { it.id == values.laneId }) throw ValidationException("laneId", "Choose a team of this map")
        fun days(value: BigDecimal, field: String, label: String): BigDecimal {
            if (value.signum() < 0 || value > MAX_DAYS) throw ValidationException(field, "$label is between 0 and ${PathPlan.days(MAX_DAYS)} days")
            return value.setScale(1, java.math.RoundingMode.HALF_UP)
        }
        val parallel = values.parallelWith?.let { id ->
            val head = plan.step(id)?.step ?: throw ValidationException("parallelWith", "Choose a step of this map")
            if (id == stepId) throw ValidationException("parallelWith", "A step cannot run parallel to itself")
            if (head.parallelWith != null) throw ValidationException("parallelWith", "Choose a main step: that one already runs parallel to another")
            if (stepId != null && plan.steps.any { it.step.parallelWith == stepId }) {
                throw ValidationException("parallelWith", "Other steps run parallel to this one, so it cannot run parallel itself")
            }
            id
        }
        val reason = values.waitReason?.trim()?.ifEmpty { null }
        if ((reason?.length ?: 0) > 1000) throw ValidationException("waitReason", "Keep the reason under 1000 characters")
        val environment = values.environment?.trim()?.ifEmpty { null }
        if ((environment?.length ?: 0) > 120) throw ValidationException("environment", "Keep the environment under 120 characters")
        return values.copy(
            title = title,
            workDays = days(values.workDays, "workDays", "Work"),
            waitDays = days(values.waitDays, "waitDays", "Wait"),
            waitReason = reason,
            environment = environment,
            parallelWith = parallel,
        )
    }

    private fun validName(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw ValidationException("name", "Give it a name")
        if (trimmed.length > 120) throw ValidationException("name", "Keep the name under 120 characters")
        return trimmed
    }

    private fun validNote(note: String?): String? {
        val trimmed = note?.trim()?.ifEmpty { null }
        if ((trimmed?.length ?: 0) > 200) throw ValidationException("note", "Keep it under 200 characters")
        return trimmed
    }

    private fun touch(map: PathMap, user: CurrentUser) {
        map.updatedAt = Instant.now(clock)
        map.updatedBy = user.userId
        maps.save(map)
    }

    companion object {
        val MAX_DAYS = BigDecimal("9999.9")

        val DEFAULT_COLUMNS = listOf(
            "Requirements processing" to null,
            "Review" to null,
            "Develop" to "Cadence per squad",
            "Test & harden" to "Sequential",
            "Release" to null,
        )

        val DEFAULT_LANES = listOf(
            "Product" to "PO, analysts, business",
            "UX" to "Research, design",
            "Architecture & Solution Design" to "Architects",
            "Development" to "Squads, each sets its own cadence",
            "QA" to "Central test team",
            "Security" to "AppSec",
            "Operations" to "Release management",
        )
    }
}
