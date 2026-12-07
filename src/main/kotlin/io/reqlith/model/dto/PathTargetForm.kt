package io.reqlith.model.dto

import io.reqlith.exception.ValidationException
import io.reqlith.service.PathPlan
import io.reqlith.service.TargetValues
import java.math.BigDecimal
import java.util.UUID

/** The target state table as entered: one row per step, empty days mean "as today". */
data class PathTargetForm(val rowVersion: Int = 0, val targets: List<PathTargetRow> = emptyList()) {
    fun values(): List<TargetValues> = targets.filter { it.stepId != null }.map { it.values() }

    /** The entered row of a step, to show it again after a rejected save. */
    fun row(stepId: UUID): PathTargetRow? = targets.firstOrNull { it.stepId == stepId }

    /** This form with the [entered] rows of steps it has, e.g. the current map's form with a stale form's entries. */
    fun keeping(entered: PathTargetForm): PathTargetForm = copy(targets = targets.map { row -> entered.row(row.stepId!!) ?: row })

    companion object {
        fun of(plan: PathPlan): PathTargetForm = PathTargetForm(
            plan.map.rowVersion,
            plan.steps.map {
                PathTargetRow(
                    it.step.id,
                    it.step.targetWorkDays?.let(PathPlan::days).orEmpty(),
                    it.step.targetWaitDays?.let(PathPlan::days).orEmpty(),
                    it.step.targetChange.orEmpty(),
                )
            },
        )
    }
}

data class PathTargetRow(val stepId: UUID? = null, val work: String = "", val wait: String = "", val change: String = "") {
    fun values() = TargetValues(stepId!!, days(work, "Target work"), days(wait, "Target wait"), change)

    private fun days(text: String, label: String): BigDecimal? {
        val clean = text.trim().replace(',', '.').ifEmpty { return null }
        return clean.toBigDecimalOrNull() ?: throw ValidationException(null, "$label: enter days as a number, e.g. 3 or 0.5 (\"$text\")")
    }
}
