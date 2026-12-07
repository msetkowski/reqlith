package io.reqlith.spectest

/**
 * Canonical text of a document: two-space indentation steps, one blank line between sections, single spaces around
 * operators, aligned table columns. Parsing the output gives the same tree, so formatting never changes meaning.
 * Parentheses are printed only where the tree has [Parenthesized] nodes; trees built in code must add them where
 * precedence (not > and > or, * / > + -) needs them.
 */
internal object SpecFormatter {
    private const val I1 = "  "
    private const val I2 = "    "

    fun format(document: SpecDocument): String = buildString {
        append(header(document))
        document.sections.forEach { append('\n').append(section(it)) }
    }

    /** The spec line and the intent, with a line break at the end. */
    fun header(document: SpecDocument): String = buildString {
        append("spec ").append(Strings.encode(document.name))
        document.version?.let { append(" version ").append(it) }
        append('\n')
        if (document.covers.isNotEmpty()) append(I1).append("covers ").append(document.covers.joinToString(", ") { it.text }).append('\n')
        if (document.intent.isNotEmpty()) {
            append("\nintent:\n")
            document.intent.forEach { append(I1).append(it).append('\n') }
        }
    }

    /** One section, with a line break at the end. */
    fun section(section: Section): String = buildString {
        when (section) {
            is RuleSection -> rule(section)
            is ExampleSection -> example(section)
            is ProbeSection -> probe(section)
        }
    }

    private fun StringBuilder.rule(rule: RuleSection) {
        head("rule ${rule.name}", rule.covers)
        rule.statements.forEach { statement(it, I1) }
    }

    private fun StringBuilder.example(example: ExampleSection) {
        head("example ${Strings.encode(example.name)}", example.covers)
        given(example.given)
        actions(example.actions)
        example.expect?.let { statements ->
            append(I1).append("expect:\n")
            statements.forEach { statement(it, I2) }
        }
        example.cases?.let { cases(it) }
    }

    private fun StringBuilder.probe(probe: ProbeSection) {
        head("probe ${probe.name}", probe.covers)
        given(probe.given)
        actions(probe.actions)
        probe.vary.forEach { append(I1).append(vary(it)).append('\n') }
        probe.checks.forEach { append(I1).append(check(it)).append('\n') }
    }

    fun vary(vary: Vary): String = "vary " + vary.path.text + " " + variation(vary.variation)

    fun check(check: Check): String = "check " + when (check) {
        is CheckRules -> "rules " + check.names.joinToString(", ") { it.text }
        is CheckExpression -> expression(check.expression)
    }

    /** A statement on one line; a conditional as "if … then … else …". */
    fun statement(statement: Statement): String = when (statement) {
        is Assertion -> expression(statement.expression)

        is Conditional -> "if ${expression(statement.condition)} then ${expression(statement.then)}" +
            statement.otherwise?.let { " else ${expression(it)}" }.orEmpty()
    }

    private fun StringBuilder.head(title: String, covers: List<TraceRef>) {
        append(title)
        if (covers.isNotEmpty()) append(" covers ").append(covers.joinToString(", ") { it.text })
        append(":\n")
    }

    private fun StringBuilder.given(given: List<GivenLine>) {
        if (given.isEmpty()) return
        append(I1).append("given:\n")
        given.forEach { append(I2).append(given(it)).append('\n') }
    }

    /** One given line: an assignment or plain text. */
    fun given(line: GivenLine): String = when (line) {
        is Assignment -> line.path.text + " = " + value(line.value)
        is GivenText -> line.text
    }

    private fun StringBuilder.actions(actions: List<Action>) {
        if (actions.isEmpty()) return
        append(I1).append("when:\n")
        actions.forEach { append(I2).append(it.text).append('\n') }
    }

    private fun StringBuilder.cases(cases: CasesTable) {
        append(I1).append("cases:\n")
        val header = cases.inputs.map { it.text } to cases.outputs.map { it.text }
        val rows = cases.rows.map { row -> row.inputs.map(::cell) to row.outputs.map(::cell) }
        val all = listOf(header) + rows
        fun widths(side: (Pair<List<String>, List<String>>) -> List<String>): List<Int> {
            val columns = all.maxOf { side(it).size }
            return (0 until columns).map { c -> all.maxOf { side(it).getOrNull(c)?.length ?: 0 } }
        }
        val inputWidths = widths { it.first }
        val outputWidths = widths { it.second }
        fun line(cells: Pair<List<String>, List<String>>) = "| " +
            cells.first.mapIndexed { i, c -> c.padEnd(inputWidths[i]) }.joinToString(" | ") + " || " +
            cells.second.mapIndexed { i, c -> c.padEnd(outputWidths[i]) }.joinToString(" | ") + " |"
        append(I2).append(line(header)).append('\n')
        cases.rows.zip(rows).forEach { (row, cells) ->
            append(I2).append(line(cells))
            row.comment?.let { append("  # ").append(it) }
            append('\n')
        }
    }

    /** A cases table cell; "*" is any value. */
    fun cell(value: Value?): String = value?.let(::value) ?: "*"

    private fun StringBuilder.statement(statement: Statement, indent: String) {
        when (statement) {
            is Assertion -> append(indent).append(expression(statement.expression)).append('\n')

            is Conditional -> {
                append(indent).append("if ").append(expression(statement.condition)).append('\n')
                append(indent).append("then ").append(expression(statement.then)).append('\n')
                statement.otherwise?.let { append(indent).append("else ").append(expression(it)).append('\n') }
            }
        }
    }

    private fun variation(variation: Variation): String = when (variation) {
        is RangeVariation -> "from ${arithmetic(variation.low)} to ${arithmetic(variation.high)}" + step(variation.step)
        is AroundVariation -> "around ${arithmetic(variation.center)} by ${value(variation.delta)}" + step(variation.step)
        is ListVariation -> "in ${value(variation.values)}"
    }

    private fun step(step: NumberValue?) = step?.let { " step ${value(it)}" }.orEmpty()

    fun expression(expression: Expression): String = when (expression) {
        is Not -> "not ${expression(expression.operand)}"

        is And -> "${expression(expression.left)} and ${expression(expression.right)}"

        is Or -> "${expression(expression.left)} or ${expression(expression.right)}"

        is Parenthesized -> "(${expression(expression.inner)})"

        is Relational -> "${arithmetic(expression.left)} ${expression.operator} ${arithmetic(expression.right)}" +
            expression.tolerance?.let { " within ${value(it)}" }.orEmpty()

        is Membership -> arithmetic(expression.operand) + (if (expression.negated) " not in " else " in ") +
            (expression.list?.let(::value) ?: expression.path!!.text)

        is Existence -> "${expression.path.text} ${if (expression.exists) "exists" else "missing"}"

        is Change -> "${expression.path.text} ${if (expression.changed) "changed" else "unchanged"}"

        is NaturalText -> expression.text
    }

    fun arithmetic(arithmetic: Arithmetic): String = when (arithmetic) {
        is Binary -> "${arithmetic(arithmetic.left)} ${arithmetic.operator} ${arithmetic(arithmetic.right)}"
        is ParenthesizedArithmetic -> "(${arithmetic(arithmetic.inner)})"
        is Call -> "${arithmetic.function}(${arithmetic.arguments.joinToString(", ") { arithmetic(it) }})"
        is Path -> arithmetic.text
        is Scalar -> value(arithmetic)
    }

    fun value(value: Value): String = when (value) {
        is StringValue -> value.literal
        is NumberValue -> value.number + value.unit?.let { " $it" }.orEmpty()
        is BooleanValue -> value.value.toString()
        is SymbolValue -> value.symbol
        is NullValue -> "null"
        is ListValue -> value.items.joinToString(", ", "[", "]") { value(it) }
    }
}
