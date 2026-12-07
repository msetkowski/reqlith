package io.reqlith.service

import io.reqlith.model.entity.PathColumn
import io.reqlith.model.entity.PathLane
import io.reqlith.model.entity.PathMap
import io.reqlith.model.entity.PathStep
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

/** Current or target estimates of a step. */
enum class Estimate { CURRENT, TARGET }

/**
 * A step with its derived number: "4", or "3A" / "3B" … for a step and the steps parallel to it; [partOf] is the number
 * of the step a parallel step runs alongside.
 */
data class PlannedStep(val step: PathStep, val number: String, val isParallel: Boolean, val partOf: String? = null) {
    fun work(estimate: Estimate): BigDecimal = if (estimate == Estimate.TARGET) step.targetWorkDays ?: step.workDays else step.workDays

    fun wait(estimate: Estimate): BigDecimal = if (estimate == Estimate.TARGET) step.targetWaitDays ?: step.waitDays else step.waitDays

    fun total(estimate: Estimate): BigDecimal = work(estimate) + wait(estimate)

    val targetWork: BigDecimal get() = work(Estimate.TARGET)

    val targetWait: BigDecimal get() = wait(Estimate.TARGET)

    /** Target minus current work + wait, in days (negative: shorter). */
    val delta: BigDecimal get() = total(Estimate.TARGET) - total(Estimate.CURRENT)

    val hasTarget: Boolean get() = step.targetWorkDays != null || step.targetWaitDays != null || step.targetChange != null
}

/**
 * A main step and the steps parallel to it. The group takes as long as its longest step (work + wait), so a slow
 * parallel step shows in the lead time too.
 */
data class StepGroup(val head: PlannedStep, val parallels: List<PlannedStep>) {
    val steps: List<PlannedStep> get() = listOf(head) + parallels

    fun longest(estimate: Estimate): PlannedStep = steps.maxBy { it.total(estimate) }
}

/** When a step waits and works, in days from the start of the path: it waits from [start] and works from [workStart] to [end]. */
data class StepTiming(val start: BigDecimal, val workStart: BigDecimal, val end: BigDecimal)

/** Lead time and its parts for one estimate; [efficiency] is work ÷ lead time in percent (null without steps). */
data class PathTotals(val lead: BigDecimal, val work: BigDecimal, val wait: BigDecimal, val automated: Int, val mainSteps: Int, val bottlenecks: Int) {
    val efficiency: Int? get() = if (lead.signum() == 0) null else work.multiply(BigDecimal(100)).divide(lead, 0, RoundingMode.HALF_UP).toInt()
}

/**
 * A path map laid out for display and calculation. Main steps (not parallel to another) are numbered in column order,
 * then by position in the column, then by lane; a parallel step belongs to the main step it names. A step parallel to
 * a missing or parallel step counts as a main step, so a broken reference never hides time.
 */
class PathPlan(val map: PathMap, val columns: List<PathColumn>, val lanes: List<PathLane>, pathSteps: List<PathStep>) {
    private val columnOrder = columns.withIndex().associate { it.value.id to it.index }
    private val laneOrder = lanes.withIndex().associate { it.value.id to it.index }
    private val order = compareBy<PathStep>({ columnOrder[it.columnId] ?: Int.MAX_VALUE }, { it.position }, { laneOrder[it.laneId] ?: Int.MAX_VALUE })
    private val byId = pathSteps.associateBy { it.id }

    private fun headOf(step: PathStep): PathStep? = step.parallelWith?.let(byId::get)?.takeIf { it.parallelWith == null || byId[it.parallelWith] == null }

    val groups: List<StepGroup> = pathSteps.filter { headOf(it) == null }.sortedWith(order).mapIndexed { index, head ->
        val parallels = pathSteps.filter { headOf(it)?.id == head.id }.sortedWith(order)
        val number = (index + 1).toString()
        if (parallels.isEmpty()) {
            StepGroup(PlannedStep(head, number, false), emptyList())
        } else {
            StepGroup(PlannedStep(head, number + "A", false), parallels.mapIndexed { i, p -> PlannedStep(p, number + ('B' + i), true, number + "A") })
        }
    }

    val steps: List<PlannedStep> = groups.flatMap { it.steps }

    private val planned = steps.associateBy { it.step.id }

    fun step(id: UUID): PlannedStep? = planned[id]

    fun lane(id: UUID): PathLane? = lanes.firstOrNull { it.id == id }

    /** Steps in one cell of the board, top to bottom. */
    fun cell(laneId: UUID, columnId: UUID): List<PlannedStep> =
        steps.filter { it.step.laneId == laneId && it.step.columnId == columnId }.sortedBy { it.step.position }

    fun totals(estimate: Estimate): PathTotals {
        val longest = groups.map { it.longest(estimate) }
        return PathTotals(
            lead = longest.sumOf { it.total(estimate) },
            work = longest.sumOf { it.work(estimate) },
            wait = longest.sumOf { it.wait(estimate) },
            automated = groups.count { it.head.step.automated },
            mainSteps = groups.size,
            bottlenecks = steps.count { it.step.bottleneck },
        )
    }

    /**
     * The path as a schedule (e.g. for a Gantt chart): groups run one after another, each starting when the previous
     * group's longest step ends; the steps of a group start together.
     */
    fun schedule(estimate: Estimate): Map<UUID, StepTiming> {
        var start = BigDecimal.ZERO
        val timings = LinkedHashMap<UUID, StepTiming>()
        groups.forEach { group ->
            group.steps.forEach { s ->
                val workStart = start + s.wait(estimate)
                timings[s.step.id] = StepTiming(start, workStart, workStart + s.work(estimate))
            }
            start += group.longest(estimate).total(estimate)
        }
        return timings
    }

    val current: PathTotals get() = totals(Estimate.CURRENT)

    val target: PathTotals get() = totals(Estimate.TARGET)

    /** The longest step of each group, in path order (the timeline under the board). */
    val timeline: List<PlannedStep> get() = groups.map { it.longest(Estimate.CURRENT) }

    /** The steps waiting longest, with their share of all waiting on the path in percent. */
    fun largestWaits(count: Int = 5): Pair<List<PlannedStep>, Int?> {
        val top = timeline.filter { it.step.waitDays.signum() > 0 }.sortedByDescending { it.step.waitDays }.take(count)
        val all = current.wait
        val share = if (all.signum() == 0) null else top.sumOf { it.step.waitDays }.multiply(BigDecimal(100)).divide(all, 0, RoundingMode.HALF_UP).toInt()
        return top to share
    }

    /** Longest wait shown on the "where the time goes" bars (100%). */
    val maxWait: BigDecimal get() = timeline.maxOfOrNull { it.step.waitDays } ?: BigDecimal.ZERO

    companion object {
        /** Days as people write them: 5, 0.5, 12. */
        fun days(value: BigDecimal?): String = value?.stripTrailingZeros()?.toPlainString() ?: "—"
    }
}
