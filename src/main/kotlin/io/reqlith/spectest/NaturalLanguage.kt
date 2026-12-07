package io.reqlith.spectest

import org.antlr.v4.runtime.BailErrorStrategy
import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer

/**
 * Natural language in SpecTest (a Reqlith extension of 0.5): rule statements, `given` and `expect` lines, `check`
 * lines and the parts of if / then / else may be sentences. A line there that does not parse as formal SpecTest is
 * natural language; it is marked with [MARK] before lexing and becomes one TEXT token. Lines that look formal but
 * are not (they use comparison operators, or `path = value`) are still read as text, with a warning, so a typo in a
 * formal line does not go unnoticed. Column titles of a cases table may be words as well: a header cell that is not a
 * path is marked with [CELL_MARK] and becomes a CELL_TEXT token (up to the next `|`). Table rows stay formal.
 *
 * Works on the preprocessed text (P1–P3), whose line structure is fixed: sections at the margin, their content at
 * 2 spaces, block content at 4.
 */
internal object NaturalLanguage {
    const val MARK = '\uE000'
    const val CELL_MARK = '\uE001'

    private enum class Formal { EXPRESSION, ASSIGNMENT, PATH }

    class Marked(val text: String, val notes: List<Problem>)

    private val BLOCKS = setOf("given:", "when:", "expect:", "cases:")
    private val OPERATORS = Regex("""==|!=|>=|<=""")
    private val PATH_STATE = Regex("""^[a-z][\w-]*(\.[\w-]+)+(\[[\d*]])*\s+(exists|missing|changed|unchanged)\s*$""")
    private val PATH_ASSIGNMENT = Regex("""^[a-z][\w-]*(\.[\w\-\[\]*]+)*\s*=\s*\S""")

    fun mark(pre: Preprocessed): Marked {
        val lines = pre.text.removeSuffix("\n").split("\n").toMutableList()
        if (pre.text.isEmpty()) return Marked(pre.text, emptyList())
        val notes = mutableListOf<Problem>()
        var section = ""
        var block = ""
        var previousStatement = ""
        var headerSeen = false

        /** [column] is where the candidate starts in line [index]; [assignment]: a given line. */
        fun candidate(index: Int, column: Int, assignment: Boolean) {
            val line = lines[index]
            val text = line.substring(column)
            if (text.isBlank() || formal(text, if (assignment) Formal.ASSIGNMENT else Formal.EXPRESSION)) return
            lines[index] = line.substring(0, column) + MARK + text
            val looksFormal = if (assignment) PATH_ASSIGNMENT.containsMatchIn(text) else OPERATORS.containsMatchIn(" $text ") || PATH_STATE.matches(text.trim())
            if (looksFormal) {
                notes += Problem(
                    Pos(pre.originalLine(index + 1), column + 1, text.trimEnd().length),
                    "Read as natural language: this is not a valid formal ${if (assignment) "assignment (path = value)" else "statement"}",
                    severity = Severity.WARNING,
                )
            }
        }

        /** A statement line: whole, or the part after if / then / else (then and else only right after if / then). */
        fun statement(index: Int, indent: Int) {
            val content = lines[index].substring(indent)
            val keyword = listOf("if", "then", "else").firstOrNull { content.startsWith("$it ") }
            val nextIsThen =
                lines.getOrNull(index + 1)?.let { it.length > indent && it.substring(indent).startsWith("then ") && indentOf(it) == indent } == true
            val conditional = when (keyword) {
                "if" -> nextIsThen
                "then" -> previousStatement == "if"
                "else" -> previousStatement == "then"
                else -> false
            }
            previousStatement = if (conditional) keyword!! else ""
            candidate(index, if (conditional) indent + keyword!!.length + 1 else indent, assignment = false)
        }

        /** A cases header: cells between pipes ("||" separates inputs from outputs); words get [CELL_MARK]. */
        fun header(index: Int) {
            val line = StringBuilder(lines[index])
            val pipes = line.indices.filter { line[it] == '|' }
            // Cells between consecutive pipes, from the right so insertions do not move the cells still to do.
            pipes.zipWithNext().filter { (a, b) -> b > a + 1 }.reversed().forEach { (a, b) ->
                val cell = line.substring(a + 1, b)
                val start = a + 1 + (cell.length - cell.trimStart().length)
                if (cell.isNotBlank() && !formal(cell.trim(), Formal.PATH)) line.insert(start, CELL_MARK)
            }
            lines[index] = line.toString()
        }

        lines.indices.forEach { index ->
            val line = lines[index]
            val indent = indentOf(line)
            val content = line.substring(indent)
            when {
                indent == 0 -> {
                    section = content.substringBefore(' ')
                    block = ""
                    previousStatement = ""
                }

                indent == 2 && section in setOf("example", "probe") && content.substringBefore('#').trim() in BLOCKS -> {
                    block = content.substringBefore('#').trim()
                    previousStatement = ""
                    headerSeen = false
                }

                indent == 2 && section == "rule" -> statement(index, 2)

                indent == 2 && section == "probe" -> {
                    block = ""
                    if (content.startsWith("check ") && !content.startsWith("check rules ")) candidate(index, 8, assignment = false)
                }

                indent == 4 && block == "given:" -> candidate(index, 4, assignment = true)

                indent == 4 && block == "expect:" -> statement(index, 4)

                indent == 4 && block == "cases:" && !headerSeen -> {
                    headerSeen = true
                    header(index)
                }
            }
        }
        return Marked(lines.joinToString("\n") + "\n", notes)
    }

    private fun indentOf(line: String) = line.length - line.trimStart(' ').length

    /** Whether [text] lexes and parses as the formal construct [kind]. */
    private fun formal(text: String, kind: Formal): Boolean {
        var failed = false
        val errors = object : BaseErrorListener() {
            override fun syntaxError(r: Recognizer<*, *>?, o: Any?, line: Int, column: Int, msg: String?, e: RecognitionException?) {
                failed = true
            }
        }
        val lexer = SpecTestLexer(CharStreams.fromString(text)).apply {
            removeErrorListeners()
            addErrorListener(errors)
        }
        val parser = SpecTestParser(CommonTokenStream(lexer)).apply {
            removeErrorListeners()
            errorHandler = BailErrorStrategy()
        }
        val parsed = runCatching {
            when (kind) {
                Formal.EXPRESSION -> parser.formalExpression()
                Formal.ASSIGNMENT -> parser.formalAssignment()
                Formal.PATH -> parser.formalPath()
            }
        }.isSuccess
        return parsed && !failed
    }
}
