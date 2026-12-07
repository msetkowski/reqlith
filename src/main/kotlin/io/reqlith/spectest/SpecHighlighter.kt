package io.reqlith.spectest

import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.Token
import org.springframework.web.util.HtmlUtils

/**
 * Syntax highlighting from the real lexer, so colors always agree with the parser. The output has exactly the
 * author's lines and characters (HTML-escaped), wrapped in spans with these classes:
 * `tk-kw` keywords, `tk-str` strings, `tk-num` numbers, `tk-sym` symbols and units, `tk-req` requirement keys,
 * `tk-op` operators, `tk-com` comments, `tk-ph` `<path>` placeholders in actions, `tk-text` natural language. Text that does not lex is left plain.
 */
internal object SpecHighlighter {
    // Ranges follow the declaration order in SpecTestLexer.g4: section headers and keywords, then operators.
    private val KEYWORDS = (SpecTestLexer.INTENT..SpecTestLexer.BY).toSet()
    private val OPERATORS = (SpecTestLexer.EQ..SpecTestLexer.SLASH).toSet()
    private val PLACEHOLDER = Regex("<[^<>\\s]+>")

    fun highlight(source: String): String {
        val pre = Preprocessed.of(source)
        val lexer = SpecTestLexer(CharStreams.fromString(NaturalLanguage.mark(pre).text)).apply { removeErrorListeners() }
        val byLine = lexer.allTokens.filterNot { Positions.isLineBreak(it) }.groupBy { it.line }
        var kept = 0
        return pre.originalLines.withIndex().joinToString("\n") { (index, line) ->
            when {
                !pre.isRemoved(index + 1) -> line(line, byLine[++kept].orEmpty())
                line.isBlank() -> line
                else -> line.substringBefore('#') + span("tk-com", line.substring(line.indexOf('#')))
            }
        }
    }

    private fun line(line: String, tokens: List<Token>): String = buildString {
        var column = 0
        tokens.sortedBy { it.charPositionInLine }.forEach { token ->
            val start = token.charPositionInLine
            if (start < column || start >= line.length) return@forEach
            append(escape(line.substring(column, start)))
            // A TEXT token starts with the natural-language mark, which is not in the author's line.
            val length = if (token.type == SpecTestLexer.TEXT || token.type == SpecTestLexer.CELL_TEXT) token.text.length - 1 else token.text.length
            val end = (start + length).coerceAtMost(line.length)
            val text = line.substring(start, end)
            when (token.type) {
                SpecTestLexer.FREE_TEXT -> append(placeholders(text))
                SpecTestLexer.TEXT, SpecTestLexer.CELL_TEXT -> append(span("tk-text", text))
                else -> append(classOf(token.type)?.let { span(it, text) } ?: escape(text))
            }
            column = end
        }
        append(escape(line.substring(column.coerceAtMost(line.length))))
    }

    private fun classOf(type: Int): String? = when (type) {
        in KEYWORDS -> "tk-kw"
        in OPERATORS -> "tk-op"
        SpecTestLexer.STRING -> "tk-str"
        SpecTestLexer.NUMBER, SpecTestLexer.VERSION3 -> "tk-num"
        SpecTestLexer.SYMBOL, SpecTestLexer.MIXED_WORD, SpecTestLexer.UNIT_PATH, SpecTestLexer.PERCENT -> "tk-sym"
        SpecTestLexer.REQID -> "tk-req"
        SpecTestLexer.COMMENT -> "tk-com"
        else -> null
    }

    private fun placeholders(text: String): String {
        var last = 0
        return buildString {
            PLACEHOLDER.findAll(text).forEach {
                append(escape(text.substring(last, it.range.first))).append(span("tk-ph", it.value))
                last = it.range.last + 1
            }
            append(escape(text.substring(last)))
        }
    }

    private fun span(cls: String, text: String) = """<span class="$cls">${escape(text)}</span>"""

    private fun escape(text: String) = HtmlUtils.htmlEscape(text)
}
