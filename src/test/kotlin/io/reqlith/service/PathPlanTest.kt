package io.reqlith.service

import io.reqlith.model.entity.PathColumn
import io.reqlith.model.entity.PathLane
import io.reqlith.model.entity.PathMap
import io.reqlith.model.entity.PathStep
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

class PathPlanTest {
    private val map = PathMap(UUID.randomUUID(), 1, Instant.EPOCH, UUID.randomUUID(), Instant.EPOCH, UUID.randomUUID())
    private val columns = listOf("Requirements processing", "Review", "Develop", "Test & harden", "Release")
        .mapIndexed { i, name -> PathColumn(map.id, name, null, i) }
    private val lanes = listOf("Product", "UX", "Architecture", "Development", "QA", "Security", "Operations")
        .mapIndexed { i, name -> PathLane(map.id, name, null, i) }

    private fun step(column: Int, lane: String, position: Int, title: String, work: Int, wait: Int, automated: Boolean = false, parallel: PathStep? = null) =
        PathStep(map.id, columns[column].id, lanes.first { it.name == lane }.id, position, title, automated, BigDecimal(work), BigDecimal(wait))
            .also { it.parallelWith = parallel?.id }

    /** The design's payments map. */
    private val analysis = step(0, "Product", 0, "Requirements analysis", 5, 7)
    private val build = step(2, "Development", 0, "Build & unit test", 20, 0, automated = true)
    private val sit = step(3, "QA", 1, "Integration test (SIT)", 8, 12).also {
        it.bottleneck = true
        it.targetWorkDays = BigDecimal(3)
        it.targetWaitDays = BigDecimal(2)
    }
    private val steps = listOf(
        analysis,
        step(0, "UX", 0, "User research & prototypes", 5, 3, parallel = analysis),
        step(0, "Architecture", 0, "Solution design & ADRs", 4, 6, parallel = analysis),
        step(1, "Product", 0, "Requirements review", 3, 5),
        build,
        step(2, "UX", 0, "Design reviews with squads", 4, 2, parallel = build),
        step(2, "Architecture", 0, "Architecture & API reviews", 3, 4, parallel = build),
        step(2, "QA", 0, "Test automation with squads", 6, 1, parallel = build),
        step(2, "Security", 0, "Threat modelling", 2, 5, parallel = build),
        step(2, "Development", 1, "Functional test", 10, 2, automated = true),
        sit,
        step(3, "Security", 2, "Security review", 5, 15).also { it.bottleneck = true },
        step(3, "QA", 3, "Performance test", 4, 8),
        step(3, "Product", 4, "User acceptance", 6, 10),
        step(4, "Operations", 0, "Change approval", 1, 14).also { it.bottleneck = true },
        step(4, "Operations", 1, "Deploy to prod", 1, 3),
    )

    @Test
    fun `the design's map adds up to its numbers`() {
        val plan = PathPlan(map, columns, lanes, steps)
        val current = plan.current
        assertEquals(BigDecimal(139), current.lead)
        assertEquals(BigDecimal(63), current.work)
        assertEquals(BigDecimal(76), current.wait)
        assertEquals(45, current.efficiency)
        assertEquals(2 to 10, current.automated to current.mainSteps)
        assertEquals(3, current.bottlenecks)
        assertEquals(
            listOf("1A", "1B", "1C", "2", "3A", "3B", "3C", "3D", "3E", "4", "5", "6", "7", "8", "9", "10"),
            plan.steps.map { it.number },
        )
        assertEquals(
            listOf("Requirements analysis", "User research & prototypes"),
            plan.cell(lanes[0].id, columns[0].id).map { it.step.title } +
                plan.cell(lanes[1].id, columns[0].id).map { it.step.title },
        )
        val (waits, share) = plan.largestWaits(4)
        assertEquals(listOf("Security review", "Change approval", "Integration test (SIT)", "User acceptance"), waits.map { it.step.title })
        assertEquals(67, share)
    }

    @Test
    fun `targets replace current values where set, and a slow parallel step counts`() {
        val plan = PathPlan(map, columns, lanes, steps)
        assertEquals(BigDecimal(139 - 15), plan.target.lead, "SIT 8 / 12 becomes 3 / 2")

        val slowParallel = step(0, "UX", 1, "Long research", 10, 10, parallel = analysis)
        assertEquals(BigDecimal(139 + 8), PathPlan(map, columns, lanes, steps + slowParallel).current.lead, "the group takes 20 days instead of 12")
    }

    @Test
    fun `a step parallel to a missing step counts as a main step`() {
        val orphan = step(1, "QA", 1, "Orphan", 1, 1).also { it.parallelWith = UUID.randomUUID() }
        val plan = PathPlan(map, columns, lanes, steps + orphan)
        assertEquals(BigDecimal(141), plan.current.lead)
        assertEquals(11, plan.current.mainSteps)
        assertEquals("0", PathPlan.days(BigDecimal("0.0")))
        assertEquals("0.5", PathPlan.days(BigDecimal("0.50")))
    }

    @Test
    fun `the schedule runs groups one after another and starts the steps of a group together`() {
        val plan = PathPlan(map, columns, lanes, steps)
        val current = plan.schedule(Estimate.CURRENT)
        fun at(title: String, timings: Map<UUID, StepTiming> = current) = timings.getValue(plan.steps.first { it.step.title == title }.step.id)
        fun timing(start: Int, workStart: Int, end: Int) = StepTiming(BigDecimal(start), BigDecimal(workStart), BigDecimal(end))

        assertEquals(timing(0, 3, 8), at("User research & prototypes"))
        assertEquals(timing(12, 17, 20), at("Requirements review"), "starts when the longest step of group 1 (12 days) ends")
        assertEquals(timing(20, 21, 27), at("Test automation with squads"))
        assertEquals(timing(40, 42, 52), at("Functional test"))
        assertEquals(BigDecimal(139), at("Deploy to prod").end)

        val target = plan.schedule(Estimate.TARGET)
        assertEquals(timing(52, 54, 57), at("Integration test (SIT)", target))
        assertEquals(BigDecimal(124), at("Deploy to prod", target).end, "SIT is 15 days shorter")
    }
}
