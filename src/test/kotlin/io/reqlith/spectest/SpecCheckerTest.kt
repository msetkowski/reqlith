package io.reqlith.spectest

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpecCheckerTest {
    private fun problems(body: String): List<Problem> {
        val analysis = SpecTest.analyze(SpecSamples.spec(body))
        assertTrue(analysis.document != null, "syntax errors: ${analysis.problems}")
        return analysis.problems
    }

    private fun rules(body: String) = problems(body).map { it.rule }

    @Test
    fun `S1 names are unique among rules and probes, and among examples`() {
        val found = problems(
            """
            rule r:
              a == 1
            probe r:
              vary a in [1]
              check a == 1
            example "E":
              when:
                go
              expect:
                a == 1
            example "E":
              when:
                go
              expect:
                a == 1
            """,
        )
        assertEquals(listOf("Rule and probe name r is used more than once", "Example name E is used more than once"), found.map { it.message })
        assertEquals(listOf(4, 12), found.map { it.line })
    }

    @Test
    fun `S2 check rules name rules of the document, with a suggestion for typos`() {
        val found = problems(
            """
            rule free-shipping:
              a == 1
            probe p:
              vary a in [1]
              check rules free-shiping, nothing
            """,
        )
        assertEquals(
            listOf(
                "free-shiping in check rules does not name a rule in this spec. Did you mean free-shipping?",
                "nothing in check rules does not name a rule in this spec",
            ),
            found.map { it.message },
        )
        assertEquals(listOf(6 to 15, 6 to 29), found.map { it.line to it.column })
    }

    @Test
    fun `requirements are covered by the spec, not by sections`() {
        val found = SpecTest.analyze("spec \"T\"\n  covers FR-01, discount-tiers\nrule r covers FR-02:\n  a == 1\n").problems
        assertEquals(
            listOf(
                "discount-tiers is not a requirement key: the spec covers requirements such as FR-01",
                "Sections no longer have covers: list the requirements on the spec line (spec \"…\" then covers FR-01, FR-02)",
            ),
            found.map { it.message },
        )
        assertEquals(
            listOf("FR-01", "discount-tiers"),
            SpecTest.parse("spec \"T\"\n  covers FR-01, discount-tiers\nrule r:\n  a == 1\n").document!!.covers.map {
                it.text
            },
        )
    }

    @Test
    fun `S3 changed and unchanged only in expect, cases and probe checks, never in rules or if conditions`() {
        val found = problems(
            """
            rule r:
              a changed
            example "E":
              when:
                go
              expect:
                b unchanged
                if c changed
                then d changed
            probe p:
              vary a in [1]
              check a changed
            """,
        )
        assertEquals(listOf("S3", "S3"), found.map { it.rule })
        assertTrue(found[0].message.endsWith("not allowed in a rule"))
        assertTrue(found[1].message.endsWith("not allowed in an if condition"))
    }

    @Test
    fun `S4 rows have as many cells as the header`() {
        val found = problems(
            """
            example "E":
              when:
                go
              cases:
                | a | b || c |
                | 1 | 2 || 3 |
                | 1 || 3 | 4 |
            """,
        )
        assertEquals("This row has 1 input and 2 output cells; the header has 2 and 1", found.single().message)
        assertEquals("S4", found.single().rule)
    }

    @Test
    fun `S5 placeholders name given paths or input columns, in probes also varied paths`() {
        val found = problems(
            """
            example "E":
              given:
                a = 1
              when:
                use <a> and <b> and <c>
              cases:
                | b || x |
                | 1 || 2 |
            probe p:
              when:
                try <cart.total> and <other>
              vary cart.total from 1 EUR to 2 EUR
              check x == 1
            """,
        )
        assertEquals(listOf("<c> is not set in given or a cases input column", "<other> is not set in given or vary"), found.map { it.message })
        assertEquals(listOf(6 to 25, 12 to 26), found.map { it.line to it.column })
    }

    @Test
    fun `S6 within only with == and !=, and the tolerance unit matches the compared values`() {
        assertEquals(
            listOf(
                "Tolerance 0.01 needs the unit EUR of the compared values (or % for a relative tolerance)",
                "Tolerance in kg does not match the compared values in EUR",
                "within is allowed only with == and !=",
            ),
            problems(
                """
                rule r:
                  total == 540 EUR within 0.01
                  total == 540 EUR within 1 kg
                  total >= 540 EUR within 1 EUR
                  total == 540 EUR within 1 %
                  total == other within 0.01
                """,
            ).map { it.message },
        )
    }

    @Test
    fun `S7 list paths only as function arguments or after in`() {
        val found = problems(
            """
            rule r:
              count(items[*]) > 0
              5 in items[*].price
              items[*].price > 0
              items[*] exists
            """,
        )
        assertEquals(listOf("S7", "S7"), found.map { it.rule })
        assertEquals(listOf(5, 6), found.map { it.line })
    }

    @Test
    fun `S9 probe bounds are numbers or paths with the same unit, steps are positive`() {
        val found = problems(
            """
            probe p:
              vary a from 1 EUR to 5 kg
              vary b from 5 to 1 step 0
              vary c around "x" by 1
              vary d around limit by 2 EUR step 1 EUR
              check a == 1
            """,
        )
        assertEquals(
            listOf(
                "Bounds and step must have the same unit, not EUR and kg",
                "from 5 is greater than to 1",
                "step must be greater than 0",
                "around needs a number or a path",
            ),
            found.map { it.message },
        )
        assertTrue(found.all { it.rule == "S9" })
    }

    @Test
    fun `S10 arithmetic and comparisons keep units apart`() {
        val found = problems(
            """
            rule r:
              speed == 5 km/h + 2 m/s
              total == 5 EUR
              5 EUR > 3 kg
              price * 2 == 10 EUR
              level in [1 kg, 2 g]
              max(1 EUR, 2 kg) > 0 EUR
            """,
        )
        assertEquals(listOf("Cannot add km/h and m/s", "Compares EUR with kg", "List mixes kg and g", "max mixes EUR and kg"), found.map { it.message })
        assertTrue(found.all { it.rule == "S10" })
    }

    @Test
    fun `functions are the built-ins with their arity, and a newer language version is a warning`() {
        assertEquals(
            listOf("Unknown function avg: use count, sum, abs, length, min, max", "abs takes exactly 1 argument", "min takes at least 1 argument"),
            problems("rule r:\n  avg(a) > 0\n  abs(a, b) > 0\n  min() > 0").map { it.message },
        )
        val warning = SpecTest.analyze("spec \"T\" version 0.6\nrule r:\n  a == 1\n").problems.single()
        assertEquals(Severity.WARNING, warning.severity)
        assertTrue(SpecTest.analyze("spec \"T\" version 0.5.2\nrule r:\n  a == 1\n").problems.isEmpty())
        assertTrue(SpecTest.analyze("spec \"T\" version 0.6\nrule r:\n  a == 1\n").isValid, "warnings do not make a document invalid")
    }

    @Test
    fun `the design's sample passes every check`() {
        assertEquals(emptyList(), rules(SpecSamples.CART.substringAfter("\n")))
    }
}
