package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.SpecimenTrackOverride
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A spring settles in its own time. The deck check reports a duration next to a spring, and Studio
 * turns the Duration field off, so picking a spring clears a duration that nothing reads any more.
 */
@OptIn(ExperimentalTestApi::class)
class SpringCurveDurationTest {

    private val spring = Curve.Spring(damping = 0.7, stiffness = 300.0)

    private fun box(id: String, x: Double = 0.0, magicMove: MagicMoveNodeMotion? = null, vararg builds: Build) = NodeSpec(
        id = id,
        magicMove = magicMove,
        frame = FrameSpec(x, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun words(value: String, vararg builds: Build) = NodeSpec(
        id = "words",
        frame = FrameSpec(0.0, 0.0, 800.0, 80.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds.toList(),
    )

    private fun controller(
        vararg nodes: NodeSpec,
        phases: Phases? = null,
        transition: TransitionSpec? = null,
        next: List<NodeSpec> = emptyList(),
    ) = DocumentTimelineController(
        store = DeckDocumentStore(
            DeckDocument(
                id = "springs",
                title = "Springs",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = listOf(
                    SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec(phases = phases)), nodes = nodes.toList(), transition = transition),
                    SlideSpec(id = "b", nodes = next),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    private fun DocumentTimelineController.ref(nodeId: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == nodeId }

    private fun DocumentTimelineController.build(nodeId: String) =
        store.document.slides[0].nodes.single { it.id == nodeId }.builds.single()

    private val DocumentTimelineController.transition get() = store.document.slides[0].transition!!

    private val DocumentTimelineController.stepPhases get() = store.document.slides[0].beats[1].phases!!

    private fun DocumentTimelineController.assertNoSpringError() =
        assertFalse(DeckDocumentCodec.validate(store.document).any { it.code == "DURATION_WITH_SPRING" })

    private fun ComposeUiTest.clickSpring(c: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = c) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-inspector-curve-spring", useUnmergedTree = true).performScrollTo().performClick()
        waitForIdle()
    }

    @Test
    fun `an animation drops its duration`() = runComposeUiTest {
        val c = controller(box("one", builds = arrayOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 500))))
        val before = c.store.document
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        c.selectTrack(c.ref("one").trackId)
        clickSpring(c)
        assertTrue(c.build("one").curve is Curve.Spring)
        assertNull(c.build("one").durationMs)
        c.assertNoSpringError()
        runOnIdle { c.store.undo() }
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun `typing keeps its duration, which still sets its length`() {
        val c = controller(words("Typed text", Build.Enter(beat = 1, effect = "keyboard", durationMs = 1500)))
        assertTrue(c.updateTrackCurve(c.ref("words"), spring))
        assertEquals(1500, c.build("words").durationMs)
        assertEquals(1500, c.ref("words").trackPlan.durationMs)
    }

    @Test
    fun `a transition drops its duration`() = runComposeUiTest {
        val c = controller(transition = TransitionSpec(type = TransitionType.Push, durationMs = 500))
        c.selectTransitionHeader("a", "b")
        clickSpring(c)
        assertTrue(c.transition.curve is Curve.Spring)
        assertNull(c.transition.durationMs)
        c.assertNoSpringError()
    }

    @Test
    fun `a Magic Move element drops its duration and the transition keeps its own`() {
        val c = controller(
            box("one"),
            transition = TransitionSpec(
                type = TransitionType.MagicMove,
                durationMs = 600,
                curve = Curve.Linear,
                elements = mapOf("one" to MagicMoveElementSpec(durationMs = 900)),
            ),
            next = listOf(box("one", x = 400.0)),
        )
        val bar = c.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.nodeId == "one" && it.magicMoveElement() != null }
        assertTrue(c.updateTrackCurve(bar, spring))
        assertEquals(mapOf("one" to MagicMoveElementSpec(curve = spring)), c.transition.elements)
        assertEquals(600, c.transition.durationMs)
        c.assertNoSpringError()
    }

    @Test
    fun `a specimen track drops its duration`() {
        val specimens = deckSpecimens {
            specimen("sweep.spec", "Sweep specimen") {
                track(name = "sweep", beat = 1, durationMs = 500, curve = Curve.Linear)
                content {}
            }
        }
        val node = NodeSpec(
            id = "sp",
            frame = FrameSpec(0.0, 0.0, 400.0, 300.0),
            specimen = SpecimenPayload(ref = "sweep.spec", tracks = mapOf("sweep" to SpecimenTrackOverride(durationMs = 900))),
        )
        val c = DocumentTimelineController(store = controller(node).store, specimens = specimens)
        val bar = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SpecimenTrackBar>().single()
        assertTrue(c.updateTrackCurve(bar, spring))
        val saved = c.store.document.slides[0].nodes.single().specimen!!.tracks
        assertEquals(mapOf("sweep" to SpecimenTrackOverride(curve = spring)), saved)
    }

    @Test
    fun `a phase of a build step and its animations drop their duration`() {
        val c = controller(
            box("none", builds = arrayOf(Build.Enter(beat = 1, effect = "dissolve"))),
            box("own", builds = arrayOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 500, curve = Curve.EaseIn))),
            phases = Phases(enter = Timing(delayMs = 100, durationMs = 1200)),
        )
        assertTrue(c.updateBeatPhaseTiming("a", 1, SlotPhase.Enter, curve = spring))
        assertEquals(Timing(delayMs = 100, curve = spring), c.stepPhases.enter)
        assertEquals(spring, c.build("own").curve)
        assertNull(c.build("own").durationMs)
        c.assertNoSpringError()
    }

    @Test
    fun `a phase of a build step keeps the duration that typing takes from it`() {
        val c = controller(
            words("Typed text", Build.Enter(beat = 1, effect = "keyboard")),
            phases = Phases(enter = Timing(durationMs = 1200)),
        )
        val before = c.ref("words").trackPlan.durationMs
        assertTrue(c.updateBeatPhaseTiming("a", 1, SlotPhase.Enter, curve = spring))
        assertEquals(1200, c.stepPhases.enter?.durationMs)
        assertEquals(before, c.ref("words").trackPlan.durationMs)
    }

    private fun leaving(motion: UnmatchedMotion?) = controller(
        box("gone", magicMove = motion?.let { MagicMoveNodeMotion(exit = it) }),
        transition = TransitionSpec(
            type = TransitionType.MagicMove,
            durationMs = 600,
            curve = Curve.Linear,
            phases = Phases(exit = Timing(durationMs = 300)),
        ),
    )

    @Test
    fun `a phase of a transition drops its duration`() {
        val c = leaving(motion = null)
        assertTrue(c.updateTransitionPhaseTiming("a", SlotPhase.Exit, curve = spring))
        assertEquals(Timing(curve = spring), c.transition.phases?.exit)
        c.assertNoSpringError()
    }

    @Test
    fun `a phase of a transition keeps the duration that an element with its own curve takes from it`() {
        val c = leaving(UnmatchedMotion(curve = Curve.EaseOut))
        assertTrue(c.updateTransitionPhaseTiming("a", SlotPhase.Exit, curve = spring))
        assertEquals(300, c.transition.phases?.exit?.durationMs)
    }

    @Test
    fun `a phase of a text change drops its duration`() {
        val set = buildJsonObject { putJsonObject("text") { put("value", "Alpha Gamma") } }
        val c = controller(words("Alpha Beta", Build.Change(beat = 1, durationMs = 600, curve = Curve.Linear, set = set)))
        assertTrue(c.updateTextMorphPhaseTiming(c.ref("words"), SlotPhase.Move, durationMs = 400))
        assertTrue(c.updateTextMorphPhaseTiming(c.ref("words"), SlotPhase.Move, curve = spring))
        val move = (c.build("words") as Build.Change).morph?.phases?.move
        assertEquals(spring, move?.curve)
        assertNull(move?.durationMs)
    }
}
