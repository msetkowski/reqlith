package io.reqlith.spectest

/**
 * Normative preprocessing P1–P3 of SpecTest 0.5: CR LF becomes LF, a final LF is added, and lines with only spaces or
 * only a comment are removed. P4 (no TAB outside comments) is left to the lexer, whose errors are reported as P4.
 * [originalLine] maps a line of the preprocessed text back to the line the author wrote, for problem positions.
 */
class Preprocessed private constructor(val text: String, private val lineMap: IntArray, val originalLines: List<String>) {
    /** [line] is 1-based in the preprocessed text; past the end it points just after the last original line. */
    fun originalLine(line: Int): Int = lineMap.getOrElse(line - 1) { originalLines.size + 1 }

    /**
     * P4: tabs before the first "#" outside a string. A tab after "#" is in a comment, except on free-text lines
     * (intent, actions), where the lexer rejects it.
     */
    fun tabs(): List<Pos> = originalLines.withIndex().mapNotNull { (index, line) ->
        val tab = line.indexOf('\t')
        if (tab < 0 || isRemoved(index + 1)) return@mapNotNull null
        var inString = false
        var escaped = false
        for (i in 0 until tab) {
            val c = line[i]
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '#' -> return@mapNotNull null
            }
        }
        Pos(index + 1, tab + 1)
    }

    /** Original lines removed by P3 (blank or comment only). */
    fun isRemoved(originalLine: Int): Boolean = REMOVED.matches(originalLines.getOrElse(originalLine - 1) { "" })

    companion object {
        private val REMOVED = Regex(" *(#.*)?")

        fun of(source: String): Preprocessed {
            val normalized = source.replace("\r\n", "\n")
            val lines = normalized.removeSuffix("\n").let { if (it.isEmpty() && normalized.isEmpty()) emptyList() else it.split("\n") }
            val kept = lines.withIndex().filterNot { REMOVED.matches(it.value) }
            val text = kept.joinToString("") { it.value + "\n" }
            return Preprocessed(text, kept.map { it.index + 1 }.toIntArray(), lines)
        }
    }
}
