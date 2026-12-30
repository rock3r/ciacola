package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The Path menu of a Magic Move element that turns or changes its size: its arcs bend the move that the stage shows. */
@OptIn(ExperimentalTestApi::class)
class MagicMoveArcMenuTest {

    private fun card(x: Double, y: Double, w: Double, rotation: Double = 0.0) = NodeSpec(
        id = "card",
        frame = FrameSpec(x, y, w, 100.0),
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    /** Each slide has a row of its own ([rowId]), so the card travels by itself and not inside its row. */
    private fun inRow(rowId: String, card: NodeSpec) =
        NodeSpec(id = rowId, frame = FrameSpec(100.0, 100.0, 1_000.0, 200.0), row = ContainerPayload(children = listOf(card)))

    /** Shows the Animate pane for the move of the card from [from] to [to], and opens the Path menu. */
    private fun ComposeUiTest.openPathMenu(from: NodeSpec, to: NodeSpec): DocumentTimelineController {
        val deck = DeckDocument(
            id = "mm-arc",
            title = "Magic Move arc",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "a", transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600), nodes = listOf(from)),
                SlideSpec(id = "b", nodes = listOf(to)),
            ),
        )
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 0)
        val bar = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.nodeId == "card" && it.trackPlan.kind == TrackKind.TransitionMove }
        controller.selectTrack(bar.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1_400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        // A menu opens from the pointer, not from a semantics click.
        onNodeWithTag("ciacola-mm-element-path", useUnmergedTree = true).performScrollTo().performMouseInput { click() }
        waitForIdle()
        return controller
    }

    /** Picks "Arc up". Returns how far the card is from its straight move by [chord], halfway. */
    private fun ComposeUiTest.bendOfArcUp(controller: DocumentTimelineController, chord: Offset): Offset {
        onNodeWithText("Arc up").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        val path = assertNotNull(controller.store.document.slides[0].transition?.elements?.get("card")?.path)
        return assertNotNull(MagicMoveTrajectory.of(path)).at(0.5f, chord) - chord / 2f
    }

    @Test
    fun `an arc of a card that turns bends away from the line of its move`() = runComposeUiTest {
        // The centre goes straight down by 300. The turn takes the top-left corner to the right.
        val controller = openPathMenu(card(200.0, 100.0, w = 800.0), card(200.0, 400.0, w = 800.0, rotation = 90.0))
        val bend = bendOfArcUp(controller, Offset(0f, 300f))
        assertEquals(-120f, bend.x, 0.5f, "the arc goes left of a move down, by its height")
        assertEquals(0f, bend.y, 0.5f)
    }

    @Test
    fun `a card that only grows to the right can have an arc`() = runComposeUiTest {
        val controller = openPathMenu(card(100.0, 100.0, w = 100.0), card(100.0, 100.0, w = 500.0))
        val bend = bendOfArcUp(controller, Offset(200f, 0f))
        assertEquals(0f, bend.x, 0.5f)
        assertEquals(-120f, bend.y, 0.5f)
    }

    @Test
    fun `a card that turns in place has no arc`() = runComposeUiTest {
        openPathMenu(card(100.0, 100.0, w = 300.0), card(100.0, 100.0, w = 300.0, rotation = 90.0))
        onNodeWithText("Arc up").assertDoesNotExist()
    }

    @Test
    fun `a card in a row that only gets wider has no arc`() = runComposeUiTest {
        // The document does not say where the row places it, so there is no known move to bend.
        openPathMenu(inRow("first", card(0.0, 0.0, w = 100.0)), inRow("second", card(0.0, 0.0, w = 300.0)))
        onNodeWithText("Arc up").assertDoesNotExist()
    }
}
