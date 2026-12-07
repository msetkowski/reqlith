package io.reqlith.service

import io.reqlith.spectest.AroundVariation
import io.reqlith.spectest.Assertion
import io.reqlith.spectest.Assignment
import io.reqlith.spectest.Change
import io.reqlith.spectest.CheckExpression
import io.reqlith.spectest.CheckRules
import io.reqlith.spectest.Conditional
import io.reqlith.spectest.ExampleSection
import io.reqlith.spectest.Existence
import io.reqlith.spectest.Expression
import io.reqlith.spectest.GivenLine
import io.reqlith.spectest.GivenText
import io.reqlith.spectest.ListVariation
import io.reqlith.spectest.Membership
import io.reqlith.spectest.NaturalText
import io.reqlith.spectest.ProbeSection
import io.reqlith.spectest.RangeVariation
import io.reqlith.spectest.Relational
import io.reqlith.spectest.RuleSection
import io.reqlith.spectest.Section
import io.reqlith.spectest.SpecFormatter
import io.reqlith.spectest.Statement
import io.reqlith.spectest.Strings

/*
 * Form model of the structure editor: one section of a spec as fields. A form is built from the syntax tree, read
 * back from submitted fields (indexed names such as given[3].path; gaps in the numbering are fine, so rows can be
 * added and removed in the browser without renumbering) and written as SpecTest lines. Each line remembers the field
 * it came from, so problems the parser reports for a line show next to that field.
 */

/** A `given` line: [kind] "value" (path = value) or "text" (a precondition in natural language). */
data class AssignmentRow(val path: String = "", val value: String = "", val kind: String = "value", val text: String = "") {
    val isBlank: Boolean get() = if (kind == "text") text.isBlank() else path.isBlank() && value.isBlank()

    fun line(): String = if (kind == "text") text.trim() else "${path.trim()} = ${value.trim()}"

    companion object {
        fun of(line: GivenLine): AssignmentRow = when (line) {
            is Assignment -> AssignmentRow(line.path.text, SpecFormatter.value(line.value))
            is GivenText -> AssignmentRow(kind = "text", text = line.text)
        }
    }
}

/**
 * A statement (rule, expect), or a probe check. [kind]: "assert" (left [op] right [within]), "if" (condition, then,
 * optional otherwise), "text" (natural language) or, for probe checks, "rules" (comma-separated rule names). With op
 * "expression", [left] holds a whole expression such as `a > 1 or b exists`. If / then / else parts may be formal
 * expressions or sentences: whatever does not parse as formal is read as natural language.
 */
data class StatementRow(
    val kind: String = "assert",
    val left: String = "",
    val op: String = "==",
    val right: String = "",
    val within: String = "",
    val condition: String = "",
    val then: String = "",
    val otherwise: String = "",
    val rules: String = "",
    val text: String = "",
) {
    val isBlank: Boolean get() = when (kind) {
        "if" -> condition.isBlank() && then.isBlank() && otherwise.isBlank()
        "rules" -> rules.isBlank()
        "text" -> text.isBlank()
        else -> left.isBlank() && right.isBlank()
    }

    /** The assertion (or sentence) as SpecTest text. */
    fun expression(): String = if (kind == "text") {
        text.trim()
    } else {
        when (op) {
            "expression" -> left.trim()
            in UNARY -> "${left.trim()} $op"
            else -> "${left.trim()} $op ${right.trim()}" + (if (op in TOLERANT && within.isNotBlank()) " within ${within.trim()}" else "")
        }
    }

    companion object {
        val OPERATORS = listOf("==", "!=", ">=", "<=", ">", "<", "in", "not in", "exists", "missing", "changed", "unchanged", "expression")
        val UNARY = setOf("exists", "missing", "changed", "unchanged")
        val TOLERANT = setOf("==", "!=")

        fun of(statement: Statement): StatementRow = when (statement) {
            is Assertion -> of(statement.expression)

            is Conditional -> StatementRow(
                kind = "if",
                condition = SpecFormatter.expression(statement.condition),
                then = SpecFormatter.expression(statement.then),
                otherwise = statement.otherwise?.let(SpecFormatter::expression).orEmpty(),
            )
        }

        fun of(expression: Expression): StatementRow = when (expression) {
            is Relational -> StatementRow(
                left = SpecFormatter.arithmetic(expression.left),
                op = expression.operator,
                right = SpecFormatter.arithmetic(expression.right),
                within = expression.tolerance?.let(SpecFormatter::value).orEmpty(),
            )

            is Membership -> StatementRow(
                left = SpecFormatter.arithmetic(expression.operand),
                op = if (expression.negated) "not in" else "in",
                right = expression.list?.let(SpecFormatter::value) ?: expression.path!!.text,
            )

            is Existence -> StatementRow(left = expression.path.text, op = if (expression.exists) "exists" else "missing")

            is Change -> StatementRow(left = expression.path.text, op = if (expression.changed) "changed" else "unchanged")

            is NaturalText -> StatementRow(kind = "text", text = expression.text)

            else -> StatementRow(left = SpecFormatter.expression(expression), op = "expression")
        }
    }
}

/** [form]: "range" (from a to b), "around" (around a by b) or "list" (in a); [step] optional for the first two. */
data class VaryRow(val path: String = "", val form: String = "range", val a: String = "", val b: String = "", val step: String = "") {
    val isBlank: Boolean get() = path.isBlank() && a.isBlank() && b.isBlank()

    fun variation(): String = when (form) {
        "around" -> "around ${a.trim()} by ${b.trim()}" + step()
        "list" -> "in ${a.trim()}"
        else -> "from ${a.trim()} to ${b.trim()}" + step()
    }

    private fun step() = if (step.isBlank()) "" else " step ${step.trim()}"
}

/** A row of a cases table; an empty cell is the wildcard `*`. */
data class CasesRowForm(val inputs: List<String>, val outputs: List<String>, val note: String = "") {
    val isBlank: Boolean get() = (inputs + outputs).all { it.isBlank() || it.trim() == "*" } && note.isBlank()
}

data class CasesForm(val inputs: List<String>, val outputs: List<String>, val rows: List<CasesRowForm>)

/**
 * One section as fields. [statements] are a rule's statements, an example's expect lines or a probe's checks;
 * an example has [cases] instead of expect lines when it is a table.
 */
data class SectionForm(
    val kind: String,
    val name: String = "",
    val covers: String = "",
    val given: List<AssignmentRow> = emptyList(),
    val actions: List<String> = emptyList(),
    val statements: List<StatementRow> = emptyList(),
    val cases: CasesForm? = null,
    val vary: List<VaryRow> = emptyList(),
) {
    /** One line of section text and the form field it came from (e.g. "given[2]", "name"). */
    data class Line(val text: String, val field: String)

    /** Missing parts the parser would only report vaguely, by field. */
    fun missing(): Map<String, String> = buildMap {
        if (name.isBlank()) {
            put("name", if (kind == "example") "Give the example a title" else "Give the $kind a name, e.g. free-shipping")
        } else if (kind != "example" && !IDENTIFIER.matches(name.trim())) {
            put("name", "Use a lower-case name such as discount-tiers: letters, digits, - and _, starting with a letter")
        }
        val statementRows = statements.filterNot { it.isBlank }
        when (kind) {
            "rule" -> if (statementRows.isEmpty()) put("statements", "Add at least one statement")

            "example" -> {
                if (actions.none { it.isNotBlank() }) put("actions", "Add at least one action")
                if (cases == null && statementRows.isEmpty()) put("statements", "Add at least one expected result")
                if (cases != null) {
                    if (cases.inputs.none { it.isNotBlank() } || cases.outputs.none { it.isNotBlank() }) {
                        put("cases", "A table needs at least one input and one output column")
                    } else if (cases.rows.none { !it.isBlank }) {
                        put("cases", "Add at least one row")
                    }
                }
            }

            "probe" -> {
                if (vary.none { !it.isBlank }) put("vary", "Add at least one vary line")
                if (statementRows.isEmpty()) put("statements", "Add at least one check")
            }
        }
    }

    fun lines(): List<Line> = buildList {
        val head = when (kind) {
            "example" -> "example ${Strings.encode(name.trim())}"
            else -> "$kind ${name.trim()}"
        }
        val coverList = covers.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        add(Line(head + (if (coverList.isEmpty()) "" else " covers " + coverList.joinToString(", ")) + ":", "name"))
        val givenRows = given.withIndex().filterNot { it.value.isBlank }
        if (givenRows.isNotEmpty()) {
            add(Line("  given:", "given"))
            givenRows.forEach { (i, row) -> add(Line("    ${row.line()}", "given[$i]")) }
        }
        val actionRows = actions.withIndex().filter { it.value.isNotBlank() }
        if (actionRows.isNotEmpty()) {
            add(Line("  when:", "actions"))
            actionRows.forEach { (i, text) -> add(Line("    ${text.trim()}", "actions[$i]")) }
        }
        vary.withIndex().filterNot { it.value.isBlank }.forEach { (i, row) -> add(Line("  vary ${row.path.trim()} ${row.variation()}", "vary[$i]")) }
        val statementRows = statements.withIndex().filterNot { it.value.isBlank }
        when (kind) {
            "rule" -> statementRows.forEach { (i, row) -> statement(row, "  ", "statements[$i]") }

            "probe" -> statementRows.forEach { (i, row) ->
                add(Line(if (row.kind == "rules") "  check rules ${row.rules.trim()}" else "  check ${row.expression()}", "statements[$i]"))
            }

            else -> if (cases == null) {
                add(Line("  expect:", "statements"))
                statementRows.forEach { (i, row) -> statement(row, "    ", "statements[$i]") }
            } else {
                add(Line("  cases:", "cases"))
                val inputs = cases.inputs.map { it.trim() }
                val outputs = cases.outputs.map { it.trim() }
                add(Line("    | ${inputs.joinToString(" | ")} || ${outputs.joinToString(" | ")} |", "cases.header"))
                cases.rows.withIndex().filterNot { it.value.isBlank }.forEach { (i, row) ->
                    fun cells(values: List<String>) = values.joinToString(" | ") { it.trim().ifEmpty { "*" } }
                    val note = row.note.trim().let { if (it.isEmpty()) "" else "  # $it" }
                    add(Line("    | ${cells(row.inputs)} || ${cells(row.outputs)} |$note", "cases.rows[$i]"))
                }
            }
        }
    }

    private fun MutableList<Line>.statement(row: StatementRow, indent: String, field: String) {
        if (row.kind == "if") {
            add(Line("${indent}if ${row.condition.trim()}", field))
            add(Line("${indent}then ${row.then.trim()}", field))
            if (row.otherwise.isNotBlank()) add(Line("${indent}else ${row.otherwise.trim()}", field))
        } else {
            add(Line(indent + row.expression(), field))
        }
    }

    companion object {
        val KINDS = setOf("rule", "example", "probe")

        /** Rule and probe names (SpecTest identifiers). */
        private val IDENTIFIER = Regex("[a-z][a-zA-Z0-9]*([-_][a-zA-Z0-9]+)*")

        fun of(section: Section): SectionForm {
            val covers = section.covers.joinToString(", ") { it.text }
            return when (section) {
                is RuleSection -> SectionForm("rule", section.name, covers, statements = section.statements.map(StatementRow::of))

                is ExampleSection -> SectionForm(
                    "example",
                    section.name,
                    covers,
                    given = section.given.map(AssignmentRow::of),
                    actions = section.actions.map { it.text },
                    statements = section.expect.orEmpty().map(StatementRow::of),
                    cases = section.cases?.let { table ->
                        CasesForm(
                            table.inputs.map { it.text },
                            table.outputs.map { it.text },
                            table.rows.map { row ->
                                CasesRowForm(
                                    row.inputs.map { it?.let(SpecFormatter::value) ?: "*" },
                                    row.outputs.map { it?.let(SpecFormatter::value) ?: "*" },
                                    row.comment.orEmpty(),
                                )
                            },
                        )
                    },
                )

                is ProbeSection -> SectionForm(
                    "probe",
                    section.name,
                    covers,
                    given = section.given.map(AssignmentRow::of),
                    actions = section.actions.map { it.text },
                    vary = section.vary.map { v ->
                        when (val variation = v.variation) {
                            is RangeVariation -> VaryRow(
                                v.path.text,
                                "range",
                                SpecFormatter.arithmetic(variation.low),
                                SpecFormatter.arithmetic(variation.high),
                                variation.step?.let(SpecFormatter::value).orEmpty(),
                            )

                            is AroundVariation -> VaryRow(
                                v.path.text,
                                "around",
                                SpecFormatter.arithmetic(variation.center),
                                SpecFormatter.value(variation.delta),
                                variation.step?.let(SpecFormatter::value).orEmpty(),
                            )

                            is ListVariation -> VaryRow(v.path.text, "list", SpecFormatter.value(variation.values))
                        }
                    },
                    statements = section.checks.map { check ->
                        when (check) {
                            is CheckRules -> StatementRow(kind = "rules", rules = check.names.joinToString(", ") { it.text })
                            is CheckExpression -> StatementRow.of(check.expression)
                        }
                    },
                )
            }
        }

        /** Reads submitted fields; [mode] "cases" makes an example a table. */
        fun from(kind: String, params: Map<String, String>): SectionForm {
            fun p(name: String) = params[name].orEmpty()
            fun indices(prefix: String) = params.keys.mapNotNull { key ->
                if (key.startsWith("$prefix[")) key.substring(prefix.length + 1).substringBefore(']').toIntOrNull() else null
            }.distinct().sorted()
            val cases = if (kind == "example" && p("mode") == "cases") {
                val inputColumns = indices("cases.inputs")
                val outputColumns = indices("cases.outputs")
                CasesForm(
                    inputColumns.map { p("cases.inputs[$it]") },
                    outputColumns.map { p("cases.outputs[$it]") },
                    indices("cases.rows").map { i ->
                        CasesRowForm(
                            inputColumns.map { p("cases.rows[$i].in[$it]") },
                            outputColumns.map { p("cases.rows[$i].out[$it]") },
                            p("cases.rows[$i].note"),
                        )
                    },
                )
            } else {
                null
            }
            return SectionForm(
                kind = kind,
                name = p("name"),
                covers = p("covers"),
                given = indices("given").map {
                    AssignmentRow(p("given[$it].path"), p("given[$it].value"), p("given[$it].kind").ifEmpty { "value" }, p("given[$it].text"))
                },
                actions = indices("actions").map { p("actions[$it]") },
                statements = indices("statements").map { i ->
                    fun f(field: String) = p("statements[$i].$field")
                    StatementRow(
                        f("kind").ifEmpty {
                            "assert"
                        },
                        f("left"), f("op").ifEmpty { "==" }, f("right"), f("within"), f("condition"), f("then"), f("otherwise"), f("rules"),
                        f("text"),
                    )
                },
                cases = cases,
                vary = indices("vary").map {
                    VaryRow(p("vary[$it].path"), p("vary[$it].form").ifEmpty { "range" }, p("vary[$it].a"), p("vary[$it].b"), p("vary[$it].step"))
                },
            )
        }
    }
}
