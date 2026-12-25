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
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * "Reset to transition" of a Magic Move text also removes the morph phases that were changed for that
 * text. It then plays the phases it has without an entry in the transition: those of its own morph,
 * else the transition's.
 */
@OptIn(ExperimentalTestApi::class)
class MagicMoveResetPhasesTest {

    private fun text(value: String, morph: TextMorphSpec? = null) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
        text = TextPayload(RichTextValue.Plain(value), morph = morph),
    )

    /** One text that changes on a 600 ms Magic Move. [entry] is its morph in the transition, [own] the arriving text's morph. */
    private fun controller(entry: TextMorphSpec? = null, own: TextMorphSpec? = null, phases: Phases? = null): DocumentTimelineController {
        val deck = DeckDocument(
            id = "mm-reset-phases",
            title = "Magic Move reset",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    nodes = listOf(text("one two")),
                    transition = TransitionSpec(
                        type = TransitionType.MagicMove,
                        durationMs = 600,
                        curve = Curve.Linear,
                        phases = phases,
                        text = if (entry == null) emptyMap() else mapOf("t" to entry),
                    ),
                ),
                SlideSpec(id = "b", nodes = listOf(text("one three", own))),
            ),
        )
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation("a", sceneIndex = 0, beatIndex = 0)
        return controller
    }

    private val DocumentTimelineController.bar
        get() = snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.fromSlideId == "a" && it.nodeId == "t" && it.isTextMorph }

    /** What the planner plays for the text, pieces included. */
    private val DocumentTimelineController.played get() = bar.trackPlan

    private val DocumentTimelineController.entry get() = store.document.slides[0].transition!!.text["t"]

    private fun ComposeUiTest.show(controller: DocumentTimelineController) {
        controller.selectTrack(controller.bar.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 1_400.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.resetButton() = onNodeWithTag("ciacola-mm-element-reset", useUnmergedTree = true)

    @Test
    fun `the button appears for changed phases and puts them back in one step`() = runComposeUiTest {
        val c = controller()
        val document = c.store.document
        val played = c.played
        show(c)
        resetButton().assertDoesNotExist()

        runOnIdle { assertTrue(c.updateTextMorphPhaseTiming(c.bar, SlotPhase.Move, durationMs = 1_400)) }
        waitForIdle()
        val changed = c.store.document
        assertNotEquals(played, c.played)

        resetButton().assertExists()
        resetButton().performScrollTo().performClick()
        waitForIdle()
        assertEquals(played, c.played)
        assertEquals(document, c.store.document, "no empty entry stays in the transition")
        resetButton().assertDoesNotExist()

        runOnIdle { c.store.undo() }
        assertEquals(changed, c.store.document, "one undo step")
    }

    @Test
    fun `a reset puts back phases that a resize of the bar wrote`() {
        val c = controller(phases = Phases(exit = Timing(durationMs = 2_000)))
        val document = c.store.document
        val played = c.played
        assertTrue(c.resizeTrackBarDuration(c.bar, 1_900, useActiveGesture = false))
        assertNotEquals(null, c.entry?.phases, "this length needs phases of the text's own")

        assertTrue(MagicMoveElementEdits.resetToTransition(c, c.bar))
        assertEquals(played, c.played)
        assertEquals(document, c.store.document)
    }

    @Test
    fun `a reset puts back the phases of the text's own morph`() {
        val c = controller(own = TextMorphSpec(by = MorphBy.Character, phases = Phases(move = Timing(durationMs = 900))))
        val document = c.store.document
        val played = c.played
        assertTrue(c.updateTextMorphPhaseTiming(c.bar, SlotPhase.Move, durationMs = 1_400))
        assertNotEquals(played, c.played)

        assertTrue(MagicMoveElementEdits.resetToTransition(c, c.bar))
        assertEquals(played, c.played)
        assertEquals(document, c.store.document)
    }

    @Test
    fun `a reset keeps how the text splits and the delays of its pieces`() {
        val c = controller(entry = TextMorphSpec(by = MorphBy.Character))
        assertTrue(c.updateTextMorphStagger(c.bar, ms = 30))
        assertTrue(c.setFragmentManualDelay(c.bar, c.fragmentSlotsFor(c.bar).last().address, 120))
        val document = c.store.document
        val played = c.played
        assertTrue(c.updateTextMorphPhaseTiming(c.bar, SlotPhase.Move, durationMs = 1_400))
        assertNotEquals(played, c.played)

        assertTrue(MagicMoveElementEdits.resetToTransition(c, c.bar))
        assertEquals(MorphBy.Character, c.entry?.by)
        assertEquals(30, c.entry?.stagger?.ms)
        assertEquals(played, c.played)
        assertEquals(document, c.store.document)
    }

    @Test
    fun `an entry without phases hides those of the text's own morph until a reset`() = runComposeUiTest {
        val phases = Phases(move = Timing(durationMs = 900))
        val stagger = Stagger(ms = 30)
        val c = controller(entry = TextMorphSpec(stagger = stagger), own = TextMorphSpec(phases = phases))
        show(c)
        resetButton().performScrollTo().performClick()
        waitForIdle()
        assertEquals(TextMorphSpec(phases = phases, stagger = stagger), c.entry)
        assertEquals(controller(own = TextMorphSpec(phases = phases, stagger = stagger)).played, c.played)
        resetButton().assertDoesNotExist()
    }

    /** A phase edit saves a copy of the transition's Move curve, which hides the text's own easing. */
    @Test
    fun `an easing set after a reset reaches the pieces`() {
        val c = controller(phases = Phases(move = Timing(durationMs = 600, curve = Curve.Linear)))
        assertTrue(c.updateTextMorphPhaseTiming(c.bar, SlotPhase.Move, durationMs = 1_400))
        MagicMoveElementEdits.resetToTransition(c, c.bar)

        assertTrue(MagicMoveElementEdits.setCurve(c, c.bar, Curve.EaseOut, useActiveGesture = false))
        val moving = c.played.pieces!!.slots.filter { it.phase == SlotPhase.Move }
        assertTrue(moving.isNotEmpty())
        assertEquals(setOf<Curve>(Curve.EaseOut), moving.mapTo(HashSet()) { it.curve })
    }

    /** Guard: passes without the fix too. */
    @Test
    fun `no button for a text that only splits in its own way`() = runComposeUiTest {
        val c = controller(entry = TextMorphSpec(by = MorphBy.Character, stagger = Stagger(ms = 30)))
        show(c)
        onNodeWithTag("ciacola-mm-element-easing", useUnmergedTree = true).assertExists()
        resetButton().assertDoesNotExist()
    }
}
