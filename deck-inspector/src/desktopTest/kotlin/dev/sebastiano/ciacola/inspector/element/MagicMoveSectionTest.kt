package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Design inspector's Magic Move section: rename an id with its references, set and pick a match key. */
@OptIn(ExperimentalTestApi::class)
class MagicMoveSectionTest {

    private fun box(id: String, match: String? = null, after: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = if (after != null) listOf(Build.Enter(beat = 1, effect = "dissolve", after = after)) else emptyList(),
    )

    private fun setup(titleMatch: String = "hero"): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "mm",
            slides = listOf(
                SlideSpec(id = "a", nodes = listOf(box("logo"), box("title", match = titleMatch)), transition = TransitionSpec(type = TransitionType.MagicMove)),
                SlideSpec(
                    id = "b",
                    beats = listOf(dev.sebastiano.ciacola.document.BeatSpec(), dev.sebastiano.ciacola.document.BeatSpec()),
                    nodes = listOf(
                        box("card"),
                        box("caption", after = "card"),
                        NodeSpec(id = "arrow", connector = ConnectorPayload(from = "card", to = "caption")),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("b", 0)
        controller.selectNode("card")
        return store to controller
    }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController, pending: PendingTextEdits? = null) {
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides pending) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("${MagicMoveSectionTags.SECTION}-header").performClick()
        waitForIdle()
    }

    private fun DeckDocumentStore.node(slide: String, id: String) =
        document.slides.first { it.id == slide }.nodes.firstOrNull { it.id == id }

    @Test
    fun renamingTheIdUpdatesReferencesInOneUndoStepAndKeepsTheSelection() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val field = onNodeWithTag(MagicMoveSectionTags.ID_FIELD, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("hero-card")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(null, store.node("b", "card"))
        assertEquals("hero-card", store.node("b", "caption")!!.builds.single().after)
        assertEquals("hero-card", store.node("b", "arrow")!!.connector!!.from)
        assertEquals("hero-card", c.selectedNodeId)
        assertEquals(listOf("Rename element id"), store.undoHistoryLabels())
        runOnIdle { store.undo() }
        assertEquals("card", store.node("b", "caption")!!.builds.single().after)
    }

    @Test
    fun aDuplicateIdIsFlaggedAndNotWritten() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val field = onNodeWithTag(MagicMoveSectionTags.ID_FIELD, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("caption")
        waitForIdle()
        onNodeWithTag(MagicMoveSectionTags.ID_ERROR, useUnmergedTree = true).assertExists()
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue(store.node("b", "card") != null)
        assertFalse(store.canUndo)
    }

    @Test
    fun theMatchFieldSetsAndClearsTheKey() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val field = onNodeWithTag(MagicMoveSectionTags.MATCH_FIELD, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("badge")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("badge", store.node("b", "card")!!.match)
        field.performTextReplacement("")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(null, store.node("b", "card")!!.match)
    }

    @Test
    fun aPairedKeyWithSpacesSurvivesConfirmingTheUnchangedMatchField() = runComposeUiTest {
        val (store, c) = setup(titleMatch = " hero ")
        val suggestion = c.matchSuggestionsFor("card").single { it.nodeId == "title" }
        assertTrue(c.pairNodeWith("b", "card", suggestion))
        assertEquals(" hero ", store.node("b", "card")!!.match)
        show(c)
        val field = onNodeWithTag(MagicMoveSectionTags.MATCH_FIELD, useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        onNodeWithTag(MagicMoveSectionTags.MATCH_ERROR, useUnmergedTree = true).assertDoesNotExist()
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(" hero ", store.node("b", "card")!!.match)
        assertEquals(listOf("Pair for Magic Move"), store.undoHistoryLabels())
    }

    @Test
    fun aMatchKeyAnotherElementOnTheSlideOwnsIsFlaggedAndNotWritten() = runComposeUiTest {
        val (store, c) = setup()
        c.selectLocation("a", 0)
        c.selectNode("logo")
        show(c)
        val field = onNodeWithTag(MagicMoveSectionTags.MATCH_FIELD, useUnmergedTree = true)
        field.performClick()
        // "title" on slide a already pairs by "hero".
        field.performTextReplacement("hero")
        waitForIdle()
        onNodeWithTag(MagicMoveSectionTags.MATCH_ERROR, useUnmergedTree = true).assertExists()
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(null, store.node("a", "logo")!!.match)
        assertFalse(store.canUndo)
    }

    @Test
    fun leavingTheDeckSavesTypedFieldsThatWereNeitherLeftNorDisposed() = runComposeUiTest {
        val (store, c) = setup()
        val pending = PendingTextEdits()
        show(c, pending)
        val field = onNodeWithTag(MagicMoveSectionTags.MATCH_FIELD, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("badge")
        waitForIdle()
        assertEquals(null, store.node("b", "card")!!.match, "Nothing is saved while the field keeps focus")
        // Quitting or switching decks flushes the registered fields before the guarded save.
        runOnIdle { pending.flushAll() }
        assertEquals("badge", store.node("b", "card")!!.match)
        assertEquals(listOf("Edit Magic Move match key"), store.undoHistoryLabels())
        // Leaving the field afterwards does not save a second time.
        runOnIdle { pending.flushAll() }
        assertEquals(1, store.undoHistoryLabels().size)
    }

    @Test
    fun typingThenMovingTheStageSavesToTheSlideWhereTheTypingBegan() = runComposeUiTest {
        // Both slides have an element "card", so the field would survive the move if it were keyed by id only.
        val doc = DeckDocument(
            id = "late",
            slides = listOf(
                SlideSpec(id = "a", nodes = listOf(box("card"))),
                SlideSpec(id = "b", nodes = listOf(box("card"))),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("a", 0)
        c.selectNode("card")
        show(c)

        val match = onNodeWithTag(MagicMoveSectionTags.MATCH_FIELD, useUnmergedTree = true)
        match.performClick()
        match.performTextReplacement("badge")
        val id = onNodeWithTag(MagicMoveSectionTags.ID_FIELD, useUnmergedTree = true)
        id.performClick()
        id.performTextReplacement("hero")
        // Move the stage to slide b and select its "card" while the id is still being typed.
        runOnIdle {
            c.selectLocation("b", 0)
            c.selectNode("card")
        }
        waitForIdle()

        assertEquals("badge", store.node("a", "card")?.match ?: store.node("a", "hero")?.match)
        assertEquals("hero", store.document.slides[0].nodes.single().id)
        val onB = store.node("b", "card")
        assertTrue(onB != null && onB.match == null, "slide b is untouched: ${store.document.slides[1].nodes}")
        assertEquals("b", c.activeSlide()?.id)
        assertEquals("card", c.selectedNodeId)
    }

    @Test
    fun thePairPickerOffersNeighbourKeysAndPairsInOneClick() = runComposeUiTest {
        val (store, c) = setup()
        assertEquals(listOf("hero", "logo"), c.matchSuggestionsFor("card").map { it.key })
        show(c)
        onNodeWithTag(MagicMoveSectionTags.PAIR_PICKER, useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("logo").performClick()
        waitForIdle()
        // An unkeyed neighbour gets the same key, so the two pair.
        assertEquals("logo", store.node("b", "card")!!.match)
        assertEquals("logo", store.node("a", "logo")!!.match)
        assertEquals(listOf("Pair for Magic Move"), store.undoHistoryLabels())
        assertTrue(NodeKeyEdits.matchSuggestions(store.document, "b", "card").none { it.key == "logo" })
    }

    @Test
    fun thePairPickerNamesAMagicMoveThatComesFromTheThemeOnStage() = runComposeUiTest {
        val doc = DeckDocument(
            id = "mm-theme",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(preset = "stageDark"),
                "light" to DeckThemeSpec(
                    preset = "stageLight",
                    motion = ThemeMotionDefaults(transition = TransitionSpec(type = TransitionType.MagicMove)),
                ),
            ),
            slides = listOf(SlideSpec(id = "a", nodes = listOf(box("title", match = "hero"))), SlideSpec(id = "b", nodes = listOf(box("card")))),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        c.stageThemeName = { "light" }
        c.selectLocation("b", 0)
        c.selectNode("card")
        show(c)
        onNodeWithTag(MagicMoveSectionTags.PAIR_PICKER, useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Slide 1 (previous, Magic Move) · match key", useUnmergedTree = true).assertExists()
    }
}
