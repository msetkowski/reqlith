package io.reqlith.service

import io.github.oshai.kotlinlogging.KotlinLogging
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
        access.requireEditor(project, user)
        val map = map(project) ?: throw ValidationException("map", "Create the path map first")
        val plan = plan(map)
        if (plan.columns.none { it.id == values.columnId } || plan.lanes.none { it.id == values.laneId }) {
            throw ValidationException("cell", "Choose a column and a lane of this map")
        }
        // Position orders the steps of a column across lanes: a new step comes last in its phase.
        val position = plan.steps.filter { it.step.columnId == values.columnId }.maxOfOrNull { it.step.position + 1 } ?: 0
        val step = PathStep(map.id, values.columnId, values.laneId, position, values.title, values.automated, values.workDays, values.waitDays)
        values.applyTo(step)
        touch(map, user)
        return steps.save(step).also { logger.info { "Path step added project=${project.key} step=${it.id}" } }
    }

    private fun touch(map: PathMap, user: CurrentUser) {
        map.updatedAt = Instant.now(clock)
        map.updatedBy = user.userId
        maps.save(map)
    }

    companion object {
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
