package io.reqlith.spectest

import java.math.BigDecimal

/**
 * The values a `vary` line checks (S9), when its bounds are numbers: without `step` both bounds and the middle,
 * with `step` every step from the lower bound up to the upper one. Null when a bound is a path or values are not
 * numbers; at most [LIMIT] values are listed.
 */
object ProbeValues {
    const val LIMIT = 50

    fun of(variation: Variation): List<String>? = when (variation) {
        is ListVariation -> variation.values.items.map { SpecFormatter.value(it) }

        is RangeVariation -> numbers(variation.low, variation.high, variation.step)

        is AroundVariation -> (variation.center as? NumberValue)?.let { center ->
            val low = NumberValue(center.decimal.subtract(variation.delta.decimal).toPlainString(), center.unit, center.at)
            val high = NumberValue(center.decimal.add(variation.delta.decimal).toPlainString(), center.unit, center.at)
            numbers(low, high, variation.step)
        }
    }

    private fun numbers(low: Operand, high: Operand, step: NumberValue?): List<String>? {
        if (low !is NumberValue || high !is NumberValue || low.decimal > high.decimal) return null
        val unit = low.unit?.let { " $it" }.orEmpty()
        val values = if (step == null || step.decimal.signum() <= 0) {
            listOf(low.decimal, low.decimal.add(high.decimal).divide(BigDecimal(2)), high.decimal).distinct()
        } else {
            generateSequence(low.decimal) { it.add(step.decimal) }.takeWhile { it <= high.decimal }.take(LIMIT + 1).toList()
        }
        return values.take(LIMIT).map { it.stripTrailingZeros().toPlainString() + unit } + if (values.size > LIMIT) listOf("…") else emptyList()
    }
}
