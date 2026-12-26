package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.ContentDecorator
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeBuilds
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.effects.LocalLoupeGeometryObserver
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A build on a loupe moves only its lens: the lens always fades or emerges, and the wrapped content stays. */
class LoupeBuildsRenderTest {

    private val modes = listOf(LoupeModes.GLASS, LoupeModes.CALLOUT)

    /** A loupe with a green square at 50..250, away from the target. A glass lens is flat red, at x 440..540. */
    private fun loupe(mode: String, vararg builds: Build) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 1000.0, 500.0),
        loupe = LoupePayload(
            mode = mode,
            target = "target",
            zoom = 2.0,
            size = if (mode == LoupeModes.GLASS) 100.0 else null,
            thickness = if (mode == LoupeModes.GLASS) 0.0 else null,
            lensFill = Fill.Solid("#FF0000"),
            children = listOf(
                box("target", FrameSpec(480.0, 240.0, 20.0, 20.0), "#FFFFFF"),
                box("wrapped", FrameSpec(50.0, 50.0, 200.0, 200.0), "#00FF00"),
            ),
        ),
        builds = builds.toList(),
    )

    private fun box(id: String, frame: FrameSpec, color: String) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)))

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "loupe-builds",
        stage = compactStage(1000, 500),
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
    )

    private fun enter(effect: String, by: DeliveryBy = DeliveryBy.Whole, curve: Curve? = Curve.Linear) =
        Build.Enter(beat = 1, effect = effect, by = by, durationMs = 1000, curve = curve)

    private fun exit(effect: String, by: DeliveryBy = DeliveryBy.Whole, curve: Curve? = Curve.Linear) =
        Build.Exit(beat = 1, effect = effect, by = by, durationMs = 1000, curve = curve)

    /** The loupe at [t] ms of its step. */
    private fun frame(node: NodeSpec, t: Float, reducedMotion: Boolean = false): EvaluatedNodeFrame {
        val deck = deck(node)
        val slide = deck.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = node,
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s", 0), t = t, effMs = 1000f),
            segmentPlan = SegmentPlanner.planSegment(deck, "s", beat = 1, reducedMotion = reducedMotion),
            stageSize = Size(1000f, 500f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = deck.themes["t"], baseTheme = resolveDeckTheme(deck, "t")),
            reducedMotion = reducedMotion,
        )
    }

    private fun lensAlpha(node: NodeSpec, t: Float) = frame(node, t).layerState.alpha

    private fun assertContentStays(node: NodeSpec, fraction: Float, reducedMotion: Boolean, label: String) {
        val config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = reducedMotion)
        DocumentStageHarness(deck(node), initialConfig = config).use { h ->
            h.settle(6)
            val (red, green, blue) = h.seekSegment(h.valueStateIndex(0, 0), fraction).pixelRgba(150, 150)
            assertTrue(red <= 8 && green >= 247 && blue <= 8, "$label: the wrapped square is $red, $green, $blue")
        }
    }

    @Test
    fun `a shader effect or by child leaves the wrapped content alone`() {
        for (mode in modes) {
            for (reducedMotion in listOf(false, true)) {
                val label = "$mode, reduced motion $reducedMotion"
                assertContentStays(loupe(mode, enter("trace")), 0.1f, reducedMotion, "trace in, $label")
                assertContentStays(loupe(mode, exit("trace")), 0.9f, reducedMotion, "trace out, $label")
                assertContentStays(loupe(mode, enter("dissolve", DeliveryBy.Child)), 0.1f, reducedMotion, "by child in, $label")
                assertContentStays(loupe(mode, exit("dissolve", DeliveryBy.Child)), 0.9f, reducedMotion, "by child out, $label")
            }
        }
    }

    @Test
    fun `an effect that does not fade by itself dissolves the lens`() {
        for (mode in modes) {
            for (effect in listOf("trace", "sparkle", "shimmer", "wipe", "iris", "moveIn")) {
                for ((t, shown) in listOf(0f to 0f, 250f to 0.25f, 750f to 0.75f, 1000f to 1f)) {
                    assertEquals(shown, lensAlpha(loupe(mode, enter(effect)), t), 0.01f, "$effect in, $mode, $t ms")
                    assertEquals(1f - shown, lensAlpha(loupe(mode, exit(effect)), t), 0.01f, "$effect out, $mode, $t ms")
                }
                assertNull(frame(loupe(mode, enter(effect)), 500f).contentEffect, "$effect, $mode")
                assertNull(frame(loupe(mode, enter(effect)), 500f, reducedMotion = true).contentEffect, "$effect, $mode, reduced motion")
            }
        }
    }

    @Test
    fun `a zoom without a fade dissolves the lens and a zoom with one keeps its own`() {
        fun zoom(vararg args: Pair<String, JsonPrimitive>) = loupe(LoupeModes.CALLOUT, enter("zoom").copy(args = args.toMap()))
        assertEquals(0.25f, lensAlpha(zoom("fade" to JsonPrimitive(false)), 250f), 0.01f)
        assertEquals(0.5f, lensAlpha(zoom("fadeWindow" to JsonPrimitive(0.5)), 250f), 0.01f)
    }

    @Test
    fun `the lens waits for the delay of the build and appear stays instant`() {
        val late = loupe(LoupeModes.CALLOUT, enter("wipe").copy(delayMs = 400))
        assertEquals(0f, lensAlpha(late, 300f))
        assertEquals(0.5f, lensAlpha(late, 900f), 0.01f)
        assertEquals(1f, lensAlpha(loupe(LoupeModes.CALLOUT, enter("appear")), 100f))
    }

    @Test
    fun `an exit and a later enter on one step fade the lens out and in again`() {
        val out = Build.Exit(id = "out", beat = 1, effect = "wipe", durationMs = 400, curve = Curve.Linear)
        val back = Build.Enter(beat = 1, effect = "trace", after = "lens#out", durationMs = 400, curve = Curve.Linear)
        val node = loupe(LoupeModes.CALLOUT, Build.Enter(beat = 0, effect = "dissolve"), out, back)
        for ((t, shown) in listOf(100f to 0.75f, 300f to 0.25f, 500f to 0.25f, 700f to 0.75f)) {
            assertEquals(shown, lensAlpha(node, t), 0.01f, "$t ms")
        }
    }

    @Test
    fun `emerge and melt move a glass lens and fade a callout`() {
        for ((effect, build) in listOf("emerge" to enter(LoupeGlass.EMERGE), "melt" to exit(LoupeGlass.MELT))) {
            val glass = frame(loupe(LoupeModes.GLASS, build), 250f)
            assertEquals(effect, glass.contentEffect?.effectId)
            assertEquals(0.25f, assertNotNull(glass.contentEffect).progress, 0.01f, effect)
            assertEquals(1f, glass.layerState.alpha, effect)

            val callout = frame(loupe(LoupeModes.CALLOUT, build), 250f)
            assertNull(callout.contentEffect, effect)
            assertEquals(if (effect == "emerge") 0.25f else 0.75f, callout.layerState.alpha, 0.01f, effect)
        }
    }

    @Test
    fun `emerge on the step that turns a callout into glass fades the callout`() {
        // The enter starts when the change before it has ended.
        val toGlass = Build.Change(beat = 1, durationMs = 400, set = buildJsonObject { putJsonObject("loupe") { put("mode", LoupeModes.GLASS) } })
        val frame = frame(loupe(LoupeModes.CALLOUT, toGlass, enter(LoupeGlass.EMERGE)), 650f)
        assertNull(frame.contentEffect)
        assertEquals(0.25f, frame.layerState.alpha, 0.01f)
    }

    @Test
    fun `a callout is drawn part of the way in while a wipe or emerge plays`() {
        for (build in listOf(enter("wipe"), enter(LoupeGlass.EMERGE), enter("dissolve"))) {
            var progress = 0f
            val config = DocumentRenderConfig(
                baseDensity = 1f,
                fontsDir = bundledFontsDirPath(),
                stageDecorator = ContentDecorator { inner ->
                    CompositionLocalProvider(LocalLoupeGeometryObserver provides { progress = it.progress }) { inner() }
                },
            )
            DocumentStageHarness(deck(loupe(LoupeModes.CALLOUT, build)), initialConfig = config).use { h ->
                h.settle(6)
                h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
                assertEquals(0.5f, progress, 0.05f, build.effect)
            }
        }
    }

    @Test
    fun `dissolve fades the lens of both modes as before`() {
        for (mode in modes) {
            assertEquals(0.25f, lensAlpha(loupe(mode, enter("dissolve")), 250f), 0.01f, mode)
            assertEquals(0.75f, lensAlpha(loupe(mode, exit("dissolve")), 250f), 0.01f, mode)
        }
    }

    @Test
    fun `a loupe in a container that builds in by child fades its lens`() {
        for (effect in listOf("trace", "wipe")) {
            val group = NodeSpec(
                id = "group",
                frame = FrameSpec(0.0, 0.0, 1000.0, 500.0),
                stack = ContainerPayload(children = listOf(loupe(LoupeModes.GLASS))),
                builds = listOf(enter(effect, DeliveryBy.Child)),
            )
            val delivery = assertNotNull(frame(group, 250f).childDeliveries["lens"], effect)
            assertNull(delivery.contentEffect, effect)
            assertEquals(0.25f, delivery.layerState.alpha, 0.01f, effect)
        }
    }

    /** Studio offers exactly the emphasis effects that the renderer shows on a loupe. */
    @Test
    fun `only the listed emphasis effects change a lens`() {
        val shown = BuildEffectRegistry.Standard.all.filter { it.isEmphasis && NodeKind.Loupe in it.supportedNodeKinds }.filter { decl ->
            val node = loupe(LoupeModes.CALLOUT, Build.Emphasis(beat = 1, effect = decl.id, durationMs = 1000))
            (1..19).any { abs(lensAlpha(node, it * 50f) - 1f) > 0.001f }
        }
        assertEquals(LoupeBuilds.EMPHASIS_EFFECTS, shown.mapTo(HashSet()) { it.id })
    }
}
