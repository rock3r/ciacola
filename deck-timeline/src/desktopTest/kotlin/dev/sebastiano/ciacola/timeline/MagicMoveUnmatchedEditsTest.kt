package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** Studio edits that give one unmatched Magic Move element its own effect, direction and timing. */
class MagicMoveUnmatchedEditsTest {

    private fun box(id: String, x: Double, y: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, y, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun deck() = DeckDocument(
        id = "mm-unmatched",
        title = "Magic Move",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "a",
                transition = TransitionSpec(
                    type = TransitionType.MagicMove,
                    durationMs = 600,
                    curve = Curve.Linear,
                    unmatchedEnter = "fadeMove",
                    direction = "up",
                ),
                nodes = listOf(box("shared", 0.0, 100.0), box("old", 0.0, 300.0)),
            ),
            SlideSpec(id = "b", nodes = listOf(box("shared", 400.0, 100.0), box("hook", 400.0, 300.0), box("twin", 400.0, 500.0))),
        ),
    )

    private fun setup(doc: DeckDocument = deck()): Pair<DeckDocumentStore, DocumentTimelineController> {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        return store to DocumentTimelineController(store = store)
    }

    private fun DocumentTimelineController.bar(id: String, kind: TrackKind) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.fromSlideId == "a" && it.nodeId == id && it.trackPlan.kind == kind }

    private fun DocumentTimelineController.enter(id: String) = bar(id, TrackKind.TransitionEnter)

    private fun DeckDocumentStore.motion(slide: Int, id: String) = document.slides[slide].nodes.single { it.id == id }.magicMove

    private val DeckDocumentStore.transition get() = document.slides[0].transition!!

    @Test
    fun unmatchedBarsAreRecognisedAndMatchedOnesAreNot() {
        val (_, c) = setup()
        assertNotNull(c.enter("hook").magicMoveUnmatchedElement(c.store.document))
        assertNotNull(c.bar("old", TrackKind.TransitionExit).magicMoveUnmatchedElement(c.store.document))
        assertNull(c.bar("shared", TrackKind.TransitionMove).magicMoveUnmatchedElement(c.store.document))
    }

    @Test
    fun eachFieldWritesOnlyThatElementsSide() {
        val (store, c) = setup()
        assertTrue(MagicMoveUnmatchedEdits.setEffect(c, c.enter("hook"), "moveIn"))
        assertTrue(MagicMoveUnmatchedEdits.setDirection(c, c.enter("hook"), "left"))
        assertTrue(MagicMoveUnmatchedEdits.setDelay(c, c.enter("hook"), 150, useActiveGesture = false))
        assertTrue(MagicMoveUnmatchedEdits.setDuration(c, c.enter("hook"), 900, useActiveGesture = false))
        assertTrue(MagicMoveUnmatchedEdits.setCurve(c, c.enter("hook"), Curve.EaseOut, useActiveGesture = false))
        assertEquals(
            MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "moveIn", direction = "left", delayMs = 150, durationMs = 900, curve = Curve.EaseOut)),
            store.motion(1, "hook"),
        )
        assertNull(store.motion(1, "twin"), "The other newcomer is untouched")
        assertEquals("fadeMove", store.transition.unmatchedEnter, "The transition's own settings are untouched")

        val hook = c.enter("hook").trackPlan
        assertEquals(150, hook.startMs)
        assertEquals(900, hook.durationMs)
        assertEquals(Curve.EaseOut, hook.curve)
        assertEquals(0, c.enter("twin").trackPlan.startMs)
        assertEquals(600, c.enter("twin").trackPlan.durationMs)

        // Every field is its own undo step.
        store.undo()
        assertEquals(null, store.motion(1, "hook")?.enter?.curve)
        assertEquals(900, store.motion(1, "hook")?.enter?.durationMs)
    }

    @Test
    fun clearingTheLastFieldRemovesTheMagicMoveObject() {
        val (store, c) = setup()
        MagicMoveUnmatchedEdits.setDelay(c, c.bar("old", TrackKind.TransitionExit), 80, useActiveGesture = false)
        assertEquals(MagicMoveNodeMotion(exit = UnmatchedMotion(delayMs = 80)), store.motion(0, "old"))
        MagicMoveUnmatchedEdits.setDelay(c, c.bar("old", TrackKind.TransitionExit), null, useActiveGesture = false)
        assertNull(store.motion(0, "old"), "An empty side is never saved")
    }

    /** Args belong to one effect, and Studio has no control to remove them from this motion. */
    @Test
    fun anotherEffectDoesNotKeepTheArgsOfTheOldOne() {
        val deck = deck()
        val motion = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "fadeMove", args = mapOf("distance" to JsonPrimitive(120))))
        val slides = deck.slides.map { slide ->
            slide.copy(nodes = slide.nodes.map { if (it.id == "hook") it.copy(magicMove = motion) else it })
        }
        val (store, c) = setup(deck.copy(slides = slides))
        for (effect in listOf("flip", "rise")) {
            assertTrue(MagicMoveUnmatchedEdits.setEffect(c, c.enter("hook"), effect))
            assertEquals(MagicMoveNodeMotion(enter = UnmatchedMotion(effect = effect)), store.motion(1, "hook"))
            store.undo()
        }
        assertTrue(MagicMoveUnmatchedEdits.setEffect(c, c.enter("hook"), null), "The transition's own effect is fadeMove too")
        assertEquals(motion.enter!!.args, store.motion(1, "hook")?.enter?.args)
    }

    @Test
    fun aSpringClearsTheOwnDuration() {
        val (store, c) = setup()
        MagicMoveUnmatchedEdits.setDuration(c, c.enter("hook"), 900, useActiveGesture = false)
        MagicMoveUnmatchedEdits.setCurve(c, c.enter("hook"), Curve.Spring(damping = 0.7, stiffness = 300.0), useActiveGesture = false)
        assertNull(store.motion(1, "hook")?.enter?.durationMs)
    }

    @Test
    fun resizingAndRecurvingAnUnmatchedBarWritesOnlyThatElement() {
        val (store, c) = setup()
        assertTrue(c.resizeTrackBarDuration(c.enter("hook"), 840, useActiveGesture = false))
        assertTrue(c.updateTrackCurve(c.enter("hook"), Curve.EaseIn, useActiveGesture = false))
        assertEquals(UnmatchedMotion(durationMs = 840, curve = Curve.EaseIn), store.motion(1, "hook")?.enter)
        assertEquals(600, store.transition.durationMs)
        assertEquals(Curve.Linear, store.transition.curve)
        assertNull(store.transition.phases, "The shared enter phase is untouched")
        assertEquals(840, c.enter("hook").trackPlan.durationMs)
        assertEquals(600, c.enter("twin").trackPlan.durationMs)
        assertEquals(Curve.Linear, c.enter("twin").trackPlan.curve)
    }

    @Test
    fun draggingAnUnmatchedBarWritesTheStaggerOffsetAfterItsOwnDelay() {
        val (store, c) = setup()
        MagicMoveUnmatchedEdits.setDelay(c, c.enter("hook"), 200, useActiveGesture = false)
        assertTrue(c.dragTrackBarStart(c.enter("hook"), 260, useActiveGesture = false))
        assertEquals(60, store.transition.stagger?.manual?.get("hook"), "Relative to its own delay of 200")
        assertEquals(260, c.enter("hook").trackPlan.startMs)
        assertEquals(200, store.motion(1, "hook")?.enter?.delayMs, "A drag never rewrites the delay")
    }

    @Test
    fun resetRemovesMotionAndStaggerOffsetInOneStep() {
        val (store, c) = setup()
        MagicMoveUnmatchedEdits.setEffect(c, c.enter("hook"), "moveIn")
        MagicMoveUnmatchedEdits.setDelay(c, c.enter("hook"), 100, useActiveGesture = false)
        c.dragTrackBarStart(c.enter("hook"), 140, useActiveGesture = false)
        assertTrue(MagicMoveUnmatchedEdits.hasOwnMotion(store.document, c.activeThemeName, c.enter("hook")))

        assertTrue(MagicMoveUnmatchedEdits.resetToTransition(c, c.enter("hook")))
        assertNull(store.motion(1, "hook"))
        assertNull(store.transition.stagger?.manual?.get("hook"))
        assertEquals(0, c.enter("hook").trackPlan.startMs)

        store.undo()
        assertEquals(40, store.transition.stagger?.manual?.get("hook"), "Undo restores everything at once")
        assertEquals(UnmatchedMotion(effect = "moveIn", delayMs = 100), store.motion(1, "hook")?.enter)
    }

    /** [deck], where the slide has no transition of its own and the theme has the Magic Move with [stagger]. */
    private fun inheritingDeck(stagger: Stagger? = null) = deck().let { d ->
        val transition = d.slides[0].transition!!.copy(stagger = stagger)
        d.copy(
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(transition = transition))),
            slides = listOf(d.slides[0].copy(transition = null), d.slides[1]),
        )
    }

    @Test
    fun resetLeavesASlideOnTheThemesTransition() {
        val doc = inheritingDeck()
        val (store, c) = setup(doc)
        assertTrue(MagicMoveUnmatchedEdits.setEffect(c, c.enter("hook"), "moveIn"))
        assertNull(store.document.slides[0].transition, "The effect is saved on the element only")

        assertTrue(MagicMoveUnmatchedEdits.resetToTransition(c, c.enter("hook")))
        assertNull(store.document.slides[0].transition, "The slide still follows the theme")
        assertEquals(doc.slides, store.document.slides)

        store.undo()
        assertEquals(UnmatchedMotion(effect = "moveIn"), store.motion(1, "hook")?.enter, "One undo brings the effect back")
        store.undo()
        assertEquals(doc.slides, store.document.slides)
    }

    @Test
    fun resetRemovesAStaggerOffsetThatComesFromTheTheme() {
        val doc = inheritingDeck(Stagger(manual = mapOf("hook" to 40, "twin" to 70)))
        val (store, c) = setup(doc)
        assertTrue(MagicMoveUnmatchedEdits.resetToTransition(c, c.enter("hook")))
        assertEquals(mapOf("twin" to 70), store.document.slides[0].transition?.stagger?.manual)
        assertEquals(doc.themes, store.document.themes, "The theme keeps its own")

        store.undo()
        assertEquals(doc.slides, store.document.slides)
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun theInspectorShowsOverridesAndResetsThem() = runComposeUiTest {
        val (store, c) = setup()
        MagicMoveUnmatchedEdits.setEffect(c, c.enter("hook"), "moveIn")
        MagicMoveUnmatchedEdits.setDelay(c, c.enter("hook"), 120, useActiveGesture = false)
        c.selectTrack(c.enter("hook").trackId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(380.dp, 2400.dp)) { DocumentTimelineRightInspector(controller = c) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-section-magic-move-unmatched", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-mm-unmatched-caption", useUnmergedTree = true).assertTextContains("Arrives on slide 2", substring = true)
        onNodeWithTag("ciacola-mm-unmatched-order", useUnmergedTree = true).assertTextContains("of 2 unmatched objects to arrive", substring = true)
        onNodeWithTag("ciacola-mm-unmatched-direction-modified-dot", useUnmergedTree = true).assertDoesNotExist()

        // A modified dot resets just its own field.
        onNodeWithTag("ciacola-mm-unmatched-delay-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(UnmatchedMotion(effect = "moveIn"), store.motion(1, "hook")?.enter)
        onNodeWithTag("ciacola-mm-unmatched-delay-modified-dot", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-mm-unmatched-effect-modified-dot", useUnmergedTree = true).assertIsDisplayed()

        // "Reset to transition" clears the rest, and then hides itself.
        onNodeWithTag("ciacola-mm-unmatched-reset", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(store.motion(1, "hook"))
        onNodeWithTag("ciacola-mm-unmatched-reset", useUnmergedTree = true).assertDoesNotExist()

        // The link opens the transition-wide settings.
        onNodeWithTag("ciacola-mm-unmatched-open-transition", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-section-magic-move-unmatched", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aNodeInsideAnUnmatchedContainerGetsNoMotionOfItsOwn() {
        // Playback carries a nested object with its unmatched container, so its bar offers no own
        // motion. A resize writes nothing: the shared enter phase would retime every other object.
        val column = NodeSpec(
            id = "column",
            frame = FrameSpec(800.0, 300.0, 200.0, 200.0),
            stack = ContainerPayload(children = listOf(box("child", 0.0, 0.0))),
        )
        val doc = deck().let { d -> d.copy(slides = listOf(d.slides[0], d.slides[1].copy(nodes = d.slides[1].nodes + column))) }
        val (store, c) = setup(doc)
        assertNotNull(c.enter("column").magicMoveUnmatchedElement(store.document))
        assertNull(c.enter("child").magicMoveUnmatchedElement(store.document))

        assertFalse(c.resizeTrackBarDuration(c.enter("child"), 840, useActiveGesture = false))
        assertNull(store.document.slides[1].nodes.single { it.id == "column" }.stack!!.children.single().magicMove)
        assertNull(store.transition.phases, "The shared enter phase is untouched")
    }
}
