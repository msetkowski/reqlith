package io.reqlith.controller

import io.reqlith.model.dto.SpecCaseRowOut
import io.reqlith.model.dto.SpecCasesOut
import io.reqlith.model.dto.SpecColumnOut
import io.reqlith.model.dto.SpecExampleOut
import io.reqlith.model.dto.SpecLineOut
import io.reqlith.model.dto.SpecProbeOut
import io.reqlith.model.dto.SpecRuleOut
import io.reqlith.model.dto.SpecStructureOut
import io.reqlith.spectest.Assertion
import io.reqlith.spectest.Conditional
import io.reqlith.spectest.GivenLine
import io.reqlith.spectest.GivenText
import io.reqlith.spectest.NaturalText
import io.reqlith.spectest.SpecDocument
import io.reqlith.spectest.SpecFormatter
import io.reqlith.spectest.Statement
import io.reqlith.spectest.TraceRef

/** A parsed spec as parts an agent can turn into tests, printed line by line like the canonical text. */
internal object McpSpecView {
    fun of(document: SpecDocument): SpecStructureOut = SpecStructureOut(
        intent = document.intent,
        rules = document.rules.map { SpecRuleOut(it.name, keys(it.covers), it.statements.map(::line)) },
        examples = document.examples.map { example ->
            SpecExampleOut(
                example.name,
                keys(example.covers),
                example.given.map(::line),
                example.actions.map { it.text },
                example.expect.orEmpty().map(::line),
                example.cases?.let { cases ->
                    SpecCasesOut(
                        cases.inputs.map { SpecColumnOut(it.text, it.path?.text) },
                        cases.outputs.map { SpecColumnOut(it.text, it.path?.text) },
                        cases.rows.map { row -> SpecCaseRowOut(row.inputs.map(SpecFormatter::cell), row.outputs.map(SpecFormatter::cell), row.comment) },
                    )
                },
            )
        },
        probes = document.probes.map { probe ->
            SpecProbeOut(
                probe.name,
                keys(probe.covers),
                probe.given.map(::line),
                probe.actions.map { it.text },
                probe.vary.map(SpecFormatter::vary),
                probe.checks.map(SpecFormatter::check),
            )
        },
    )

    private fun keys(covers: List<TraceRef>) = covers.map { it.text }

    private fun line(given: GivenLine) = SpecLineOut(SpecFormatter.given(given), given is GivenText)

    private fun line(statement: Statement) = SpecLineOut(
        SpecFormatter.statement(statement),
        when (statement) {
            is Assertion -> statement.expression is NaturalText
            is Conditional -> listOfNotNull(statement.condition, statement.then, statement.otherwise).any { it is NaturalText }
        },
    )
}
