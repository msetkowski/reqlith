package io.reqlith.controller

import io.reqlith.service.PathPlan
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode

/** Path to production values for templates (`@pathFormat`): days as written, bar widths in percent. */
@Component("pathFormat")
class PathFormat {
    fun days(value: BigDecimal?): String = PathPlan.days(value)

    /** [part] of [whole] in percent, 0–100; 0 when there is no whole. */
    fun pct(part: BigDecimal?, whole: BigDecimal?): String {
        if (part == null || whole == null || whole.signum() == 0) return "0"
        return part.multiply(BigDecimal(100)).divide(whole, 1, RoundingMode.HALF_UP).min(BigDecimal(100)).max(BigDecimal.ZERO).toPlainString()
    }

    /** "−4", "+2", "0": a change in days. */
    fun delta(value: BigDecimal?): String = when {
        value == null || value.signum() == 0 -> "0"
        value.signum() < 0 -> "−" + PathPlan.days(value.negate())
        else -> "+" + PathPlan.days(value)
    }
}
