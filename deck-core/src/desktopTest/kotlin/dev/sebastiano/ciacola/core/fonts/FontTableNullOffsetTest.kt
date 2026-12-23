package dev.sebastiano.ciacola.core.fonts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tables that a valid font leaves out by writing 0 for their offset. Many Noto fonts do this for
 * the class tables of a chained context, and some have a GSUB table without any lookup.
 */
class FontTableNullOffsetTest {

    @Test
    fun `a chained context without backtrack and lookahead class tables puts every glyph in class 0`() {
        val subtable = SyntheticTtfBuilder.buildChainedFormat2Subtable(
            coverageBytes = SyntheticTtfBuilder.buildCoverageFormat1(listOf(5)),
            backClassDefBytes = ByteArray(0),
            inputClassDefBytes = SyntheticTtfBuilder.buildClassDefFormat1(startGlyph = 5, classValues = listOf(1)),
            lookClassDefBytes = ByteArray(0),
            backtrackClasses = listOf(0),
            firstInputClass = 1,
            remainingInputClasses = emptyList(),
            lookaheadClasses = listOf(0),
        ).withNullOffsetAt(4).withNullOffsetAt(8)

        val rule = onlyRule(lookupType = 6, subtable)

        assertMatchesEveryGlyph(rule.backtrack.single())
        assertMatchesEveryGlyph(rule.lookahead.single())
        assertEquals(listOf(5), assertIs<GlyphMatcher.ExplicitSet>(rule.input.single()).sortedGlyphs.toList())
    }

    @Test
    fun `a context without a class table puts every glyph in class 0`() {
        val subtable = SyntheticTtfBuilder.buildContextFormat2Subtable(
            coverageBytes = SyntheticTtfBuilder.buildCoverageFormat1(listOf(5)),
            classDefBytes = ByteArray(0),
            firstClass = 0,
            remainingClasses = listOf(0),
        ).withNullOffsetAt(4)

        val rule = onlyRule(lookupType = 5, subtable)

        assertEquals(listOf(5), assertIs<GlyphMatcher.ExplicitSet>(rule.input.first()).sortedGlyphs.toList())
        assertMatchesEveryGlyph(rule.input.last())
    }

    @Test
    fun `a substitution table without lookups is valid`() {
        val spec = SyntheticTtfBuilder.GsubSpec(features = listOf(SyntheticTtfBuilder.GsubFeatureSpec("liga", emptyList())))
        val inspection = inspectGsub(SyntheticTtfBuilder.buildGsubTable(spec).withNullOffsetAt(8))

        assertNull(inspection.parseError)
        assertEquals(0, inspection.gsub.lookupCount)
        assertEquals(setOf("liga"), inspection.gsub.featureTags)
        assertTrue(inspection.gsub.isClean)
    }

    @Test
    fun `a substitution table without any list is valid`() {
        val table = SyntheticTtfBuilder.buildGsubTable(SyntheticTtfBuilder.GsubSpec())
        val inspection = inspectGsub(table.withNullOffsetAt(4).withNullOffsetAt(6).withNullOffsetAt(8))

        assertNull(inspection.parseError)
        assertTrue(inspection.gsub.isClean)
    }

    private fun onlyRule(lookupType: Int, subtable: ByteArray): GsubRule {
        val spec = SyntheticTtfBuilder.GsubSpec(
            lookups = listOf(SyntheticTtfBuilder.GsubLookupSpec(lookupType = lookupType, rawSubtables = listOf(subtable))),
            features = listOf(SyntheticTtfBuilder.GsubFeatureSpec("ccmp", listOf(0))),
        )
        val inspection = inspectGsub(SyntheticTtfBuilder.buildGsubTable(spec))
        assertNull(inspection.parseError)
        return inspection.gsub.parsedLookups.single().rules.single()
    }

    private fun inspectGsub(table: ByteArray): FontTableInspection =
        FontTableInspector.inspect(SyntheticTtfBuilder.buildTtf(extraTables = mapOf("GSUB" to table)), useCache = false)

    private fun assertMatchesEveryGlyph(matcher: GlyphMatcher) {
        assertEquals(emptyList(), assertIs<GlyphMatcher.Complement>(matcher).excludedSortedGlyphs.toList())
    }

    /** This table with 0 as the 16-bit offset at byte [position]. */
    private fun ByteArray.withNullOffsetAt(position: Int): ByteArray =
        copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.BIG_ENDIAN).putShort(position, 0) }
}
