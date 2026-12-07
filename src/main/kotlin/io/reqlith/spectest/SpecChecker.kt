package io.reqlith.spectest

/**
 * Static semantics S1–S10 of SpecTest 0.5 on a parsed document. S8 and S11 define meaning only (what `missing` means,
 * when rules apply as invariants), so there is nothing to check for them.
 *
 * Units (S6, S9, S10) are known only from literals: a path has no known unit, so comparisons with paths are never
 * reported. Units match when they are written the same; there are no conversions (km/h is not m/s).
 */
internal object SpecChecker {
    /** Built-in functions and how many arguments they take. */
    val FUNCTIONS = mapOf("count" to 1..1, "sum" to 1..1, "abs" to 1..1, "length" to 1..1, "min" to 1..Int.MAX_VALUE, "max" to 1..Int.MAX_VALUE)

    fun check(document: SpecDocument): List<Problem> = Checks(document).run().sortedWith(compareBy({ it.line }, { it.column }))
}

private class Checks(private val document: SpecDocument) {
    private val problems = mutableListOf<Problem>()
    private val ruleNames = document.rules.map { it.name }.toSet()

    fun run(): List<Problem> {
        version()
        specCovers()
        uniqueNames()
        document.sections.forEach { section ->
            section.covers.firstOrNull()?.let {
                problems += Problem(it.at, "Sections no longer have covers: list the requirements on the spec line (spec \"…\" then covers FR-01, FR-02)")
            }
            when (section) {
                is RuleSection -> section.statements.forEach { statement(it, changeAllowed = false, where = "a rule") }
                is ExampleSection -> example(section)
                is ProbeSection -> probe(section)
            }
        }
        return problems
    }

    private fun specCovers() {
        document.covers.filterNot { it.isRequirement }.forEach {
            problems += Problem(it.at, "${it.text} is not a requirement key: the spec covers requirements such as FR-01")
        }
    }

    private fun version() {
        val version = document.version ?: return
        if (version != SpecTest.LANGUAGE_VERSION && !version.startsWith(SpecTest.LANGUAGE_VERSION + ".")) {
            problems += Problem(document.at, "Written for SpecTest $version; Reqlith reads SpecTest ${SpecTest.LANGUAGE_VERSION}", severity = Severity.WARNING)
        }
    }

    // S1
    private fun uniqueNames() {
        fun duplicates(sections: List<Section>, kind: String) {
            val seen = mutableSetOf<String>()
            sections.forEach { if (!seen.add(it.name)) problems += Problem(it.at, "$kind name ${it.name} is used more than once", "S1") }
        }
        duplicates(document.sections.filter { it is RuleSection || it is ProbeSection }, "Rule and probe")
        duplicates(document.examples, "Example")
    }

    // S2
    private fun ruleRef(name: String, at: Pos, where: String) {
        if (name in ruleNames) return
        val suggestion = ruleNames.filter { distance(it, name) <= 2 }.minByOrNull { distance(it, name) }
        problems += Problem(at, "$name in $where does not name a rule in this spec" + (suggestion?.let { ". Did you mean $it?" } ?: ""), "S2")
    }

    private fun example(section: ExampleSection) {
        section.given.forEach(::assignment)
        section.expect?.forEach { statement(it, changeAllowed = true, where = "expect") }
        val cases = section.cases
        if (cases != null) {
            (cases.inputs + cases.outputs).mapNotNull { it.path }.forEach { singlePath(it, "a table column") }
            cases.rows.forEach { row ->
                // S4
                if (row.inputs.size != cases.inputs.size || row.outputs.size != cases.outputs.size) {
                    problems += Problem(
                        row.at,
                        "This row has ${row.inputs.size} input and ${row.outputs.size} output cells; " +
                            "the header has ${cases.inputs.size} and ${cases.outputs.size}",
                        "S4",
                    )
                }
            }
        }
        placeholders(
            section.actions,
            section.given.filterIsInstance<Assignment>().map {
                it.path.text
            } + cases?.inputs.orEmpty().map { it.text },
            "given or a cases input column",
        )
    }

    private fun probe(section: ProbeSection) {
        section.given.forEach(::assignment)
        section.vary.forEach { vary ->
            singlePath(vary.path, "vary")
            variation(vary)
        }
        // Varied paths are inputs of a probe, like given values.
        placeholders(section.actions, section.given.filterIsInstance<Assignment>().map { it.path.text } + section.vary.map { it.path.text }, "given or vary")
        section.checks.forEach { check ->
            when (check) {
                is CheckRules -> check.names.forEach { ruleRef(it.text, it.at, "check rules") }
                is CheckExpression -> expression(check.expression, changeAllowed = true, where = "check")
            }
        }
    }

    private fun assignment(line: GivenLine) {
        val assignment = line as? Assignment ?: return
        singlePath(assignment.path, "given")
        (assignment.value as? ListValue)?.let(::listUnits)
    }

    // S5
    private fun placeholders(actions: List<Action>, known: List<String>, source: String) {
        actions.forEach { action ->
            action.placeholders.forEach { (path, column) ->
                if (path !in known) {
                    problems += Problem(Pos(action.at.line, action.at.column + column - 1, path.length + 2), "<$path> is not set in $source", "S5")
                }
            }
        }
    }

    // S9
    private fun variation(vary: Vary) {
        when (val v = vary.variation) {
            is RangeVariation -> {
                bound(v.low, "from")
                bound(v.high, "to")
                v.step?.let(::positive)
                sameUnits(listOfNotNull(v.low as? NumberValue, v.high as? NumberValue, v.step), vary.at)
                val low = v.low as? NumberValue
                val high = v.high as? NumberValue
                if (low != null && high != null && low.decimal > high.decimal) {
                    problems += Problem(low.at, "from ${low.number} is greater than to ${high.number}", "S9")
                }
            }

            is AroundVariation -> {
                bound(v.center, "around")
                if (v.delta.decimal.signum() < 0) problems += Problem(v.delta.at, "by must not be negative", "S9")
                v.step?.let(::positive)
                sameUnits(listOfNotNull(v.center as? NumberValue, v.delta, v.step), vary.at)
            }

            is ListVariation -> listUnits(v.values)
        }
    }

    private fun bound(operand: Operand, keyword: String) {
        when (operand) {
            is Path -> singlePath(operand, keyword)
            is NumberValue -> Unit
            else -> problems += Problem(operand.at, "$keyword needs a number or a path", "S9")
        }
    }

    private fun positive(step: NumberValue) {
        if (step.decimal.signum() <= 0) problems += Problem(step.at, "step must be greater than 0", "S9")
    }

    private fun sameUnits(values: List<NumberValue>, at: Pos) {
        val units = values.map { it.unit.orEmpty() }.distinct()
        if (units.size >
            1
        ) {
            problems += Problem(at, "Bounds and step must have the same unit, not ${units.joinToString(" and ") { it.ifEmpty { "none" } }}", "S9")
        }
    }

    // S7: a path with [*] yields a list
    private fun singlePath(path: Path, where: String) {
        if (path.isMulti) problems += Problem(path.at, "${path.text} yields a list, which is not allowed in $where: use it in a function or after \"in\"", "S7")
    }

    private fun statement(statement: Statement, changeAllowed: Boolean, where: String) {
        when (statement) {
            is Assertion -> expression(statement.expression, changeAllowed, where)

            is Conditional -> {
                expression(statement.condition, changeAllowed = false, where = "an if condition")
                expression(statement.then, changeAllowed, where)
                statement.otherwise?.let { expression(it, changeAllowed, where) }
            }
        }
    }

    private fun expression(expression: Expression, changeAllowed: Boolean, where: String) {
        when (expression) {
            is Not -> expression(expression.operand, changeAllowed, where)

            is And -> listOf(expression.left, expression.right).forEach { expression(it, changeAllowed, where) }

            is Or -> listOf(expression.left, expression.right).forEach { expression(it, changeAllowed, where) }

            is Parenthesized -> expression(expression.inner, changeAllowed, where)

            is Relational -> relational(expression)

            is Membership -> {
                // A list-valued path (S7) is what "in" expects, so expression.path is not checked.
                val unit = unit(expression.operand)
                expression.list?.let { list ->
                    listUnits(list)
                    val itemUnit = list.items.filterIsInstance<NumberValue>().firstOrNull()?.unit.orEmpty()
                    if (unit != null && list.items.any { it is NumberValue } && unit != itemUnit) {
                        problems += Problem(expression.at, "Compares ${show(unit)} with a list in ${show(itemUnit)}", "S10")
                    }
                }
            }

            is Existence -> singlePath(expression.path, "exists or missing")

            is Change -> {
                singlePath(expression.path, "changed or unchanged")
                if (!changeAllowed) {
                    problems += Problem(
                        expression.at,
                        "${if (expression.changed) "changed" else "unchanged"} compares the state before and after the actions, so it is not allowed in $where",
                        "S3",
                    )
                }
            }

            // Natural language is read by people, not checked.
            is NaturalText -> Unit
        }
    }

    private fun relational(r: Relational) {
        val left = unit(r.left)
        val right = unit(r.right)
        if (left != null && right != null && left != right) {
            problems += Problem(r.at, "Compares ${show(left)} with ${show(right)}", "S10")
        }
        val tolerance = r.tolerance ?: return
        // S6
        if (r.operator != "==" && r.operator != "!=") {
            problems += Problem(tolerance.at, "within is allowed only with == and !=", "S6")
            return
        }
        val toleranceUnit = tolerance.unit.orEmpty()
        val compared = left ?: right
        if (toleranceUnit != "%" && compared != null && compared != toleranceUnit) {
            problems += Problem(
                tolerance.at,
                if (toleranceUnit.isEmpty()) {
                    "Tolerance ${tolerance.number} needs the unit ${show(compared)} of the compared values (or % for a relative tolerance)"
                } else {
                    "Tolerance in ${show(toleranceUnit)} does not match the compared values in ${show(compared)}"
                },
                "S6",
            )
        }
    }

    private fun listUnits(list: ListValue) {
        val units = list.items.filterIsInstance<NumberValue>().map { it.unit.orEmpty() }.distinct()
        if (units.size > 1) problems += Problem(list.at, "List mixes ${units.joinToString(" and ") { show(it) }}", "S10")
    }

    /**
     * Unit of a numeric expression as far as literals tell: "" for a plain number, null when unknown (paths,
     * products of units, non-numeric values). Reports S10 for sums of different units and S7 for list paths.
     */
    private fun unit(arithmetic: Arithmetic, asArgument: Boolean = false): String? = when (arithmetic) {
        is NumberValue -> arithmetic.unit.orEmpty()

        is Scalar -> null

        is Path -> null.also { if (!asArgument) singlePath(arithmetic, "a calculation or comparison") }

        is ParenthesizedArithmetic -> unit(arithmetic.inner)

        is Binary -> {
            val left = unit(arithmetic.left)
            val right = unit(arithmetic.right)
            when (arithmetic.operator) {
                "+", "-" -> {
                    if (left != null && right != null && left != right) {
                        problems +=
                            Problem(arithmetic.at, "Cannot ${if (arithmetic.operator == "+") "add" else "subtract"} ${show(left)} and ${show(right)}", "S10")
                    }
                    left ?: right
                }

                // A plain factor keeps the unit; anything else would be a compound unit, which is not tracked.
                "*" -> if (left == "") {
                    right
                } else if (right == "") {
                    left
                } else {
                    null
                }

                else -> if (right == "") left else null
            }
        }

        is Call -> call(arithmetic)
    }

    private fun call(call: Call): String? {
        val arity = SpecChecker.FUNCTIONS[call.function]
        if (arity == null) {
            problems += Problem(call.at, "Unknown function ${call.function}: use ${SpecChecker.FUNCTIONS.keys.joinToString(", ")}")
        } else if (call.arguments.size !in arity) {
            val expected = if (arity.last == Int.MAX_VALUE) "at least ${arity.first}" else "exactly ${arity.first}"
            problems += Problem(call.at, "${call.function} takes $expected argument${if (arity.first == 1) "" else "s"}")
        }
        val units = call.arguments.map { unit(it, asArgument = true) }
        return when (call.function) {
            "count", "length" -> ""

            "min", "max" -> {
                val known = units.filterNotNull().distinct()
                if (known.size > 1) problems += Problem(call.at, "${call.function} mixes ${known.joinToString(" and ") { show(it) }}", "S10")
                known.firstOrNull()
            }

            else -> units.firstOrNull()
        }
    }

    private fun show(unit: String) = unit.ifEmpty { "a plain number" }

    private fun distance(a: String, b: String): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var previous = row[0]
            row[0] = i
            for (j in 1..b.length) {
                val current = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, previous + if (a[i - 1] == b[j - 1]) 0 else 1)
                previous = current
            }
        }
        return row[b.length]
    }
}
