package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The divider above Speaker Notes: the notes fill their pane, collapse to a header, and the position is saved. */
@OptIn(ExperimentalTestApi::class)
class StudioSpeakerNotesSplitTest {

    private val header = "${SpeakerNotesPanelTags.SECTION}-header"

    private fun ComposeUiTest.showInspector(
        splitFraction: Float = DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION,
        persisted: MutableList<Float> = mutableListOf(),
    ): StudioWorkspaceController {
        val doc = loadFoundationTestDocument()
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val elementController = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = elementController,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
            initialSpeakerNotesSplitFraction = splitFraction,
        ).also { it.onSpeakerNotesSplitPersisted = { f -> persisted += f } }
        elementController.selectLocation(doc.slides.first().id, 0)
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(doc), config = DocumentRenderConfig())
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val scope = rememberCoroutineScope()
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 680.dp)) { StudioUnifiedInspectorPane(workspace = workspace, animatic = animatic, scope = scope) }
            }
        }
        waitForIdle()
        return workspace
    }

    private fun ComposeUiTest.bounds(tag: String): Rect =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun ComposeUiTest.settle() {
        waitForIdle()
        mainClock.advanceTimeBy(SPEAKER_NOTES_SPLIT_PERSIST_DEBOUNCE_MS * 3)
        waitForIdle()
    }

    @Test
    fun `the notes sit in the bottom pane of a split and the field fills it`() = runComposeUiTest {
        showInspector()
        onNodeWithTag(StudioInspectorPaneTags.NOTES_SPLIT, useUnmergedTree = true).fetchSemanticsNode()
        val tabPane = bounds(StudioInspectorPaneTags.TAB_PANE)
        val notesPane = bounds(StudioInspectorPaneTags.NOTES_PANE)
        val field = bounds(SpeakerNotesPanelTags.FIELD)
        val headerBounds = bounds(header)

        assertTrue(notesPane.top >= tabPane.bottom, "the notes pane is under the tab pane")
        assertTrue(notesPane.bottom > 670f, "the notes pane reaches the bottom of the inspector")
        assertTrue(field.top >= headerBounds.bottom, "the field is under the notes header")
        // The field takes all the pane's height under the header, less the section's bottom padding.
        assertTrue(abs(notesPane.bottom - field.bottom - 10f) <= 2f, "the field reaches the bottom of its pane: $field in $notesPane")
        assertTrue(field.height > notesPane.height - headerBounds.height - 20f, "the field fills its pane: $field in $notesPane")
    }

    @Test
    fun `collapsing the notes removes the split and expanding them restores it`() = runComposeUiTest {
        showInspector(splitFraction = 0.5f)
        val before = bounds(StudioInspectorPaneTags.NOTES_PANE)

        onNodeWithTag(header, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(StudioInspectorPaneTags.NOTES_SPLIT, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).assertDoesNotExist()
        val collapsedHeader = bounds(header)
        assertTrue(collapsedHeader.bottom > 676f, "only the header shows, at the bottom: $collapsedHeader")
        assertTrue(abs(bounds(StudioInspectorPaneTags.TAB_PANE).bottom - collapsedHeader.top) <= 2f, "the tab takes the rest")

        onNodeWithTag(header, useUnmergedTree = true).performClick()
        waitForIdle()
        val after = bounds(StudioInspectorPaneTags.NOTES_PANE)
        assertEquals(before.top, after.top, 1f, "the divider comes back where it was")
    }

    @Test
    fun `dragging the divider up grows the notes and saves the position`() = runComposeUiTest {
        val persisted = mutableListOf<Float>()
        val workspace = showInspector(persisted = persisted)
        settle()
        assertTrue(persisted.isEmpty(), "opening the inspector saves nothing")
        val before = bounds(StudioInspectorPaneTags.NOTES_PANE)
        val split = bounds(StudioInspectorPaneTags.NOTES_SPLIT)

        onNodeWithTag(StudioInspectorPaneTags.NOTES_SPLIT, useUnmergedTree = true).performTouchInput {
            // Just above the divider line: the notes pane is drawn over the lower half of the handle.
            val dividerY = before.top - split.top - 3f
            down(Offset(centerX, dividerY))
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -40f))
            moveBy(Offset(0f, -40f))
            up()
        }
        settle()
        val after = bounds(StudioInspectorPaneTags.NOTES_PANE)
        assertTrue(after.height > before.height + 80f, "the notes grew: $before -> $after")
        assertEquals(1, persisted.size, "the new position is saved once the divider rests")
        assertTrue(persisted.single() < DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION)
        assertEquals(persisted.single(), workspace.speakerNotesSplitFraction)
    }

    @Test
    fun `the divider cannot squash the tab or the notes`() = runComposeUiTest {
        showInspector()
        val split = bounds(StudioInspectorPaneTags.NOTES_SPLIT)
        onNodeWithTag(StudioInspectorPaneTags.NOTES_SPLIT, useUnmergedTree = true).performTouchInput {
            down(Offset(centerX, bounds(StudioInspectorPaneTags.NOTES_PANE).top - split.top - 3f))
            repeat(20) { moveBy(Offset(0f, -60f)) }
            up()
        }
        waitForIdle()
        assertTrue(bounds(StudioInspectorPaneTags.TAB_PANE).height >= SPEAKER_NOTES_SPLIT_TAB_MIN_HEIGHT_DP - 1f)

        onNodeWithTag(StudioInspectorPaneTags.NOTES_SPLIT, useUnmergedTree = true).performTouchInput {
            down(Offset(centerX, bounds(StudioInspectorPaneTags.NOTES_PANE).top - split.top - 3f))
            repeat(20) { moveBy(Offset(0f, 60f)) }
            up()
        }
        waitForIdle()
        assertTrue(bounds(StudioInspectorPaneTags.NOTES_PANE).height >= SPEAKER_NOTES_SPLIT_NOTES_MIN_HEIGHT_DP - 1f)
    }

    @Test
    fun `a saved position is restored on the next start`() {
        val root = Files.createTempDirectory("ciacola-notes-split-")
        try {
            assertEquals(DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION, loadPersistedSpeakerNotesSplitFraction(root))
            persistSpeakerNotesSplitFraction(root, 0.42f)
            assertEquals(0.42f, loadPersistedSpeakerNotesSplitFraction(root))
            persistSpeakerNotesSplitFraction(root, Float.NaN)
            assertEquals(DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION, loadPersistedSpeakerNotesSplitFraction(root))
            persistSpeakerNotesSplitFraction(root, 2f)
            assertEquals(MAX_SPEAKER_NOTES_SPLIT_FRACTION, loadPersistedSpeakerNotesSplitFraction(root))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a workspace started with a saved position places the divider there`() = runComposeUiTest {
        showInspector(splitFraction = 0.5f)
        val split = bounds(StudioInspectorPaneTags.NOTES_SPLIT)
        val tabPane = bounds(StudioInspectorPaneTags.TAB_PANE)
        assertEquals(split.height / 2f, tabPane.height, 2f)
    }
}
