package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Z-order and alpha composition of the Magic Move Root Transition Overlay. */
class MagicMoveOverlayLayeringTest {

    private data class Entry(val id: String, val role: OverlayLayerRole, val bounds: Rect?)

    private fun layer(vararg entries: Entry): List<String> =
        lowerExitsBelowOverlappingEntrances(entries.toList(), { it.role }, { it.bounds }).map { it.id }

    private fun rect(x: Float, y: Float, w: Float, h: Float) = Rect(x, y, x + w, y + h)

    @Test
    fun `an exiting node anchored above an overlapping incoming panel drops below it`() {
        // Like s63 -> s64: the exit is anchored after a matched label that the destination draws above its code panel.
        val order = layer(
            Entry("in:heading", OverlayLayerRole.Entering, rect(128f, 72f, 1664f, 86f)),
            Entry("in:code", OverlayLayerRole.Entering, rect(128f, 240f, 948f, 524f)),
            Entry("label", OverlayLayerRole.Matched, rect(128f, 590f, 520f, 44f)),
            Entry("out:clip", OverlayLayerRole.Exiting, rect(128f, 640f, 900f, 108f)),
            Entry("branch", OverlayLayerRole.Matched, rect(128f, 760f, 900f, 58f)),
        )
        assertEquals(listOf("in:heading", "out:clip", "in:code", "label", "branch"), order)
    }

    @Test
    fun `an exiting node that overlaps no incoming node keeps its anchor`() {
        val order = layer(
            Entry("in:code", OverlayLayerRole.Entering, rect(1000f, 200f, 800f, 400f)),
            Entry("moving", OverlayLayerRole.Matched, rect(0f, 0f, 100f, 100f)),
            Entry("out:note", OverlayLayerRole.Exiting, rect(0f, 700f, 300f, 100f)),
        )
        assertEquals(listOf("in:code", "moving", "out:note"), order)
    }

    @Test
    fun `an exiting node never drops below a matched node it overlaps at the source`() {
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(0f, 0f, 1000f, 1000f)),
            Entry("card", OverlayLayerRole.Matched, rect(100f, 100f, 400f, 200f)),
            Entry("out:badge", OverlayLayerRole.Exiting, rect(120f, 120f, 80f, 40f)),
        )
        assertEquals(listOf("in:panel", "card", "out:badge"), order)
    }

    @Test
    fun `matched and entering nodes keep the destination order`() {
        // Like s13 -> s14: the moving headline that the destination draws last stays above the incoming list panel.
        val order = layer(
            Entry("in:pipeline", OverlayLayerRole.Entering, rect(128f, 196f, 1220f, 790f)),
            Entry("in:list", OverlayLayerRole.Entering, rect(1436f, 319f, 356f, 288f)),
            Entry("headline", OverlayLayerRole.Matched, rect(128f, 400f, 1664f, 220f)),
        )
        assertEquals(listOf("in:pipeline", "in:list", "headline"), order)
    }

    @Test
    fun `an exiting node with unknown bounds drops below the lowest incoming node`() {
        val order = layer(
            Entry("in:a", OverlayLayerRole.Entering, rect(0f, 0f, 10f, 10f)),
            Entry("in:b", OverlayLayerRole.Entering, rect(50f, 50f, 10f, 10f)),
            Entry("out:x", OverlayLayerRole.Exiting, null),
        )
        assertEquals(listOf("out:x", "in:a", "in:b"), order)
    }

    private fun codePanel(
        value: String = "val x = 1",
        frame: FrameSpec = FrameSpec(128.0, 200.0, 800.0, 480.0),
        builds: List<Build> = emptyList(),
    ) = NodeSpec(
        id = "panel",
        frame = frame,
        code = CodePayload(value = value, surface = SurfaceSpec(fill = Fill.Solid("codeBackground"), cornerRadius = 24.0)),
        builds = builds,
    )

    @Test
    fun `overlapping exiting nodes keep their source stacking`() {
        // Only exitB overlaps the incoming node, but exitB also overlaps exitA, so it may not drop below it.
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(0f, 0f, 100f, 100f)),
            Entry("anchor", OverlayLayerRole.Matched, rect(500f, 500f, 10f, 10f)),
            Entry("out:a", OverlayLayerRole.Exiting, rect(200f, 0f, 100f, 100f)),
            Entry("out:b", OverlayLayerRole.Exiting, rect(50f, 0f, 200f, 100f)),
        )
        assertEquals(listOf("in:panel", "anchor", "out:a", "out:b"), order)
    }

    @Test
    fun `identical specs crossfade when the slides resolve colours differently`() {
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(codePanel(), codePanel(), sameColorContext = false))
    }

    @Test
    fun `identical specs crossfade when an overlapping entry sits between the two copies`() {
        // Source [matched, code], destination [code, matched]: the overlay is [enterCode, matched, exitCode].
        val panel = rect(128f, 200f, 800f, 480f)
        val entries = listOf(
            Entry("in:code", OverlayLayerRole.Entering, panel),
            Entry("chip", OverlayLayerRole.Matched, rect(200f, 300f, 300f, 60f)),
            Entry("out:code", OverlayLayerRole.Exiting, panel),
        )
        val flipped = overlappingEntryBetween(entries, 2, 0) { overlayBoundsOverlap(panel, it.bounds) }
        assertTrue(flipped)
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(codePanel(), codePanel(), sameStacking = !flipped))
        val apart = listOf(entries[0], entries[1].copy(bounds = rect(1200f, 300f, 300f, 60f)), entries[2])
        assertFalse(overlappingEntryBetween(apart, 2, 0) { overlayBoundsOverlap(panel, it.bounds) })
    }

    @Test
    fun `a changed panel dissolves`() {
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(codePanel(), codePanel(value = "val y = 2")))
    }

    @Test
    fun `a cut transition keeps both copies on their own cut tracks`() {
        // Without fadeUnmatched the incoming copy must stay hidden until its cut-in track fires.
        val mode = collidingCrossfadeMode(codePanel(), codePanel(), fadeUnmatched = false)
        assertEquals(CollidingCrossfade.Dissolve, mode)
        assertEquals(0f to 0f, collidingLayerAlphas(mode, exitFade = 0f, enterFade = 0f), "between the cut-out and the cut-in")
        assertEquals(0f to 1f, collidingLayerAlphas(mode, exitFade = 0f, enterFade = 1f), "after the cut-in")
    }

    @Test
    fun `a symmetric crossfade of an opaque panel lets the background show through`() {
        val (out, inn) = collidingLayerAlphas(CollidingCrossfade.Dissolve, exitFade = 0.5f, enterFade = 0.5f)
        assertEquals(0.75f, sourceOverCoverage(out, inn), 1e-4f)
    }

    @Test
    fun `an unchanged panel does not crossfade`() {
        val mode = collidingCrossfadeMode(codePanel(), codePanel(), exitBeatCount = 2, enterBeatCount = 3)
        assertEquals(CollidingCrossfade.Unchanged, mode, "without builds the beat count does not matter")
        assertEquals(0f to 1f, collidingLayerAlphas(mode, exitFade = 0.4f, enterFade = 0.6f))
    }

    @Test
    fun `a fitted code panel crossfades when its build timeline differs`() {
        // shrinkToWidth sizes the text to the longest snippet in the timeline, so a future long line on the
        // destination makes the same current snippet render smaller there.
        val longLine = JsonObject(mapOf("code" to JsonObject(mapOf("value" to JsonPrimitive("val x = 1 // ${"x".repeat(200)}")))))
        fun fitted(builds: List<Build> = emptyList()) = codePanel(builds = builds).let {
            it.copy(code = it.code!!.copy(fit = "shrinkToWidth"))
        }
        val grows = listOf(Build.Change(beat = 1, set = longLine))
        // Both slides resolve the same snippet now; only the destination grows a long line later.
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(fitted(), fitted(), rawExit = fitted(), rawEnter = fitted(grows), exitBeatCount = 2, enterBeatCount = 2),
        )
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(fitted(grows), fitted(grows), exitBeatCount = 2, enterBeatCount = 3),
            "the same builds over a different beat count give a different timeline",
        )
        assertEquals(
            CollidingCrossfade.Unchanged,
            collidingCrossfadeMode(fitted(grows), fitted(grows), exitBeatCount = 2, enterBeatCount = 2),
        )
    }

    private fun withFit(fit: String, builds: List<Build> = emptyList()) = codePanel(builds = builds).let {
        it.copy(code = it.code!!.copy(fit = fit))
    }

    /** A beat-1 build that only changes the surface stroke, as on the deck's code panels. */
    private val strokeOnly = listOf(
        Build.Change(
            beat = 1,
            set = JsonObject(
                mapOf(
                    "code" to JsonObject(
                        mapOf(
                            "surface" to JsonObject(
                                mapOf("stroke" to JsonObject(mapOf("color" to JsonPrimitive("danger"), "width" to JsonPrimitive(3)))),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `a compact code panel stays unchanged when a later build only restyles its surface`() {
        val mode = collidingCrossfadeMode(
            withFit("compact"),
            withFit("compact"),
            rawExit = withFit("compact"),
            rawEnter = withFit("compact", strokeOnly),
            exitBeatCount = 2,
            enterBeatCount = 2,
        )
        assertEquals(CollidingCrossfade.Unchanged, mode)
    }

    @Test
    fun `a compact code panel crossfades when a later build changes its code`() {
        // The static rows diff the current snippet against its neighbour in the timeline.
        val nextSnippet = listOf(
            Build.Change(beat = 1, set = JsonObject(mapOf("code" to JsonObject(mapOf("value" to JsonPrimitive("val x = 2")))))),
        )
        val mode = collidingCrossfadeMode(
            withFit("compact"),
            withFit("compact"),
            rawExit = withFit("compact"),
            rawEnter = withFit("compact", nextSnippet),
            exitBeatCount = 2,
            enterBeatCount = 2,
        )
        assertEquals(CollidingCrossfade.Dissolve, mode)
    }

    @Test
    fun `a compact code panel crossfades when a later build changes only its language`() {
        val nextLanguage = listOf(
            Build.Change(beat = 1, set = JsonObject(mapOf("code" to JsonObject(mapOf("language" to JsonPrimitive("python")))))),
        )
        val mode = collidingCrossfadeMode(
            withFit("compact"),
            withFit("compact"),
            rawExit = withFit("compact"),
            rawEnter = withFit("compact", nextLanguage),
            exitBeatCount = 2,
            enterBeatCount = 2,
        )
        assertEquals(CollidingCrossfade.Dissolve, mode)
    }

    @Test
    fun `a code panel with an unknown fit crossfades when its builds differ`() {
        val mode = collidingCrossfadeMode(
            withFit("someFutureFit"),
            withFit("someFutureFit"),
            rawExit = withFit("someFutureFit"),
            rawEnter = withFit("someFutureFit", strokeOnly),
            exitBeatCount = 2,
            enterBeatCount = 2,
        )
        assertEquals(CollidingCrossfade.Dissolve, mode)
    }

    /** A chip nested in an unmatched host stack at (400, 300); the hosts differ, so only the chip travels. */
    private fun nestedChipPair(): MatchedPair {
        fun slide(id: String, hostId: String) = SlideSpec(
            id = id,
            nodes = listOf(
                NodeSpec(
                    id = hostId,
                    frame = FrameSpec(400.0, 300.0, 800.0, 400.0),
                    stack = ContainerPayload(
                        children = listOf(
                            NodeSpec(id = "chip", frame = FrameSpec(20.0, 20.0, 200.0, 60.0), stack = ContainerPayload()),
                        ),
                    ),
                ),
            ),
        )
        return CrossSlideGeometry.matchCrossSlidePairs(slide("a", "hostA"), slide("b", "hostB")).pairs.single { it.nodeId == "chip" }
    }

    @Test
    fun `a nested matched node is placed in stage space, not by its parent-local frame`() {
        val chip = nestedChipPair()
        assertEquals(Rect(420f, 320f, 620f, 380f), chip.fromStageBounds())
        assertEquals(Rect(420f, 320f, 620f, 380f), chip.toStageBounds())
        // In stage space the chip overlaps the exiting note, so the note may not drop below it.
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(300f, 250f, 600f, 300f)),
            Entry("chip", OverlayLayerRole.Matched, chip.fromStageBounds()),
            Entry("out:note", OverlayLayerRole.Exiting, rect(400f, 300f, 300f, 100f)),
        )
        assertEquals(listOf("in:panel", "chip", "out:note"), order)
        // The same chip also separates two copies of a panel that it overlaps in stage space.
        val panel = rect(400f, 300f, 300f, 100f)
        val chipBounds = overlayBoundsUnion(chip.fromStageBounds()!!, chip.toStageBounds()!!)
        assertTrue(overlayBoundsOverlap(panel, chipBounds))
        assertFalse(overlayBoundsOverlap(panel, overlayRootStageBounds(chip.fromNode)), "the parent-local frame would miss it")
    }

    @Test
    fun `the visible copy of an unchanged panel owns the stage hooks`() {
        val effects = MagicMoveUnmatchedEffects.None
        for (step in 0..20) {
            val t = step / 20f
            fun owners(mode: CollidingCrossfade) = effects.collidingHookOwners(
                id = "panel",
                exitFadeAlpha = 1f - t,
                enterFadeAlpha = t,
                exitOpacity = 1f,
                enterOpacity = 1f,
                mode = mode,
            )
            // Unchanged draws only the incoming copy, so it owns the hooks from the first frame.
            assertEquals(false to true, owners(CollidingCrossfade.Unchanged), "unchanged at t=$t")
            // Dissolve keeps the fade rule: the outgoing copy owns them until the fades cross.
            val exitOwns = 1f - t > t
            assertEquals(exitOwns to !exitOwns, owners(CollidingCrossfade.Dissolve), "dissolve at t=$t")
        }
    }

    @Test
    fun `identical specimens and the containers that hold them crossfade`() {
        // A specimen draws its tracks at the resting beat of its side, so equal specs can still look different.
        val specimen = NodeSpec(id = "demo", frame = FrameSpec(0.0, 0.0, 400.0, 300.0), specimen = SpecimenPayload(ref = "demo.widget"))
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(specimen, specimen))
        fun holder(vararg children: NodeSpec) = NodeSpec(
            id = "holder",
            frame = FrameSpec(0.0, 0.0, 800.0, 600.0),
            stack = ContainerPayload(children = children.toList()),
        )
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(holder(specimen), holder(specimen)))
        assertEquals(CollidingCrossfade.Unchanged, collidingCrossfadeMode(holder(codePanel()), holder(codePanel())))
        val builtChild = codePanel(builds = listOf(Build.Change(beat = 1, set = JsonObject(emptyMap()))))
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(holder(builtChild), holder(builtChild)),
            "a child with builds is shown per beat",
        )
    }

    /** A 100 x 100 square at (400, 300) that turns from [fromDeg] to [toDeg] while it travels. */
    /** A 50 px tall box that goes from width [fromW] at scaleX [fromSx] to width [toW] at scaleX [toSx]. */
    private fun resizingBox(fromW: Double, fromSx: Double, toW: Double, toSx: Double): MatchedPair {
        fun slide(id: String, w: Double, sx: Double) = SlideSpec(
            id = id,
            nodes = listOf(
                NodeSpec(
                    id = "box",
                    frame = FrameSpec(400.0, 300.0, w, 50.0),
                    scale = ScaleValue.NonUniform(sx, 1.0),
                    stack = ContainerPayload(),
                ),
            ),
        )
        return CrossSlideGeometry.matchCrossSlidePairs(slide("a", fromW, fromSx), slide("b", toW, toSx)).pairs.single()
    }

    @Test
    fun `a matched node whose size and scale both change sweeps unknown bounds`() {
        // Width 100 -> 200 while scaleX 2 -> 1: 200 px wide at both ends, but 150 * 1.5 = 225 px at the midpoint.
        val box = resizingBox(fromW = 100.0, fromSx = 2.0, toW = 200.0, toSx = 1.0)
        assertEquals(200f, box.fromStageBounds()!!.width, 1e-3f)
        assertEquals(200f, box.toStageBounds()!!.width, 1e-3f)
        assertNull(box.sweptStageBounds())
        // Only one of them changing keeps every corner on a straight line.
        val grows = resizingBox(fromW = 100.0, fromSx = 1.0, toW = 200.0, toSx = 1.0)
        assertEquals(overlayBoundsUnion(grows.fromStageBounds()!!, grows.toStageBounds()!!), grows.sweptStageBounds())
        val scales = resizingBox(fromW = 100.0, fromSx = 1.0, toW = 100.0, toSx = 2.0)
        assertEquals(overlayBoundsUnion(scales.fromStageBounds()!!, scales.toStageBounds()!!), scales.sweptStageBounds())
    }

    private fun turningSquare(fromDeg: Double, toDeg: Double): MatchedPair {
        fun slide(id: String, rotation: Double) = SlideSpec(
            id = id,
            nodes = listOf(
                NodeSpec(id = "square", frame = FrameSpec(400.0, 300.0, 100.0, 100.0), rotation = rotation, stack = ContainerPayload()),
            ),
        )
        return CrossSlideGeometry.matchCrossSlidePairs(slide("a", fromDeg), slide("b", toDeg)).pairs.single()
    }

    @Test
    fun `a matched node that turns sweeps unknown bounds`() {
        // 0 -> 90 degrees: both endpoint boxes are x 400-500, but at 45 degrees the corners reach x ~379-521.
        val turning = turningSquare(0.0, 90.0)
        assertEquals(turning.fromStageBounds(), turning.toStageBounds())
        assertNull(turning.sweptStageBounds())
        val panel = rect(510f, 250f, 400f, 200f) // touches only the turning square's intermediate corners
        assertFalse(overlayBoundsOverlap(panel, turning.fromStageBounds()))
        val entries = listOf(
            Entry("out:code", OverlayLayerRole.Exiting, panel),
            Entry("square", OverlayLayerRole.Matched, turning.sweptStageBounds()),
            Entry("in:code", OverlayLayerRole.Entering, panel),
        )
        val flipped = overlappingEntryBetween(entries, 0, 2) { overlayBoundsOverlap(panel, it.bounds) }
        assertTrue(flipped)
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(codePanel(), codePanel(), sameStacking = !flipped))
        // A constant rotation keeps every corner on a straight line, inside the endpoint boxes.
        val steady = turningSquare(30.0, 30.0)
        assertEquals(steady.fromStageBounds(), steady.sweptStageBounds())
    }

    private fun stackWithChild(clip: Boolean = false, cornerRadius: Double? = null) = NodeSpec(
        id = "exitStack",
        frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
        stack = ContainerPayload(
            clip = clip,
            surface = cornerRadius?.let { SurfaceSpec(cornerRadius = it) },
            children = listOf(NodeSpec(id = "far", frame = FrameSpec(150.0, 0.0, 50.0, 50.0), stack = ContainerPayload())),
        ),
    )

    @Test
    fun `an exiting container with an unclipped child keeps its source stacking`() {
        // Source [matched, exitStack], destination [incoming, matched]. The stack's frame is x 0-100, but its
        // unclipped child paints at x 150-200, over the matched node; the incoming panel spans x 0-200.
        val exitStack = stackWithChild()
        assertNull(overlayRootStageBounds(exitStack))
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(0f, 0f, 200f, 100f)),
            Entry("matched", OverlayLayerRole.Matched, rect(150f, 0f, 50f, 50f)),
            Entry("out:stack", OverlayLayerRole.Exiting, overlayRootStageBounds(exitStack)),
        )
        assertEquals(listOf("in:panel", "matched", "out:stack"), order)
    }

    @Test
    fun `a container keeps its frame bounds only when its children are clipped`() {
        val frame = Rect(0f, 0f, 100f, 100f)
        assertEquals(frame, overlayRootStageBounds(stackWithChild(clip = true)))
        assertEquals(frame, overlayRootStageBounds(stackWithChild(cornerRadius = 12.0)))
        assertNull(overlayRootStageBounds(stackWithChild(cornerRadius = 0.0)))
        assertEquals(Rect(128f, 200f, 928f, 680f), overlayRootStageBounds(codePanel()), "code panels clip to their frame")
        val unclipped = nestedChipPair().copy(fromNode = stackWithChild(), toNode = stackWithChild())
        assertNull(unclipped.fromStageBounds())
        assertNull(unclipped.toStageBounds())
    }

    @Test
    fun `an exiting panel stays above a matched shape whose stroke reaches it`() {
        // A rectangle at x 0-100 with a 40 px stroke paints to x 120, past the exiting panel at x 110.
        fun slide(id: String) = SlideSpec(
            id = id,
            nodes = listOf(
                NodeSpec(
                    id = "rect",
                    frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#ffffff", width = 40.0)),
                ),
            ),
        )
        val rectangle = CrossSlideGeometry.matchCrossSlidePairs(slide("a"), slide("b")).pairs.single()
        assertNull(rectangle.fromStageBounds())
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(0f, 0f, 400f, 100f)),
            Entry("rect", OverlayLayerRole.Matched, rectangle.fromStageBounds()),
            Entry("out:panel", OverlayLayerRole.Exiting, overlayRootStageBounds(codePanel(frame = FrameSpec(110.0, 0.0, 200.0, 100.0)))),
        )
        assertEquals(listOf("in:panel", "rect", "out:panel"), order)
    }

    @Test
    fun `only source entries between the two copies can flip the stacking`() {
        // Like s30 -> s31: [exitCode, enterHeading, enterCode]. The heading has unknown bounds, but it exists only on
        // the destination, where the incoming code panel already draws above it.
        val panel = rect(128f, 200f, 800f, 480f)
        fun between(role: OverlayLayerRole) = listOf(
            Entry("out:code", OverlayLayerRole.Exiting, panel),
            Entry("other", role, null),
            Entry("in:code", OverlayLayerRole.Entering, panel),
        )
        fun keeps(role: OverlayLayerRole) =
            unchangedKeepsStacking(between(role), 0, 2, { it.role }) { overlayBoundsOverlap(panel, it.bounds) }
        assertTrue(keeps(OverlayLayerRole.Entering))
        assertFalse(keeps(OverlayLayerRole.Exiting), "an outgoing node would jump from above the panel to below it")
        assertFalse(keeps(OverlayLayerRole.Matched), "a moving node is on both slides")
    }

    @Test
    fun `only checked renderers keep their frame bounds`() {
        val frame = FrameSpec(0.0, 0.0, 100.0, 100.0)
        val bounds = Rect(0f, 0f, 100f, 100f)
        fun stack(stroke: StrokeSpec?, clip: Boolean = false) = NodeSpec(
            id = "s",
            frame = frame,
            stack = ContainerPayload(clip = clip, surface = SurfaceSpec(fill = Fill.Solid("codeBackground"), stroke = stroke)),
        )
        assertEquals(bounds, overlayRootStageBounds(stack(stroke = null)))
        assertEquals(bounds, overlayRootStageBounds(stack(StrokeSpec("#ffffff", width = 8.0))), "a solid border is drawn inside")
        assertNull(overlayRootStageBounds(stack(StrokeSpec("#ffffff", width = 8.0, dash = listOf(4.0, 4.0)))), "a dashed stroke is centred")
        assertEquals(bounds, overlayRootStageBounds(stack(StrokeSpec("#ffffff", width = 8.0, dash = listOf(4.0, 4.0)), clip = true)))
        assertNull(overlayRootStageBounds(NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("Hi")))), "text can overhang")
        assertNull(overlayUnmatchedStageBounds(codePanel(), "zoom"), "a named unmatched effect can carry the node out")
        assertEquals(overlayRootStageBounds(codePanel()), overlayUnmatchedStageBounds(codePanel(), null))
    }

    @Test
    fun `a matched node without document-determined geometry has unknown bounds`() {
        val chip = nestedChipPair().copy(isDocumentDetermined = false)
        assertNull(chip.fromStageBounds())
        assertNull(chip.toStageBounds())
        assertTrue(overlayBoundsOverlap(rect(0f, 0f, 10f, 10f), chip.fromStageBounds()))
    }
}
