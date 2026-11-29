package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GlassLoupeValidationTest {
    private fun issuesFor(loupe: LoupePayload): List<DocumentIssue> {
        val doc = DeckDocument(
            id = "glass",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "lens",
                            loupe = loupe.copy(
                                children = listOf(
                                    NodeSpec(id = "target", text = TextPayload(value = RichTextValue.Plain("zoom me"))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        return DeckDocumentCodec.validate(doc).filter { it.code.startsWith("LOUPE_") || it.code.startsWith("INVALID_LOUPE") }
    }

    @Test
    fun `a default callout loupe and a plain glass loupe validate cleanly`() {
        assertEquals(emptyList(), issuesFor(LoupePayload(target = "target")))
        assertEquals(emptyList(), issuesFor(LoupePayload(target = "target", mode = "callout", align = "centerEnd")))
        assertEquals(
            emptyList(),
            issuesFor(
                LoupePayload(
                    target = "target",
                    mode = "glass",
                    shape = "roundedRect",
                    cornerRadius = 24.0,
                    aspectRatio = 2.0,
                    size = 420.0,
                    anchor = Vec2(960.0, 540.0),
                    zoom = 3.0,
                    maxZoom = 4.0,
                    bitmapSampling = "nearest",
                ),
            ),
        )
    }

    @Test
    fun `unknown enum values are lint errors`() {
        val codes = issuesFor(
            LoupePayload(target = "target", mode = "glass", shape = "hexagon", bitmapSampling = "cubic"),
        ).associateBy { it.code }
        assertEquals(IssueSeverity.LintError, codes.getValue("INVALID_LOUPE_SHAPE").severity)
        assertEquals(IssueSeverity.LintError, codes.getValue("INVALID_LOUPE_BITMAP_SAMPLING").severity)
        val mode = issuesFor(LoupePayload(target = "target", mode = "fisheye")).single()
        assertEquals("INVALID_LOUPE_MODE", mode.code)
    }

    @Test
    fun `fields read by the other mode are flagged`() {
        val glassWithCalloutFields = issuesFor(
            LoupePayload(target = "target", mode = "glass", align = "centerEnd", diameter = 200.0),
        ).single { it.code == "LOUPE_FIELD_WRONG_MODE" }
        assertEquals(IssueSeverity.LintWarning, glassWithCalloutFields.severity)
        assertTrue("align" in glassWithCalloutFields.message && "diameter" in glassWithCalloutFields.message)

        val calloutWithGlassFields = issuesFor(
            LoupePayload(target = "target", anchor = Vec2(1.0, 2.0), bitmapSampling = "nearest"),
        ).single { it.code == "LOUPE_FIELD_WRONG_MODE" }
        assertTrue("anchor" in calloutWithGlassFields.message && "bitmapSampling" in calloutWithGlassFields.message)

        val circleWithRectFields = issuesFor(
            LoupePayload(target = "target", mode = "glass", cornerRadius = 12.0),
        ).single { it.code == "LOUPE_FIELD_WRONG_MODE" }
        assertTrue("cornerRadius" in circleWithRectFields.message)
    }

    @Test
    fun `glass geometry must be usable and zoom above maxZoom warns`() {
        val issues = issuesFor(
            LoupePayload(target = "target", mode = "glass", size = 0.0, maxZoom = 2.0, zoom = 3.0),
        )
        assertTrue(issues.any { it.code == "INVALID_LOUPE_GEOMETRY" && "size" in it.message })
        assertTrue(issues.any { it.code == "LOUPE_ZOOM_ABOVE_MAX" && it.severity == IssueSeverity.LintWarning })
        assertFalse(issuesFor(LoupePayload(target = "target", mode = "glass", zoom = 2.0, maxZoom = 2.0)).any())
    }

    @Test
    fun `glass optics must be in range and only apply to glass`() {
        val bad = issuesFor(LoupePayload(target = "target", mode = "glass", thickness = 1.5, ior = 0.8, dispersion = -1.0))
        assertEquals(3, bad.count { it.code == "INVALID_LOUPE_OPTICS" }, "$bad")
        assertEquals(emptyList(), issuesFor(LoupePayload(target = "target", mode = "glass", thickness = 0.0, ior = 1.0, dispersion = 0.0)))
        val callout = issuesFor(LoupePayload(target = "target", ior = 1.4)).single()
        assertEquals("LOUPE_FIELD_WRONG_MODE", callout.code)
    }

    @Test
    fun `glass fields round-trip through the codec`() {
        val payload = LoupePayload(
            target = "target",
            mode = "glass",
            shape = "circle",
            size = 300.0,
            anchor = Vec2(10.0, 20.0),
            maxZoom = 6.0,
            bitmapSampling = "smooth",
        )
        val doc = DeckDocument(
            id = "rt",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "lens",
                            loupe = payload.copy(children = listOf(NodeSpec(id = "target", text = TextPayload(value = RichTextValue.Plain("x"))))),
                        ),
                    ),
                ),
            ),
        )
        val printed = CanonicalJson.print(doc)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document
        assertEquals(doc, decoded)
        assertEquals(printed, CanonicalJson.print(decoded))
    }
}
