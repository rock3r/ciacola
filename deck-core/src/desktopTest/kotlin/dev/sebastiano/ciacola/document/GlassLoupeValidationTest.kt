package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GlassLoupeValidationTest {
    private fun issuesFor(loupe: LoupePayload, builds: List<Build> = emptyList()): List<DocumentIssue> {
        val doc = DeckDocument(
            id = "glass",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "lens",
                            builds = builds,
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

    @Test
    fun `emerge and melt are glass-only builds`() {
        val builds = listOf(Build.Enter(beat = 0, effect = LoupeGlass.EMERGE), Build.Exit(beat = 2, effect = LoupeGlass.MELT))
        assertEquals(emptyList(), issuesFor(LoupePayload(target = "target", mode = "glass"), builds))
        val callout = issuesFor(LoupePayload(target = "target"), builds).single()
        assertEquals("LOUPE_GLASS_ONLY_BUILD", callout.code)
        assertEquals(IssueSeverity.LintError, callout.severity)
    }

    @Test
    fun `lift resolves zoom and size and explicit values win`() {
        val lifted = LoupePayload(target = "target", mode = "glass", lift = 1.0, maxZoom = 4.0, baseSize = 200.0)
        assertEquals(4.0, lifted.resolvedZoom, 1e-9)
        assertEquals(300.0, lifted.resolvedSize, 1e-9)
        val resting = lifted.copy(lift = 0.0)
        assertEquals(1.0, resting.resolvedZoom, 1e-9)
        assertEquals(200.0, resting.resolvedSize, 1e-9)
        val pinned = lifted.copy(zoom = 2.5, size = 180.0)
        assertEquals(2.5, pinned.resolvedZoom, 1e-9)
        assertEquals(180.0, pinned.resolvedSize, 1e-9)
        // Zoom grows monotonically with lift and never passes maxZoom.
        var previous = 0.0
        for (i in 0..20) {
            val z = LoupeGlass.zoomForLift(i / 20.0, 4.0)
            assertTrue(z >= previous && z <= 4.0 + 1e-9, "zoom $z at lift ${i / 20.0}")
            previous = z
        }
        // Callout loupes ignore lift.
        assertEquals(LoupeGlass.DEFAULT_ZOOM, LoupePayload(target = "target", lift = 1.0).resolvedZoom, 1e-9)
    }

    @Test
    fun `the anchor share of an animation is not part of the document`() {
        val encoded = Json { encodeDefaults = true }
            .encodeToString(LoupePayload.serializer(), LoupePayload(target = "target", anchor = Vec2(1.0, 2.0), anchorShare = 0.25))
        assertTrue("anchor" in encoded, encoded)
        assertFalse("anchorShare" in encoded, encoded)
    }

    @Test
    fun `lift lints`() {
        val liftChange = Build.Change(beat = 1, set = buildJsonObject { put("loupe", buildJsonObject { put("lift", 1.0) }) })
        val noMax = issuesFor(LoupePayload(target = "target", mode = "glass"), listOf(liftChange))
        assertEquals(listOf("LOUPE_LIFT_WITHOUT_MAX_ZOOM"), noMax.map { it.code })
        assertEquals(emptyList(), issuesFor(LoupePayload(target = "target", mode = "glass", maxZoom = 4.0), listOf(liftChange)))

        val pinned = issuesFor(LoupePayload(target = "target", mode = "glass", maxZoom = 4.0, zoom = 2.0, size = 300.0), listOf(liftChange))
        assertEquals(listOf("LOUPE_LIFT_NO_EFFECT"), pinned.map { it.code })
        val handedBack = Build.Change(
            beat = 1,
            set = buildJsonObject { put("loupe", buildJsonObject { put("lift", 1.0); put("zoom", JsonNull) }) },
        )
        assertEquals(
            emptyList(),
            issuesFor(LoupePayload(target = "target", mode = "glass", maxZoom = 4.0, zoom = 2.0, size = 300.0), listOf(handedBack)),
        )

        val badLift = issuesFor(LoupePayload(target = "target", mode = "glass", maxZoom = 4.0, lift = 1.5))
        assertTrue(badLift.any { it.code == "INVALID_LOUPE_LIFT" }, "$badLift")
    }

    private fun loupeChange(beat: Int, id: String? = null, patch: JsonObjectBuilder.() -> Unit) =
        Build.Change(id = id, beat = beat, set = buildJsonObject { put("loupe", buildJsonObject(patch)) })

    private fun zoomIssues(loupe: LoupePayload, vararg builds: Build) =
        issuesFor(loupe, builds.toList()).filter { it.code == "LOUPE_ZOOM_ABOVE_MAX" }

    private fun wrongModeIssues(loupe: LoupePayload, vararg builds: Build) =
        issuesFor(loupe, builds.toList()).filter { it.code == "LOUPE_FIELD_WRONG_MODE" }

    @Test
    fun `a zoom above an explicit maxZoom on the first step names no step`() {
        val issue = zoomIssues(LoupePayload(target = "target", mode = "glass", zoom = 6.0, maxZoom = 4.0)).single()
        assertEquals("s0/lens", issue.address)
        assertEquals("Loupe 'lens' zoom 6.0 is above its maxZoom 4.0; it renders at 4.0.", issue.message)
    }

    @Test
    fun `a zoom above the default maxZoom warns and names the default`() {
        val issue = zoomIssues(LoupePayload(target = "target", mode = "glass", zoom = 12.0)).single()
        assertTrue("the default maxZoom 8.0" in issue.message, issue.message)
        assertEquals(emptyList(), zoomIssues(LoupePayload(target = "target", mode = "glass", zoom = 8.0)))
        assertEquals(emptyList(), zoomIssues(LoupePayload(target = "target", mode = "glass", zoom = 12.0, maxZoom = 12.0)))
        // A callout has no maximum.
        assertEquals(emptyList(), zoomIssues(LoupePayload(target = "target", zoom = 12.0)))
    }

    @Test
    fun `a change that takes the zoom above maxZoom warns at the change`() {
        val lens = LoupePayload(target = "target", mode = "glass", zoom = 2.0, maxZoom = 4.0)
        val issue = zoomIssues(lens, loupeChange(1) { put("zoom", 3.0) }, loupeChange(2) { put("zoom", 6.0) }).single()
        assertEquals("s0/lens#builds[1]", issue.address)
        assertTrue("zoom 6.0 on beat 2 is above its maxZoom 4.0" in issue.message, issue.message)
        assertEquals("s0/lens#closer", zoomIssues(lens, loupeChange(1, id = "closer") { put("zoom", 6.0) }).single().address)
        // The zoom stays and the maximum comes down.
        assertEquals("s0/lens#builds[0]", zoomIssues(lens, loupeChange(1) { put("maxZoom", 1.5) }).single().address)
        // Both go up together.
        assertEquals(emptyList(), zoomIssues(lens, loupeChange(1) { put("zoom", 6.0); put("maxZoom", 6.0) }))
    }

    @Test
    fun `a loupe has at most one zoom warning, for the first step that is too high`() {
        val lens = LoupePayload(target = "target", mode = "glass", zoom = 6.0, maxZoom = 4.0)
        assertEquals("s0/lens", zoomIssues(lens, loupeChange(1) { put("zoom", 7.0) }).single().address)
        val later = zoomIssues(lens.copy(zoom = 2.0), loupeChange(2) { put("zoom", 7.0) }, loupeChange(1) { put("zoom", 6.0) }).single()
        assertEquals("s0/lens#builds[1]", later.address, "Beat 1 comes first, also when it is later in the list")
    }

    @Test
    fun `a callout that becomes a glass loupe is checked for its zoom`() {
        val issue = zoomIssues(LoupePayload(target = "target", zoom = 12.0), loupeChange(1) { put("mode", "glass") }).single()
        assertEquals("s0/lens#builds[0]", issue.address)
    }

    @Test
    fun `a shape field that a later step uses is not flagged`() {
        val circle = LoupePayload(target = "target", mode = "glass", cornerRadius = 12.0, aspectRatio = 2.0)
        assertEquals(emptyList(), wrongModeIssues(circle, loupeChange(1) { put("shape", "roundedRect") }))
        // A change of something else leaves the lens a circle.
        assertTrue("cornerRadius, aspectRatio" in wrongModeIssues(circle, loupeChange(1) { put("zoom", 3.0) }).single().message)
    }

    @Test
    fun `a mode field that a later step uses is not flagged`() {
        val toGlass = loupeChange(1) { put("mode", "glass") }
        val callout = LoupePayload(target = "target", size = 300.0, anchor = Vec2(1.0, 2.0))
        assertEquals(emptyList(), wrongModeIssues(callout, toGlass))
        assertEquals(1, wrongModeIssues(callout, loupeChange(1) { put("zoom", 3.0) }).size)

        val glass = LoupePayload(target = "target", mode = "glass", align = "centerEnd")
        assertEquals(emptyList(), wrongModeIssues(glass, loupeChange(1) { put("mode", "callout") }))
        assertEquals(1, wrongModeIssues(glass, loupeChange(1) { put("zoom", 3.0) }).size)

        // The lens becomes glass but never a rounded rectangle.
        val rounded = LoupePayload(target = "target", cornerRadius = 12.0)
        assertTrue("is a circle" in wrongModeIssues(rounded, toGlass).single().message)
        assertEquals(emptyList(), wrongModeIssues(rounded, loupeChange(1) { put("mode", "glass"); put("shape", "roundedRect") }))
    }

    @Test
    fun `a change that does not decode does not stop the loupe checks`() {
        val bad = loupeChange(1) { put("zoom", "wide") }
        val issues = issuesFor(LoupePayload(target = "target", mode = "glass", cornerRadius = 12.0, zoom = 6.0, maxZoom = 4.0), listOf(bad))
        assertEquals(setOf("LOUPE_ZOOM_ABOVE_MAX", "LOUPE_FIELD_WRONG_MODE"), issues.map { it.code }.toSet())
    }

    @Test
    fun `the changes of the first step count together`() {
        val lens = LoupePayload(target = "target", mode = "glass", zoom = 2.0, maxZoom = 4.0)
        // The zoom of 6 never draws: the changes of beat 0 do not play one after the other.
        assertEquals(emptyList(), zoomIssues(lens, loupeChange(0) { put("zoom", 6.0) }, loupeChange(0) { put("zoom", 2.0) }))
        assertEquals("s0/lens", zoomIssues(lens, loupeChange(0) { put("zoom", 6.0) }).single().address)
        // On a later beat each change plays, so a zoom in between does draw.
        assertEquals("s0/lens#builds[0]", zoomIssues(lens, loupeChange(1) { put("zoom", 6.0) }, loupeChange(1) { put("zoom", 2.0) }).single().address)

        val rounded = LoupePayload(target = "target", mode = "glass", cornerRadius = 12.0)
        val backToCircle = arrayOf(loupeChange(0) { put("shape", "roundedRect") }, loupeChange(0) { put("shape", "circle") })
        assertEquals(1, wrongModeIssues(rounded, *backToCircle).size)
        assertEquals(emptyList(), wrongModeIssues(rounded, loupeChange(0) { put("shape", "roundedRect") }))
    }

    @Test
    fun `a value that only a later step sets is checked too`() {
        val glass = LoupePayload(target = "target", mode = "glass", maxZoom = 4.0)
        fun found(patch: JsonObjectBuilder.() -> Unit) = issuesFor(glass, listOf(loupeChange(1, patch = patch)))
            .filter { it.code.startsWith("INVALID_") }
            .map { Triple(it.code, it.address, it.beat) }
        fun onStep1(code: String) = listOf(Triple(code, "s0/lens#builds[0]", 1))

        assertEquals(onStep1("INVALID_LOUPE_ZOOM"), found { put("zoom", 0.0) })
        assertEquals(onStep1("INVALID_LOUPE_MODE"), found { put("mode", "fisheye") })
        assertEquals(onStep1("INVALID_LOUPE_SHAPE"), found { put("shape", "hexagon") })
        assertEquals(onStep1("INVALID_LOUPE_BITMAP_SAMPLING"), found { put("bitmapSampling", "cubic") })
        assertEquals(onStep1("INVALID_LOUPE_GEOMETRY"), found { put("size", 0.0) })
        assertEquals(onStep1("INVALID_LOUPE_OPTICS"), found { put("ior", 0.8) })
        assertEquals(onStep1("INVALID_LOUPE_LIFT"), found { put("lift", 1.5) })
        assertEquals(emptyList(), found { put("size", 200.0) })
    }

    @Test
    fun `a wrong value that stays on later steps is reported once`() {
        val lens = LoupePayload(target = "target", mode = "glass", size = 0.0, maxZoom = 4.0)
        val issues = issuesFor(lens, listOf(loupeChange(1) { put("zoom", 2.0) }, loupeChange(2) { put("zoom", 3.0) }))
        assertEquals(listOf("INVALID_LOUPE_GEOMETRY" to "s0/lens"), issues.map { it.code to it.address })
    }
}
