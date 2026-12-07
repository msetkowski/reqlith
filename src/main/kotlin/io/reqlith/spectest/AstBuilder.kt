package io.reqlith.spectest

import io.reqlith.spectest.SpecTestParser.AdditiveContext
import io.reqlith.spectest.SpecTestParser.AndExpressionContext
import io.reqlith.spectest.SpecTestParser.ArithmeticContext
import io.reqlith.spectest.SpecTestParser.AroundVariationContext
import io.reqlith.spectest.SpecTestParser.AssertionL1Context
import io.reqlith.spectest.SpecTestParser.AssertionL2Context
import io.reqlith.spectest.SpecTestParser.BooleanValueContext
import io.reqlith.spectest.SpecTestParser.ChangeConditionContext
import io.reqlith.spectest.SpecTestParser.CheckExpressionContext
import io.reqlith.spectest.SpecTestParser.CheckInstructionContext
import io.reqlith.spectest.SpecTestParser.CheckRulesContext
import io.reqlith.spectest.SpecTestParser.ConditionContext
import io.reqlith.spectest.SpecTestParser.ConditionExpressionContext
import io.reqlith.spectest.SpecTestParser.ConditionalL1Context
import io.reqlith.spectest.SpecTestParser.ConditionalL2Context
import io.reqlith.spectest.SpecTestParser.ExistenceConditionContext
import io.reqlith.spectest.SpecTestParser.ExpressionContext
import io.reqlith.spectest.SpecTestParser.FunctionArithmeticContext
import io.reqlith.spectest.SpecTestParser.GivenBlockContext
import io.reqlith.spectest.SpecTestParser.ListContext
import io.reqlith.spectest.SpecTestParser.ListVariationContext
import io.reqlith.spectest.SpecTestParser.LiteralArithmeticContext
import io.reqlith.spectest.SpecTestParser.MembershipConditionContext
import io.reqlith.spectest.SpecTestParser.MultiplicativeContext
import io.reqlith.spectest.SpecTestParser.NotExpressionContext
import io.reqlith.spectest.SpecTestParser.NullValueContext
import io.reqlith.spectest.SpecTestParser.NumberValueContext
import io.reqlith.spectest.SpecTestParser.NumericValueContext
import io.reqlith.spectest.SpecTestParser.OrExpressionContext
import io.reqlith.spectest.SpecTestParser.ParenArithmeticContext
import io.reqlith.spectest.SpecTestParser.ParenExpressionContext
import io.reqlith.spectest.SpecTestParser.PathArithmeticContext
import io.reqlith.spectest.SpecTestParser.PathContext
import io.reqlith.spectest.SpecTestParser.ProbeValueContext
import io.reqlith.spectest.SpecTestParser.RangeVariationContext
import io.reqlith.spectest.SpecTestParser.RelationalConditionContext
import io.reqlith.spectest.SpecTestParser.ScalarValueContext
import io.reqlith.spectest.SpecTestParser.StatementL1Context
import io.reqlith.spectest.SpecTestParser.StatementL2Context
import io.reqlith.spectest.SpecTestParser.StringValueContext
import io.reqlith.spectest.SpecTestParser.SymbolValueContext
import io.reqlith.spectest.SpecTestParser.TableValueContext
import io.reqlith.spectest.SpecTestParser.TraceClauseContext
import io.reqlith.spectest.SpecTestParser.ValueContext
import io.reqlith.spectest.SpecTestParser.VariationContext
import io.reqlith.spectest.SpecTestParser.WhenBlockContext
import org.antlr.v4.runtime.BufferedTokenStream
import org.antlr.v4.runtime.Token

/** Turns an error-free parse tree into the [SpecDocument] syntax tree, with positions in the author's text. */
internal class AstBuilder(private val pre: Preprocessed, private val tokens: BufferedTokenStream) {

    fun document(ctx: SpecTestParser.DocumentContext): SpecDocument {
        val spec = ctx.specDeclaration()
        return SpecDocument(
            name = Strings.decode(spec.STRING().text),
            version = spec.versionNumber()?.text,
            intent = ctx.intentSection()?.FREE_TEXT().orEmpty().map { it.text.trimEnd() },
            sections = ctx.bodyElement().map { body ->
                body.ruleSection()?.let { r ->
                    RuleSection(r.identifier().text, covers(r.traceClause()), r.statementL1().map(::statement), pos(r.start))
                } ?: body.exampleSection()?.let { e ->
                    ExampleSection(
                        name = Strings.decode(e.STRING().text),
                        covers = covers(e.traceClause()),
                        given = given(e.givenBlock()),
                        actions = actions(e.whenBlock()),
                        expect = e.expectBlock()?.statementL2()?.map(::statement),
                        cases = e.casesBlock()?.let(::cases),
                        at = pos(e.start),
                    )
                } ?: body.probeSection().let { p ->
                    ProbeSection(
                        name = p.identifier().text,
                        covers = covers(p.traceClause()),
                        given = given(p.givenBlock()),
                        actions = actions(p.whenBlock()),
                        vary = p.varyInstruction().map { Vary(path(it.path()), variation(it.variation()), pos(it.start)) },
                        checks = p.checkInstruction().map(::check),
                        at = pos(p.start),
                    )
                }
            },
            at = pos(ctx.start),
            covers = spec.specCovers().flatMap { it.traceRef() }.map { TraceRef(it.text, it.identifier() == null, pos(it.start)) },
        )
    }

    private fun covers(ctx: TraceClauseContext?): List<TraceRef> = ctx?.traceRef().orEmpty().map {
        TraceRef(it.text, it.identifier() == null, pos(it.start))
    }

    private fun given(ctx: GivenBlockContext?): List<GivenLine> = ctx?.assignment().orEmpty().map {
        it.TEXT()?.let { text -> GivenText(text(text.symbol), pos(text.symbol, text.symbol.text.length - 1)) }
            ?: Assignment(path(it.path()), value(it.value()), pos(it.start))
    }

    private fun actions(ctx: WhenBlockContext?): List<Action> = ctx?.FREE_TEXT().orEmpty().map { Action(it.text.trimEnd(), pos(it.symbol)) }

    private fun cases(ctx: SpecTestParser.CasesBlockContext): CasesTable {
        val header = ctx.tableHeader()
        return CasesTable(
            inputs = header.inputs.headerCell().map(::column),
            outputs = header.outputs.headerCell().map(::column),
            rows = ctx.tableRow().map { row ->
                // The note is the comment after the closing "|", on the row's own line.
                val note = tokens.getHiddenTokensToRight(row.stop.tokenIndex).orEmpty()
                    .firstOrNull { it.type == SpecTestLexer.COMMENT }?.text?.removePrefix("#")?.trim()?.ifEmpty { null }
                CasesRow(row.inputs.tableValue().map(::cell), row.outputs.tableValue().map(::cell), note, pos(row.start))
            },
            at = pos(ctx.start),
        )
    }

    private fun column(ctx: SpecTestParser.HeaderCellContext): Column = ctx.CELL_TEXT()?.let {
        val text = text(it.symbol).trim()
        Column(text, null, pos(it.symbol, text.length))
    } ?: path(ctx.path()).let { Column(it.text, it, it.at) }

    private fun cell(ctx: TableValueContext): Value? = ctx.value()?.let(::value)

    private fun variation(ctx: VariationContext): Variation = when (ctx) {
        is RangeVariationContext -> RangeVariation(operand(ctx.low), operand(ctx.high), ctx.step?.let(::number))
        is AroundVariationContext -> AroundVariation(operand(ctx.center), number(ctx.delta), ctx.step?.let(::number))
        is ListVariationContext -> ListVariation(list(ctx.list()))
        else -> error("Unknown variation ${ctx.javaClass.simpleName}")
    }

    private fun operand(ctx: ProbeValueContext): Operand = ctx.scalarValue()?.let(::scalar) ?: path(ctx.path())

    private fun check(ctx: CheckInstructionContext): Check = when (ctx) {
        is CheckRulesContext -> CheckRules(ctx.identifier().map { Name(it.text, pos(it.start)) }, pos(ctx.start))
        is CheckExpressionContext -> CheckExpression(clause(ctx.clause()), pos(ctx.start))
        else -> error("Unknown check ${ctx.javaClass.simpleName}")
    }

    private fun statement(ctx: StatementL1Context): Statement = when (ctx) {
        is AssertionL1Context -> Assertion(clause(ctx.clause()), pos(ctx.start))
        is ConditionalL1Context -> Conditional(clause(ctx.cond), clause(ctx.thenE), ctx.elseE?.let(::clause), pos(ctx.start))
        else -> error("Unknown statement ${ctx.javaClass.simpleName}")
    }

    private fun statement(ctx: StatementL2Context): Statement = when (ctx) {
        is AssertionL2Context -> Assertion(clause(ctx.clause()), pos(ctx.start))
        is ConditionalL2Context -> Conditional(clause(ctx.cond), clause(ctx.thenE), ctx.elseE?.let(::clause), pos(ctx.start))
        else -> error("Unknown statement ${ctx.javaClass.simpleName}")
    }

    /** A formal expression or a sentence (TEXT starts with the natural-language mark, which is not part of the text). */
    private fun clause(ctx: SpecTestParser.ClauseContext): Expression =
        ctx.TEXT()?.let { NaturalText(text(it.symbol), pos(it.symbol, it.symbol.text.length - 1)) } ?: expression(ctx.expression())

    private fun text(token: Token) = token.text.drop(1).trimEnd()

    private fun expression(ctx: ExpressionContext): Expression = when (ctx) {
        is NotExpressionContext -> Not(expression(ctx.expression()), pos(ctx.start))
        is AndExpressionContext -> And(expression(ctx.expression(0)), expression(ctx.expression(1)), pos(ctx.start))
        is OrExpressionContext -> Or(expression(ctx.expression(0)), expression(ctx.expression(1)), pos(ctx.start))
        is ParenExpressionContext -> Parenthesized(expression(ctx.expression()), pos(ctx.start))
        is ConditionExpressionContext -> condition(ctx.condition())
        else -> error("Unknown expression ${ctx.javaClass.simpleName}")
    }

    private fun condition(ctx: ConditionContext): Expression = when (ctx) {
        is RelationalConditionContext ->
            Relational(arithmetic(ctx.left), ctx.relationalOperator().text, arithmetic(ctx.right), ctx.tolerance?.let(::number), pos(ctx.start))

        is MembershipConditionContext ->
            Membership(arithmetic(ctx.arithmetic()), ctx.NOT() != null, ctx.list()?.let(::list), ctx.path()?.let(::path), pos(ctx.start))

        is ExistenceConditionContext -> Existence(path(ctx.path()), ctx.EXISTS() != null, pos(ctx.start))

        is ChangeConditionContext -> Change(path(ctx.path()), ctx.CHANGED() != null, pos(ctx.start))

        else -> error("Unknown condition ${ctx.javaClass.simpleName}")
    }

    private fun arithmetic(ctx: ArithmeticContext): Arithmetic = when (ctx) {
        is MultiplicativeContext -> Binary(arithmetic(ctx.arithmetic(0)), if (ctx.STAR() != null) "*" else "/", arithmetic(ctx.arithmetic(1)), pos(ctx.start))
        is AdditiveContext -> Binary(arithmetic(ctx.arithmetic(0)), if (ctx.PLUS() != null) "+" else "-", arithmetic(ctx.arithmetic(1)), pos(ctx.start))
        is ParenArithmeticContext -> ParenthesizedArithmetic(arithmetic(ctx.arithmetic()), pos(ctx.start))
        is FunctionArithmeticContext -> ctx.functionCall().let { f -> Call(f.IDENT().text, f.arithmetic().map(::arithmetic), pos(f.start)) }
        is LiteralArithmeticContext -> scalar(ctx.scalarValue())
        is PathArithmeticContext -> path(ctx.path())
        else -> error("Unknown arithmetic ${ctx.javaClass.simpleName}")
    }

    private fun value(ctx: ValueContext): Value = ctx.scalarValue()?.let(::scalar) ?: list(ctx.list())

    private fun scalar(ctx: ScalarValueContext): Scalar = when (ctx) {
        is StringValueContext -> StringValue(ctx.STRING().text, pos(ctx.start))
        is NumberValueContext -> number(ctx.numericValue())
        is BooleanValueContext -> BooleanValue(ctx.TRUE() != null, pos(ctx.start))
        is SymbolValueContext -> SymbolValue(ctx.SYMBOL().text, pos(ctx.start))
        is NullValueContext -> NullValue(pos(ctx.start))
        else -> error("Unknown value ${ctx.javaClass.simpleName}")
    }

    private fun number(ctx: NumericValueContext): NumberValue = NumberValue(ctx.NUMBER().text, ctx.unit()?.text, pos(ctx.start))

    private fun list(ctx: ListContext): ListValue = ListValue(ctx.scalarValue().map(::scalar), pos(ctx.start))

    private fun path(ctx: PathContext): Path = Path(ctx.text, pos(ctx.start, ctx.text.length))

    private fun pos(token: Token, length: Int = token.text.length): Pos = Positions.of(pre, token, length)
}

internal object Positions {
    private val LINE_BREAKS = setOf(SpecTestLexer.NL, SpecTestLexer.NL1, SpecTestLexer.NL2, SpecTestLexer.BAD_INDENT)

    fun isLineBreak(token: Token): Boolean = token.type in LINE_BREAKS

    /**
     * A line break token also carries the next line's indentation, so it points at the first character after it;
     * a plain NL points at the end of its own line.
     */
    fun of(pre: Preprocessed, token: Token, length: Int = token.text.length): Pos = when {
        token.type == Token.EOF -> Pos(pre.originalLine(token.line), 1, 1)
        token.type != SpecTestLexer.NL && isLineBreak(token) -> Pos(pre.originalLine(token.line + 1), token.text.length, 1)
        else -> Pos(pre.originalLine(token.line), token.charPositionInLine + 1, length.coerceAtLeast(1))
    }
}

/** SpecTest string literals: `"…"` with \" \\ \n \r \t and \uXXXX escapes. */
internal object Strings {
    fun decode(literal: String): String {
        val body = literal.substring(1, literal.length - 1)
        val out = StringBuilder()
        var i = 0
        while (i < body.length) {
            val c = body[i]
            if (c != '\\') {
                out.append(c)
                i++
                continue
            }
            when (val e = body[i + 1]) {
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> out.append(body.substring(i + 2, i + 6).toInt(16).toChar()).also { i += 4 }
                else -> out.append(e)
            }
            i += 2
        }
        return out.toString()
    }

    fun encode(text: String): String = buildString {
        append('"')
        text.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
        append('"')
    }
}
