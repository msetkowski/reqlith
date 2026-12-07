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
    }
}
