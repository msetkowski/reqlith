package io.reqlith.spectest

/*
 * Syntax tree of a SpecTest 0.5 document. Literals keep the text the author wrote (numbers, strings), so the formatter
 * reproduces them exactly. Every node has the position it starts at; positions are ignored by equality, so two trees
 * compare by content (the formatter's round trip relies on it).
 */

/**
 * [covers]: the requirements the whole spec verifies (`covers` lines after the spec declaration). Sections no longer
 * cover requirements; their own [Section.covers] is only read from old texts and reported by the checker.
 */
data class SpecDocument(
    val name: String,
    val version: String?,
    val intent: List<String>,
    val sections: List<Section>,
    val at: Pos,
    val covers: List<TraceRef> = emptyList(),
) {
    val rules: List<RuleSection> get() = sections.filterIsInstance<RuleSection>()
    val examples: List<ExampleSection> get() = sections.filterIsInstance<ExampleSection>()
    val probes: List<ProbeSection> get() = sections.filterIsInstance<ProbeSection>()
}

/** A `covers` entry: a requirement key (REQ-101, FR-01), or (in old section clauses) the name of a rule. */
data class TraceRef(val text: String, val isRequirement: Boolean, val at: Pos)

sealed interface Section {
    /** The rule or probe identifier, or the example's title. */
    val name: String

    /** "rule", "example" or "probe", as written. */
    val kind: String get() = when (this) {
        is RuleSection -> "rule"
        is ExampleSection -> "example"
        is ProbeSection -> "probe"
    }
    val covers: List<TraceRef>
    val at: Pos
}

data class RuleSection(override val name: String, override val covers: List<TraceRef>, val statements: List<Statement>, override val at: Pos) : Section

/** An example is a scenario (with [expect]) or a table (with [cases]); exactly one of them is set. */
data class ExampleSection(
    override val name: String,
    override val covers: List<TraceRef>,
    val given: List<GivenLine>,
    val actions: List<Action>,
    val expect: List<Statement>?,
    val cases: CasesTable?,
    override val at: Pos,
) : Section

data class ProbeSection(
    override val name: String,
    override val covers: List<TraceRef>,
    val given: List<GivenLine>,
    val actions: List<Action>,
    val vary: List<Vary>,
    val checks: List<Check>,
    override val at: Pos,
) : Section

/** A `given` line: an assignment, or a precondition in natural language. */
sealed interface GivenLine {
    val at: Pos
}

data class Assignment(val path: Path, val value: Value, override val at: Pos) : GivenLine

/** A precondition in natural language (Reqlith extension, see NaturalLanguage). */
data class GivenText(val text: String, override val at: Pos) : GivenLine

/** A `when` line: free text that may contain `<path>` placeholders. */
data class Action(val text: String, val at: Pos) {
    /** Placeholders with the column (1-based, within the line) where each starts. */
    val placeholders: List<Pair<String, Int>>
        get() = PLACEHOLDER.findAll(text).map { it.groupValues[1] to it.range.first + 1 }.toList()

    companion object {
        private val PLACEHOLDER = Regex("<([^<>\\s]+)>")
    }
}

data class CasesTable(val inputs: List<Column>, val outputs: List<Column>, val rows: List<CasesRow>, val at: Pos)

/** A cases column: a [path], or (when [path] is null) a title in natural language (Reqlith extension). */
data class Column(val text: String, val path: Path?, val at: Pos) {
    val isTitle: Boolean get() = path == null
}

/** A null cell is the wildcard `*` (input: not set, output: not checked); [comment] is a trailing note without "#". */
data class CasesRow(val inputs: List<Value?>, val outputs: List<Value?>, val comment: String?, val at: Pos)

data class Vary(val path: Path, val variation: Variation, val at: Pos)

sealed interface Variation

/** [low] and [high] are scalar values or paths. */
data class RangeVariation(val low: Operand, val high: Operand, val step: NumberValue?) : Variation

data class AroundVariation(val center: Operand, val delta: NumberValue, val step: NumberValue?) : Variation

data class ListVariation(val values: ListValue) : Variation

sealed interface Check {
    val at: Pos
}

data class CheckRules(val names: List<Name>, override val at: Pos) : Check

data class CheckExpression(val expression: Expression, override val at: Pos) : Check

/** An identifier with its position (rule names in `check rules`). */
data class Name(val text: String, val at: Pos)

sealed interface Statement {
    val at: Pos
}

data class Assertion(val expression: Expression, override val at: Pos) : Statement

data class Conditional(val condition: Expression, val then: Expression, val otherwise: Expression?, override val at: Pos) : Statement

// ------------------------------------------------------------------ expressions

sealed interface Expression {
    val at: Pos
}

/** A statement, check or if / then / else part in natural language (Reqlith extension, see NaturalLanguage). */
data class NaturalText(val text: String, override val at: Pos) : Expression

data class Not(val operand: Expression, override val at: Pos) : Expression

data class And(val left: Expression, val right: Expression, override val at: Pos) : Expression

data class Or(val left: Expression, val right: Expression, override val at: Pos) : Expression

/** Parentheses the author wrote are kept, so formatting never changes the meaning or the look of an expression. */
data class Parenthesized(val inner: Expression, override val at: Pos) : Expression

data class Relational(val left: Arithmetic, val operator: String, val right: Arithmetic, val tolerance: NumberValue?, override val at: Pos) : Expression

/** `x in [..]`, `x not in [..]`, or membership in a list held by a path. Exactly one of [list] and [path] is set. */
data class Membership(val operand: Arithmetic, val negated: Boolean, val list: ListValue?, val path: Path?, override val at: Pos) : Expression

data class Existence(val path: Path, val exists: Boolean, override val at: Pos) : Expression

data class Change(val path: Path, val changed: Boolean, override val at: Pos) : Expression

// ------------------------------------------------------------------ arithmetic

sealed interface Arithmetic {
    val at: Pos
}

data class Binary(val left: Arithmetic, val operator: String, val right: Arithmetic, override val at: Pos) : Arithmetic

data class ParenthesizedArithmetic(val inner: Arithmetic, override val at: Pos) : Arithmetic

data class Call(val function: String, val arguments: List<Arithmetic>, override val at: Pos) : Arithmetic

/** An operand of arithmetic or a probe bound: a scalar literal or a path. */
sealed interface Operand : Arithmetic

data class Path(val text: String, override val at: Pos) : Operand {
    /** `items[*]` yields a list (S7). */
    val isMulti: Boolean get() = text.contains("[*]")
}

// ------------------------------------------------------------------ values

sealed interface Value {
    val at: Pos
}

sealed interface Scalar :
    Value,
    Operand

/** [literal] is the string as written, including quotes and escapes. */
data class StringValue(val literal: String, override val at: Pos) : Scalar

/** [number] as written ("-0.50"); [unit] such as "EUR", "%", "km/h". */
data class NumberValue(val number: String, val unit: String?, override val at: Pos) : Scalar {
    val decimal: java.math.BigDecimal get() = java.math.BigDecimal(number)
}

data class BooleanValue(val value: Boolean, override val at: Pos) : Scalar

/** GOLD, EUR, NEW_ORDER. */
data class SymbolValue(val symbol: String, override val at: Pos) : Scalar

data class NullValue(override val at: Pos) : Scalar

data class ListValue(val items: List<Scalar>, override val at: Pos) : Value
