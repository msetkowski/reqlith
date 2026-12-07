package io.reqlith.model.dto

import io.reqlith.model.entity.VerificationSpec
import io.reqlith.spectest.SpecDocument

/** A verification spec in the project's list: [document] is null while the text has syntax errors. */
data class VerificationRow(val spec: VerificationSpec, val document: SpecDocument?) {
    /** "3 rules · 1 example · 0 probes", or null while the text has syntax errors. */
    val sections: String? get() = document?.let { d ->
        listOf(d.rules.size to "rule", d.examples.size to "example", d.probes.size to "probe")
            .joinToString(" · ") { (count, kind) -> "$count $kind" + if (count == 1) "" else "s" }
    }

    /** Requirement keys named in `covers` clauses, in order of first mention. */
    val requirementKeys: List<String> get() = document?.sections.orEmpty().flatMap { it.covers }.filter { it.isRequirement }.map { it.text }.distinct()
}
