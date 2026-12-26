package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Quick arrow presses on a curve handle are one undo step, in the inspector of a build and of a transition. */
@OptIn(ExperimentalTestApi::class)
class CurveNudgeUndoTest {

    private val curve = Curve.Bezier(0.25, 0.1, 0.25, 1.0)

    private fun controller(): DocumentTimelineController {
        val box = NodeSpec(
            id = "box",
            frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, curve = curve)),
        )
        val deck = DeckDocument(
            id = "curve-nudge",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(box), transition = TransitionSpec(type = TransitionType.Dissolve, curve = curve)),
                SlideSpec(id = "s2", beats = listOf(BeatSpec())),
            ),
        )
        return DocumentTimelineController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
    }

    private fun ComposeUiTest.showHandles(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = controller) }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(HANDLES, useUnmergedTree = true).requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag(HANDLES, useUnmergedTree = true).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private val DocumentTimelineController.steps: Int get() = store.undoHistoryLabels().size

    /** Presses four arrows and expects one undo step. The presses must be less than a second apart. */
    private fun ComposeUiTest.checkOneStep(controller: DocumentTimelineController, curveNow: () -> Curve?) {
        val before = controller.store.document
        showHandles(controller)
        repeat(3) { press(Key.DirectionRight) }
        press(Key.DirectionUp)
        assertEquals<Curve?>(Curve.Bezier(0.4, 0.15, 0.25, 1.0), curveNow())
        assertEquals(1, controller.steps, "quick presses are one undo step")
        controller.performUndo()
        waitForIdle()
        assertEquals(before, controller.store.document)
    }

    @Test
    fun `quick presses on a build's curve are one undo step`() = runComposeUiTest {
        val c = controller()
        c.selectTrack(c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single().trackId)
        checkOneStep(c) { (c.store.document.slides[0].nodes.single().builds.single() as Build.Enter).curve }
    }

    @Test
    fun `quick presses on a transition's curve are one undo step`() = runComposeUiTest {
        val c = controller()
        c.selectTransitionHeader("s", "s2")
        checkOneStep(c) { c.store.document.slides[0].transition?.curve }
    }

    @Test
    fun `the other handle starts a new undo step`() = runComposeUiTest {
        val c = controller()
        c.selectTransitionHeader("s", "s2")
        showHandles(c)
        press(Key.DirectionRight)
        press(Key.Spacebar)
        press(Key.DirectionRight)
        assertEquals(2, c.steps)
    }

    private companion object {
        const val HANDLES = "ciacola-bezier-handles"
    }
}
