package io.reqlith.spectest

/** A position in the text as the author wrote it (1-based line and column). Positions never take part in equality. */
class Pos(val line: Int, val column: Int, val length: Int = 1) {
    override fun equals(other: Any?): Boolean = other is Pos

    override fun hashCode(): Int = 0

    override fun toString(): String = "$line:$column"
}

enum class Severity { ERROR, WARNING }

/**
 * A syntax or static-semantics problem. [rule] names the rule of SpecTest 0.5 that is broken ("P4", "S1" … "S10"),
 * or is null for plain syntax errors.
 */
data class Problem(val pos: Pos, val message: String, val rule: String? = null, val severity: Severity = Severity.ERROR) {
    val line: Int get() = pos.line
    val column: Int get() = pos.column
}
