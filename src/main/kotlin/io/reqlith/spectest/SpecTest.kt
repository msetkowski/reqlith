package io.reqlith.spectest

import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.Parser
import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer
import org.antlr.v4.runtime.Token
import org.antlr.v4.runtime.TokenStream

/** Where the header and the sections of a document are, as line ranges of its source (see [SpecTest.layout]). */
data class Layout(val header: IntRange, val sections: List<IntRange>)

/** Result of reading a document: the syntax tree when it parses, and every problem found. */
data class Analysis(val document: SpecDocument?, val problems: List<Problem>) {
    val errors: List<Problem> get() = problems.filter { it.severity == Severity.ERROR }

    val isValid: Boolean get() = document != null && errors.isEmpty()
}

/**
 * Entry point to the SpecTest 0.5 language: parsing with readable syntax errors, static semantics S1–S10,
 * canonical formatting and syntax highlighting.
 */
object SpecTest {
    const val LANGUAGE_VERSION = "0.5"

    internal const val TABS = "Tabs are not allowed outside comments: indent with spaces"

    /** Syntax only. Without syntax errors the document is returned; static semantics are not checked. */
    fun parse(source: String): Analysis {
        val pre = Preprocessed.of(source)
        // P4 first: a tab shifts every later token, so the parser's own errors would only confuse.
        pre.tabs().takeIf { it.isNotEmpty() }?.let { tabs -> return Analysis(null, tabs.map { Problem(it, TABS, "P4") }) }
        val marked = NaturalLanguage.mark(pre)
        val listener = Errors(pre)
        val lexer = SpecTestLexer(CharStreams.fromString(marked.text)).apply {
            removeErrorListeners()
            addErrorListener(listener)
        }
        val tokens = CommonTokenStream(lexer)
        val parser = SpecTestParser(tokens).apply {
            removeErrorListeners()
            addErrorListener(listener)
        }
        val tree = parser.document()
        if (listener.problems.isNotEmpty()) return Analysis(null, sorted(listener.problems + marked.notes))
        return Analysis(AstBuilder(pre, tokens).document(tree), sorted(marked.notes))
    }

    /** Syntax and static semantics (S1–S10). */
    fun analyze(source: String): Analysis {
        val parsed = parse(source)
        val document = parsed.document ?: return parsed
        return Analysis(document, sorted(parsed.problems + SpecChecker.check(document)))
    }

    private fun sorted(problems: List<Problem>) = problems.sortedWith(compareBy({ it.line }, { it.column }))

    /** The document in canonical layout; notes on table rows are kept, other trailing comments are not. */
    fun format(document: SpecDocument): String = SpecFormatter.format(document)

    /**
     * Lines (1-based, inclusive) of the header (spec line and intent) and of each section of a document parsed from
     * [source]. A range ends at the section's last line of content: blank and comment lines after it belong to no
     * range, so replacing a section keeps them.
     */
    fun layout(source: String, document: SpecDocument): Layout {
        val pre = Preprocessed.of(source)
        val starts = document.sections.map { it.at.line }
        fun lastContentLine(before: Int): Int {
            var line = before - 1
            while (line > 1 && pre.isRemoved(line)) line--
            return line
        }
        val ends = starts.drop(1).map { lastContentLine(it) } + lastContentLine(pre.originalLines.size + 1)
        return Layout(document.at.line..lastContentLine(starts.first()), starts.zip(ends) { start, end -> start..end })
    }

    /** The source as HTML with token classes, line by line in the author's layout (see [SpecHighlighter]). */
    fun highlight(source: String): String = SpecHighlighter.highlight(source)
}

/** Collects lexer and parser errors as [Problem]s with messages for people, at most one per line. */
private class Errors(private val pre: Preprocessed) : BaseErrorListener() {
    private val lineBreaks = setOf(SpecTestLexer.NL, SpecTestLexer.NL1, SpecTestLexer.NL2)

    val problems = mutableListOf<Problem>()

    override fun syntaxError(recognizer: Recognizer<*, *>, offendingSymbol: Any?, line: Int, charPositionInLine: Int, msg: String, e: RecognitionException?) {
        val problem = if (offendingSymbol is Token) {
            parserProblem(recognizer as Parser, offendingSymbol)
        } else {
            lexerProblem(line, charPositionInLine, msg)
        }
        if (problems.none { it.line == problem.line }) problems += problem
    }

    private fun lexerProblem(line: Int, column: Int, msg: String): Problem {
        val pos = Pos(pre.originalLine(line), column + 1)
        val text = msg.substringAfter("at: '", "").removeSuffix("'")
        return if (text.startsWith("\\t")) {
            Problem(pos, SpecTest.TABS, "P4")
        } else {
            Problem(pos, "Unexpected character '${text.take(1)}'")
        }
    }

    private fun parserProblem(parser: Parser, token: Token): Problem {
        val pos = Positions.of(pre, token)
        return when (token.type) {
            SpecTestLexer.TAB -> Problem(pos, SpecTest.TABS, "P4")

            SpecTestLexer.BAD_INDENT -> Problem(
                Pos(pos.line, 1, token.text.length - 1),
                "Indent with 2 spaces (section content) or 4 spaces (block content), not ${token.text.length - 1}",
            )

            else -> {
                val types = parser.expectedTokens.toList()
                val expected = types.map(::describe).distinct()
                // "A line indented by 2 spaces" says little when a whole block is missing: describe the section instead
                // (only for a token that starts a line; elsewhere "expected end of line" is the useful answer).
                val startsLine = token.tokenIndex > 0 && Positions.isLineBreak((parser.inputStream as TokenStream).get(token.tokenIndex - 1))
                val structure = structure(parser.context).takeIf { startsLine && types.isNotEmpty() && types.all { it in lineBreaks } }
                val hint = when {
                    structure != null -> ". $structure"
                    expected.isNotEmpty() && expected.size <= 4 -> ": expected ${expected.joinToString(" or ")}"
                    else -> ""
                }
                val what = if (token.type == Token.EOF) "The document ends too early" else "Unexpected ${describeFound(token)}"
                Problem(pos, what + hint)
            }
        }
    }

    private fun structure(context: ParserRuleContext?): String? = generateSequence(context) { it.parent as? ParserRuleContext }.firstNotNullOfOrNull {
        when (it) {
            is SpecTestParser.ExampleSectionContext -> "An example has an optional given:, then when:, then expect: or cases:"
            is SpecTestParser.ProbeSectionContext -> "A probe has optional given: and when:, then vary lines, then check lines"
            is SpecTestParser.RuleSectionContext -> "A rule has statements indented by 2 spaces"
            else -> null
        }
    }

    private fun describeFound(token: Token): String = when (token.type) {
        SpecTestLexer.NL -> "end of line"
        SpecTestLexer.NL1 -> "line indented by 2 spaces"
        SpecTestLexer.NL2 -> "line indented by 4 spaces"
        else -> "'${token.text}'"
    }

    private fun describe(type: Int): String = when (type) {
        Token.EOF -> "end of document"
        SpecTestLexer.NL -> "end of line"
        SpecTestLexer.NL1 -> "a line indented by 2 spaces"
        SpecTestLexer.NL2 -> "a line indented by 4 spaces"
        SpecTestLexer.FREE_TEXT -> "text"
        SpecTestLexer.IDENT, SpecTestLexer.PATH -> "a name or path"
        SpecTestLexer.SYMBOL -> "a symbol"
        SpecTestLexer.REQID -> "a requirement key"
        SpecTestLexer.STRING -> "a string"
        SpecTestLexer.NUMBER, SpecTestLexer.VERSION3 -> "a number"
        SpecTestLexer.MIXED_WORD, SpecTestLexer.UNIT_PATH -> "a unit"
        else -> SpecTestLexer.VOCABULARY.getLiteralName(type) ?: SpecTestLexer.VOCABULARY.getDisplayName(type)
    }
}
