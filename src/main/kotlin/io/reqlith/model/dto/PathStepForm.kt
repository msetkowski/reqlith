package io.reqlith.model.dto

import io.reqlith.exception.ValidationException
import io.reqlith.service.PathPlan
import io.reqlith.service.PlannedStep
import io.reqlith.service.StepValues
import java.math.BigDecimal
import java.util.UUID

/** The step editor of the path map, as entered: days stay text until they are read. */
data class PathStepForm(
    val id: UUID? = null,
    val title: String = "",
    val columnId: UUID? = null,
    val laneId: UUID? = null,
    val automated: Boolean = false,
    val workDays: String = "",
    val waitDays: String = "",
    val waitReason: String = "",
    val environment: String = "",
    val bottleneck: Boolean = false,
    val parallelWith: UUID? = null,
) {
    fun values(): StepValues = StepValues(
        columnId = columnId ?: throw ValidationException("columnId", "Choose a phase"),
        laneId = laneId ?: throw ValidationException("laneId", "Choose a team"),
        title = title,
        automated = automated,
        workDays = days(workDays, "workDays", "Work"),
        waitDays = days(waitDays, "waitDays", "Wait"),
        waitReason = waitReason,
        environment = environment,
        bottleneck = bottleneck,
        parallelWith = parallelWith,
    )

    private fun days(text: String, field: String, label: String): BigDecimal =
        text.trim().replace(',', '.').ifEmpty { "0" }.toBigDecimalOrNull() ?: throw ValidationException(field, "$label: enter days as a number, e.g. 3 or 0.5")

    companion object {
        fun of(planned: PlannedStep): PathStepForm = planned.step.let {
            PathStepForm(
                it.id, it.title, it.columnId, it.laneId, it.automated, PathPlan.days(it.workDays), PathPlan.days(it.waitDays),
                it.waitReason.orEmpty(), it.environment.orEmpty(), it.bottleneck, it.parallelWith,
            )
        }
    }
}
