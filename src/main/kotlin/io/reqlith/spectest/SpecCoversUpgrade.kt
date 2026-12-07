package io.reqlith.spectest

/**
 * Moves requirement links from sections to the spec (Reqlith, 2026-12): requirement keys from every section's
 * `covers` go to a `covers` line after the spec declaration, and section `covers` clauses (rule names included) are
 * removed. Only the clauses are cut out of their header lines, so comments and layout stay as written.
 */
object SpecCoversUpgrade {
    /** The upgraded text, or null when there is nothing to move or the text does not parse. */
    fun upgrade(source: String): String? {
        val document = SpecTest.parse(source).document ?: return null
        val clauses = document.sections.filter { it.covers.isNotEmpty() }
        if (clauses.isEmpty()) return null
        val lines = source.replace("\r\n", "\n").removeSuffix("\n").split("\n").toMutableList()
        clauses.forEach { section ->
            val line = section.covers.first().at.line
            val text = lines[line - 1]
            val first = section.covers.first().at.column - 1
            val last = section.covers.last().let { it.at.column - 1 + it.text.length }
            // The keyword is the last "covers" before the first entry (a title before it may contain the word).
            val keyword = text.lastIndexOf("covers", first)
            val start = text.substring(0, keyword).trimEnd().length
            lines[line - 1] = text.substring(0, start) + text.substring(last)
        }
        val keys = (document.covers + clauses.flatMap { it.covers }).filter { it.isRequirement }.map { it.text }.distinct()
        val existing = document.covers.isNotEmpty()
        if (keys.isNotEmpty()) {
            val line = "  covers ${keys.joinToString(", ")}"
            // An existing spec-level list (first covers line) is replaced by the merged one.
            if (existing) {
                lines[document.covers.first().at.line - 1] = line
            } else {
                lines.add(document.at.line, line)
            }
        }
        return lines.joinToString("\n") + "\n"
    }
}
