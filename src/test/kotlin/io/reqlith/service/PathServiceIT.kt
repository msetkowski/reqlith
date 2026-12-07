package io.reqlith.service

import io.reqlith.exception.ValidationException
import io.reqlith.model.dto.CurrentUser
import io.reqlith.model.entity.MemberRole
import io.reqlith.model.entity.Project
import io.reqlith.support.Fixtures
import io.reqlith.support.IntegrationTest
import io.reqlith.support.TestUsers
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.access.AccessDeniedException
import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@IntegrationTest
class PathServiceIT(@Autowired private val paths: PathService, @Autowired private val users: TestUsers, @Autowired private val fixtures: Fixtures) {
    private fun setup(): Triple<CurrentUser, Project, PathPlan> {
        val owner = users.create("Olive Owens")
        val project = fixtures.project(owner)
        paths.create(owner, project)
        return Triple(owner, project, paths.plan(project)!!)
    }

    private fun values(plan: PathPlan, column: String, lane: String, title: String, work: Int = 1, wait: Int = 1, parallelWith: java.util.UUID? = null) =
        StepValues(
            plan.columns.first {
                it.name == column
            }.id,
            plan.lanes.first { it.name == lane }.id,
            title,
            false,
            BigDecimal(work),
            BigDecimal(wait),
            parallelWith = parallelWith,
        )

    @Test
    fun `steps are added, changed, moved and removed, targets stay`() {
        val (owner, project, plan) = setup()
        val a = paths.addStep(owner, project, values(plan, "Review", "Product", " Review "))
        val b = paths.addStep(owner, project, values(plan, "Review", "QA", "Test design"))
        assertEquals(listOf("Review", "Test design"), paths.plan(project)!!.steps.map { it.step.title })

        paths.moveStep(owner, project, b.id, up = true)
        assertEquals(listOf("2", "1"), paths.plan(project)!!.let { p -> listOf(p.step(a.id)!!.number, p.step(b.id)!!.number) })

        paths.addStep(owner, project, values(plan, "Release", "Operations", "Deploy"))
        val targeted = paths.addStep(
            owner,
            project,
            values(
                plan,
                "Release",
                "Operations",
                "Approve",
            ).copy(targetWorkDays = BigDecimal(1), targetWaitDays = BigDecimal(2), targetChange = "Auto-approved"),
        )
        paths.updateStep(owner, project, targeted.id, values(plan, "Release", "Operations", "Change approval", wait = 14))
        val kept = paths.plan(project)!!.step(targeted.id)!!.step
        assertEquals(
            Triple(BigDecimal("1.0"), BigDecimal("2.0"), "Auto-approved"),
            Triple(kept.targetWorkDays, kept.targetWaitDays, kept.targetChange),
            "edits keep the targets",
        )
        paths.deleteStep(owner, project, targeted.id)

        paths.updateStep(owner, project, a.id, values(plan, "Develop", "Development", "Review in squads", work = 2).copy(workDays = BigDecimal("2.25")))
        val changed = paths.plan(project)!!.step(a.id)!!.step
        assertEquals("Review in squads" to BigDecimal("2.3"), changed.title to changed.workDays, "days are kept to one decimal")
        assertEquals(paths.plan(project)!!.columns.first { it.name == "Develop" }.id, changed.columnId)

        paths.deleteStep(owner, project, b.id)
        assertEquals(listOf("Review in squads", "Deploy"), paths.plan(project)!!.steps.map { it.step.title })
    }

    @Test
    fun `parallel steps follow a main step, and removing it frees them`() {
        val (owner, project, plan) = setup()
        val head = paths.addStep(owner, project, values(plan, "Develop", "Development", "Build"))
        val side = paths.addStep(owner, project, values(plan, "Develop", "QA", "Test automation", parallelWith = head.id))
        val other = paths.addStep(owner, project, values(plan, "Release", "Operations", "Deploy"))

        assertFailsWith<ValidationException> { paths.addStep(owner, project, values(plan, "Release", "QA", "x", parallelWith = side.id)) }
        assertFailsWith<ValidationException> {
            paths.updateStep(owner, project, other.id, values(plan, "Release", "Operations", "Deploy", parallelWith = other.id))
        }
        assertFailsWith<ValidationException> {
            paths.updateStep(owner, project, head.id, values(plan, "Develop", "Development", "Build", parallelWith = other.id))
        }
        assertFailsWith<ValidationException> { paths.addStep(owner, project, values(plan, "Release", "QA", " ")) }
        assertFailsWith<ValidationException> { paths.addStep(owner, project, values(plan, "Release", "QA", "x", work = -1)) }

        paths.deleteStep(owner, project, head.id)
        assertEquals(listOf("1" to "Test automation", "2" to "Deploy"), paths.plan(project)!!.steps.map { it.number to it.step.title })
    }

    @Test
    fun `phases and teams are added, renamed, moved and removed with their steps`() {
        val (owner, project, plan) = setup()
        val test = plan.columns.first { it.name == "Test & harden" }
        val head = paths.addStep(owner, project, values(plan, "Test & harden", "QA", "SIT"))
        paths.addStep(owner, project, values(plan, "Release", "QA", "Smoke test", parallelWith = head.id))

        paths.addColumn(owner, project, " Operate ", "After release")
        paths.updateColumn(owner, project, test.id, "Test", " ")
        paths.moveColumn(owner, project, test.id, up = true)
        assertEquals(
            listOf("Requirements processing", "Review", "Test", "Develop", "Release", "Operate"),
            paths.plan(project)!!.columns.map { it.name },
        )
        assertNull(paths.plan(project)!!.columns.first { it.id == test.id }.note)

        paths.deleteColumn(owner, project, test.id)
        val after = paths.plan(project)!!
        assertEquals(listOf("Requirements processing", "Review", "Develop", "Release", "Operate"), after.columns.map { it.name })
        assertEquals(listOf(0, 1, 2, 3, 4), after.columns.map { it.position })
        assertEquals(listOf("1" to "Smoke test"), after.steps.map { it.number to it.step.title }, "the parallel step in another phase stays, on its own")

        paths.deleteLane(owner, project, after.lanes.first { it.name == "QA" }.id)
        assertEquals(emptyList(), paths.plan(project)!!.steps)
        assertEquals(6, paths.plan(project)!!.lanes.size)
        assertFailsWith<ValidationException> { paths.addLane(owner, project, "", null) }
    }

    @Test
    fun `only owners and contributors change the map`() {
        val (owner, project, plan) = setup()
        val reviewer = users.create("Rita Reyes")
        fixtures.addMember(project, reviewer, MemberRole.REVIEWER)
        val step = paths.addStep(owner, project, values(plan, "Review", "Product", "Review"))
        assertFailsWith<AccessDeniedException> { paths.addStep(reviewer, project, values(plan, "Review", "Product", "x")) }
        assertFailsWith<AccessDeniedException> { paths.deleteStep(reviewer, project, step.id) }
        assertFailsWith<AccessDeniedException> { paths.addColumn(reviewer, project, "x", null) }
        assertFailsWith<AccessDeniedException> {
            paths.updateTargets(reviewer, project, paths.map(project)!!.rowVersion, listOf(TargetValues(step.id, null, null, null)))
        }
    }

    @Test
    fun `targets are saved together, empty means as today, a stale form is rejected`() {
        val (owner, project, plan) = setup()
        val head = paths.addStep(owner, project, values(plan, "Develop", "Development", "Build", work = 20, wait = 0))
        val side = paths.addStep(owner, project, values(plan, "Develop", "QA", "Test automation", work = 6, wait = 1, parallelWith = head.id))
        val sit = paths.addStep(owner, project, values(plan, "Test & harden", "QA", "SIT", work = 8, wait = 12))
        val version = paths.map(project)!!.rowVersion

        paths.updateTargets(
            owner,
            project,
            version,
            listOf(
                TargetValues(head.id, BigDecimal(4), null, " "),
                TargetValues(side.id, null, null, "Pairing with squads"),
                TargetValues(sit.id, BigDecimal(3), BigDecimal("2.04"), " Integration tests in squad pipelines "),
            ),
        )
        val after = paths.plan(project)!!
        val s = after.step(sit.id)!!.step
        assertEquals(
            Triple(BigDecimal("3.0"), BigDecimal("2.0"), "Integration tests in squad pipelines"),
            Triple(s.targetWorkDays, s.targetWaitDays, s.targetChange),
        )
        assertNull(after.step(head.id)!!.step.targetChange)
        // Build drops to 4 + 0, so the parallel test automation (6 + 1) is now the longest of the group.
        assertEquals(BigDecimal("12.0"), after.target.lead)
        assertEquals(BigDecimal("40.0"), after.current.lead)

        assertFailsWith<io.reqlith.exception.ConcurrentEditException> {
            paths.updateTargets(owner, project, version, listOf(TargetValues(sit.id, null, null, null)))
        }
        val fresh = paths.map(project)!!.rowVersion
        assertFailsWith<ValidationException> { paths.updateTargets(owner, project, fresh, listOf(TargetValues(sit.id, BigDecimal(-1), null, null))) }
        assertFailsWith<ValidationException> { paths.updateTargets(owner, project, fresh, listOf(TargetValues(sit.id, null, null, "x".repeat(501)))) }

        paths.updateTargets(owner, project, fresh, listOf(TargetValues(sit.id, null, null, null)))
        assertEquals(BigDecimal("27.0"), paths.plan(project)!!.target.lead, "a reset step counts as today again")
    }
}
