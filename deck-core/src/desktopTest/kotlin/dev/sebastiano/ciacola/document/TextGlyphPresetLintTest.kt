package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TextGlyphPresetLintTest {

    private fun issuesFor(build: String, text: String = "Title"): List<DocumentIssue> {
        val json = """
            {
              "format": 1, "id": "glyphs", "title": "Glyphs",
              "stage": { "width": 1920, "height": 1080 },
              "slides": [{
                "id": "s1", "title": "One",
                "beats": [{}, {}],
                "nodes": [{
                  "id": "s1:title",
                  "frame": { "x": 160, "y": 300, "w": 1600, "h": 240 },
                  "text": { "value": "$text", "size": 160, "lineHeight": 190 },
                  "builds": [$build]
                }]
              }]
            }
        """.trimIndent()
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json))
        return DeckDocumentCodec.validate(decoded.document)
    }

    private fun List<DocumentIssue>.codes(): Set<String> = mapTo(linkedSetOf()) { it.code }

    @Test
    fun `glyph presets are registered with their arguments`() {
        val expected = mapOf(
            TextGlyphPresetDeclarations.OUTLINE_DRAW to listOf("strokeColor", "strokeWidth", "trace", "fillAt"),
            TextGlyphPresetDeclarations.AURORA_FILL to listOf("colors", "speed", "scale", "fadeIn", "fadeOut", "seamless", "fade"),
            TextGlyphPresetDeclarations.HAIRLINE_BUILD to listOf("distance", "revealPadding", "fadeWindow"),
        )
        for ((id, args) in expected) {
            val decl = BuildEffectRegistry.Standard.find(id)
            assertTrue(decl != null, "$id must be in the standard registry")
            assertEquals(args, decl.args.map { it.name }, id)
            assertEquals(setOf(NodeKind.Text), decl.supportedNodeKinds, id)
            assertTrue(decl.supportsPieceDelivery, id)
            assertTrue(id in MotionPresetDeclarations.ids, "$id must be a motion preset")
        }
        assertTrue(BuildEffectRegistry.Standard.find(TextGlyphPresetDeclarations.AURORA_FILL)!!.isEmphasis)
        // Movement presets are still all there, before the glyph presets.
        assertEquals(MotionPresetDeclarations.RISE, MotionPresetDeclarations.all.first().id)
    }

    @Test
    fun `valid glyph builds lint clean`() {
        val issues = issuesFor(
            """
            { "kind": "enter", "beat": 1, "effect": "outlineDraw", "by": "character", "stagger": { "ms": 40 },
              "args": { "strokeColor": "accent", "strokeWidth": 0.03, "trace": 0.6, "fillAt": 0.5 } },
            { "kind": "emphasis", "beat": 1, "effect": "auroraFill", "by": "paragraph", "repeat": "loop",
              "args": { "colors": "accent, #FF00AA, secondary", "speed": 2, "scale": 0.5, "fade": 0 } }
            """.trimIndent(),
        )
        assertTrue(issues.none { it.code.startsWith("EFFECT_") || it.code.startsWith("AURORA") || it.code.startsWith("TEXT_GLYPH") }, "$issues")
    }

    @Test
    fun `aurora colours need two or three colours`() {
        for (colors in listOf("accent", "accent, secondary, positive, warning", "accent, not a colour", "accent, #12")) {
            val issues = issuesFor(
                """{ "kind": "emphasis", "beat": 1, "effect": "auroraFill", "by": "word", "args": { "colors": "$colors" } }""",
            )
            val issue = issues.single { it.code == "AURORA_FILL_COLORS_INVALID" }
            assertEquals(IssueSeverity.LintError, issue.severity, colors)
            assertTrue(issue.address.endsWith("/args/colors"), issue.address)
        }
    }

    @Test
    fun `out of range and wrongly typed args are flagged`() {
        val issues = issuesFor(
            """
            { "kind": "enter", "beat": 1, "effect": "outlineDraw", "by": "word",
              "args": { "strokeWidth": 2, "trace": "half", "fillAt": 1.5, "strokeColor": "#XYZ", "glow": 1 } }
            """.trimIndent(),
        )
        val byAddress = issues.filter { it.code.startsWith("EFFECT_ARG_") }.associate { it.address.substringAfterLast('/') to it.code }
        assertEquals("EFFECT_ARG_OUTOFRANGE", byAddress["strokeWidth"], "$issues")
        assertEquals("EFFECT_ARG_OUTOFRANGE", byAddress["fillAt"], "$issues")
        assertEquals("EFFECT_ARG_WRONGTYPE", byAddress["trace"], "$issues")
        assertEquals("EFFECT_ARG_UNDECLAREDKEY", byAddress["glow"], "$issues")
        assertTrue(byAddress["strokeColor"] != null, "$issues")
    }

    @Test
    fun `glyph painting on the whole node is drawn by character without a warning`() {
        val outline = issuesFor("""{ "kind": "enter", "beat": 1, "effect": "outlineDraw" }""")
        assertTrue(outline.none { it.code.startsWith("TEXT_GLYPH") }, "$outline")
        val aurora = issuesFor("""{ "kind": "emphasis", "beat": 1, "effect": "auroraFill", "by": "whole" }""")
        assertTrue(aurora.none { it.code.startsWith("TEXT_GLYPH") }, "$aurora")
        assertEquals(DeliveryBy.Character, PieceDelivery.glyphDrawUnit("outlineDraw", DeliveryBy.Whole))
        assertEquals(DeliveryBy.Character, PieceDelivery.glyphDrawUnit("auroraFill", DeliveryBy.Whole))
        assertEquals(DeliveryBy.Character, PieceDelivery.glyphDrawUnit("trackingBreathe", DeliveryBy.Paragraph))
        assertEquals(null, PieceDelivery.glyphDrawUnit("auroraFill", DeliveryBy.Paragraph))
        assertEquals(null, PieceDelivery.glyphDrawUnit("axisWave", DeliveryBy.Word))
        // hairlineBuild is a layer move, so the whole node is drawn whole.
        assertEquals(null, PieceDelivery.glyphDrawUnit("hairlineBuild", DeliveryBy.Whole))
        assertEquals(null, PieceDelivery.glyphDrawUnit("rise", DeliveryBy.Whole))
        // The emphasis pack plays whole text letter by letter, and word pop word by word.
        assertEquals(DeliveryBy.Character, PieceDelivery.glyphDrawUnit("bounce", DeliveryBy.Whole))
        assertEquals(DeliveryBy.Character, PieceDelivery.glyphDrawUnit("weightPulse", DeliveryBy.Child))
        assertEquals(DeliveryBy.Word, PieceDelivery.glyphDrawUnit("wordPop", DeliveryBy.Whole))
        assertEquals(null, PieceDelivery.glyphDrawUnit("bounce", DeliveryBy.Word))
        assertEquals(null, PieceDelivery.glyphDrawUnit("blurFocus", DeliveryBy.Whole))
        assertEquals(null, PieceDelivery.glyphDrawUnit("sheen", DeliveryBy.Whole))
    }

    @Test
    fun `sample text emphasis deck decodes without validation errors and uses every pack effect`() {
        val file = listOf(
            java.io.File("docs/decks/text-emphasis.deck.json"),
            java.io.File("../docs/decks/text-emphasis.deck.json"),
        ).first { it.isFile }
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val problems = DeckDocumentCodec.validate(decoded.document).filter {
            it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError || it.code.startsWith("EFFECT_")
        }
        assertTrue(problems.isEmpty(), "$problems")
        val used = decoded.document.slides.flatMap { slide -> slide.nodes.flatMap { it.builds } }
            .filterIsInstance<Build.Emphasis>().map { it.effect }.toSet()
        assertEquals(EmphasisPresetDeclarations.ids.toSet() + EmphasisPresetDeclarations.SHEEN, used)
    }

    @Test
    fun `sample text effects deck decodes without validation errors`() {
        val file = listOf(
            java.io.File("docs/decks/text-effects.deck.json"),
            java.io.File("../docs/decks/text-effects.deck.json"),
        ).first { it.isFile }
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val problems = DeckDocumentCodec.validate(decoded.document).filter {
            it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError ||
                it.code.startsWith("TEXT_GLYPH") || it.code.startsWith("EFFECT_")
        }
        assertTrue(problems.isEmpty(), "$problems")
    }
}
