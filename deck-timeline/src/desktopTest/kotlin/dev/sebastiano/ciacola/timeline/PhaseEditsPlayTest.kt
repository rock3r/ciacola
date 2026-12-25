package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The phases of a Build Step show the timing that plays, and an edit changes what plays. */
@OptIn(ExperimentalTestApi::class)
class PhaseEditsPlayTest {

    private val spring = Curve.Spring(damping = 0.7, stiffness = 300.0)

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 100.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun controller(vararg nodes: NodeSpec, phases: Phases? = null, transition: TransitionSpec? = null) =
        DocumentTimelineController(
            DeckDocumentStore(
                DeckDocument(
                    id = "phase-edits",
                    defaultTheme = "dark",
                    themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                    slides = listOf(
                        SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec(phases = phases)), nodes = nodes.toList(), transition = transition),
                        SlideSpec(id = "b"),
                    ),
                ),
                initialLoad = DeckLoadState.Loaded,
            ),
        )

    private fun DocumentTimelineController.ref(nodeId: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == nodeId }

    private fun DocumentTimelineController.plan(nodeId: String) = ref(nodeId).trackPlan

    private fun ComposeUiTest.show(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.showStep(controller: DocumentTimelineController) {
        controller.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        controller.selectBeatHeader("a", 1)
        show(controller)
    }

    private fun ComposeUiTest.field(name: String) = onNodeWithTag("ciacola-scrub-input-$name", useUnmergedTree = true)

    private fun ComposeUiTest.enter(name: String, text: String) {
        field(name).performScrollTo().performClick()
        waitForIdle()
        field(name).performTextReplacement(text)
        field(name).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun ComposeUiTest.shown(name: String): String =
        field(name).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `a typed phase delay keeps the length and the own curve of each effect`() = runComposeUiTest {
        val c = controller(
            box("one", Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
            box("two", Build.Enter(beat = 1, effect = "pop")),
        )
        val before = c.plan("two")
        assertTrue(before.useEffectDefaultCurve, "a pop plays its own curve")
        showStep(c)
        enter("beat-phase-enter-delay", "150")
        assertEquals(Phases(enter = Timing(delayMs = 150)), c.store.document.slides[0].beats[1].phases)
        val after = c.plan("two")
        assertEquals(150, after.startMs)
        assertEquals(before.durationMs, after.durationMs)
        assertTrue(after.useEffectDefaultCurve, "a pop still plays its own curve")
    }

    @Test
    fun `a typed phase duration changes animations that have their own`() = runComposeUiTest {
        val c = controller(
            box("own", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500)),
            box("none", Build.Enter(beat = 1, effect = "dissolve")),
            box("leaving", Build.Exit(beat = 1, effect = "dissolve", durationMs = 400)),
        )
        val before = c.store.document
        showStep(c)
        assertEquals("500", shown("beat-phase-enter-duration"))
        enter("beat-phase-enter-duration", "900")
        assertEquals("900", shown("beat-phase-enter-duration"))
        assertEquals(listOf(900, 900, 400), listOf("own", "none", "leaving").map { c.plan(it).durationMs })
        runOnIdle { c.store.undo() }
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun `a phase shows the duration that plays, not the one the animation overrides`() {
        val c = controller(
            box("own", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500)),
            phases = Phases(enter = Timing(durationMs = 1200, curve = Curve.EaseIn)),
        )
        assertEquals(500, c.plan("own").durationMs)
        assertEquals(500, c.resolvedBeatPhases("a", 1).enter.durationMs)
    }

    @Test
    fun `a phase curve changes animations that have their own`() {
        val c = controller(box("own", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500, curve = Curve.EaseIn)))
        assertTrue(c.updateBeatPhaseTiming("a", 1, SlotPhase.Enter, curve = Curve.Linear))
        assertEquals(Curve.Linear, c.plan("own").curve)
        assertEquals(500, c.plan("own").durationMs)
    }

    @Test
    fun `the Move phase shows and changes an emphasis, one pass long`() {
        val c = controller(box("own", Build.Emphasis(beat = 1, effect = "pulse", durationMs = 300, repeat = BuildRepeat.Count(2))))
        assertEquals(300, c.resolvedBeatPhases("a", 1).move.durationMs)
        assertTrue(c.updateBeatPhaseTiming("a", 1, SlotPhase.Move, durationMs = 400))
        assertEquals(800, c.plan("own").durationMs)
    }

    @Test
    fun `a spring sets the length of a phase`() = runComposeUiTest {
        val c = controller(box("own", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500, curve = spring)))
        showStep(c)
        assertEquals(c.plan("own").durationMs.toString(), shown("beat-phase-enter-duration"))
        field("beat-phase-enter-duration").performScrollTo().assertIsNotEnabled()
        field("beat-phase-enter-delay").assertIsEnabled()
        onNodeWithTag("ciacola-beat-phase-enter-resize", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-beat-phase-exit-resize", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a spring sets the length of an animation`() = runComposeUiTest {
        val c = controller(
            box("springy", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500, curve = spring)),
            box("plain", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500)),
        )
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        c.selectTrack(c.ref("springy").trackId)
        show(c)
        field("track-duration").performScrollTo().assertIsNotEnabled()
        val before = c.store.document
        assertFalse(c.resizeTrackBarDuration(c.ref("springy"), 900, useActiveGesture = false))
        assertEquals(before, c.store.document)
        runOnIdle { c.selectTrack(c.ref("plain").trackId) }
        waitForIdle()
        field("track-duration").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `only a bar whose length can change has a handle`() = runComposeUiTest {
        val c = controller(
            box("springy", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500, curve = spring)),
            box("plain", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500)),
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_280.dp, 620.dp)) { DocumentTimelineStudioPanel(controller = c) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-track-bar-${c.ref("springy").trackId}", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-track-resize-${c.ref("springy").trackId}", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-track-resize-${c.ref("plain").trackId}", useUnmergedTree = true).assertExists()
    }

    /** `keyboard` fits its keystrokes into the duration, so a spring does not set the length. */
    private fun typing() = controller(
        NodeSpec(
            id = "typed",
            frame = FrameSpec(0.0, 100.0, 300.0, 60.0),
            text = TextPayload(value = RichTextValue.Plain("Typed text")),
            builds = listOf(Build.Enter(beat = 1, effect = "keyboard", durationMs = 1500, curve = spring)),
        ),
    )

    @Test
    fun `typing with a spring keeps an editable length`() = runComposeUiTest {
        val c = typing()
        assertEquals(1500, c.plan("typed").durationMs)
        c.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 1)
        c.selectTrack(c.ref("typed").trackId)
        show(c)
        enter("track-duration", "1800")
        assertEquals(1800, c.plan("typed").durationMs)
        assertTrue(c.ref("typed").hasEditableLength, "its bar has a handle")
        assertTrue(c.resizeTrackBarDuration(c.ref("typed"), 900, useActiveGesture = false))
        assertEquals(900, c.plan("typed").durationMs)
    }

    @Test
    fun `a phase that types with a spring keeps an editable length`() = runComposeUiTest {
        val c = typing()
        showStep(c)
        assertEquals("1500", shown("beat-phase-enter-duration"))
        onNodeWithTag("ciacola-beat-phase-enter-resize", useUnmergedTree = true).assertExists()
        enter("beat-phase-enter-duration", "900")
        assertEquals("900", shown("beat-phase-enter-duration"))
        assertEquals(900, c.plan("typed").durationMs)
    }

    @Test
    fun `a phase with a spring next to another animation keeps an editable length`() = runComposeUiTest {
        val c = controller(
            box("springy", Build.Enter(beat = 1, effect = "dissolve", durationMs = 700, curve = spring)),
            box("plain", Build.Enter(beat = 1, effect = "dissolve", durationMs = 500)),
        )
        val springLength = c.plan("springy").durationMs
        showStep(c)
        assertEquals("500", shown("beat-phase-enter-duration"))
        onNodeWithTag("ciacola-beat-phase-enter-resize", useUnmergedTree = true).assertExists()
        enter("beat-phase-enter-duration", "900")
        assertEquals("900", shown("beat-phase-enter-duration"))
        assertEquals(900, c.plan("plain").durationMs)
        assertEquals(springLength, c.plan("springy").durationMs)
    }

    @Test
    fun `a spring sets the length of a transition`() = runComposeUiTest {
        val c = controller(transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500, curve = spring))
        val played = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>().single().trackPlan
        c.selectTransitionHeader("a", "b")
        show(c)
        assertEquals(played.durationMs.toString(), shown("transition-duration"))
        field("transition-duration").performScrollTo().assertIsNotEnabled()
    }
}
