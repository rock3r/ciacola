package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.io.IOException
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * Undo and Redo name the change they step over in the Edit menu and the App Bar tooltips, with no
 * toast on the stage. Errors and refused commands go to the banner under the App Bar.
 */
@OptIn(ExperimentalTestApi::class)
class StudioUndoFeedbackTest {

    private fun workspace(document: DeckDocument = loadFoundationTestDocument(), themeName: String? = null): StudioWorkspaceController {
        val store = createLoadedTestDeckStore(document)
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store, initialThemeName = themeName),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private fun appBarModel(ws: StudioWorkspaceController) = StudioAppBarModel(
        breadcrumb = "Slide 1",
        mode = StudioMode.Edit,
        canUndo = ws.store.canUndo,
        canRedo = ws.store.canRedo,
        saveState = StudioSaveState.Saved,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = false,
        presenterOpen = false,
        errorCount = 0,
        warningCount = 0,
        undoLabel = ws.store.undoLabel,
        redoLabel = ws.store.redoLabel,
    )

    private val noActions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {})

    private fun ComposeUiTest.tooltipText(tag: String): Map<String, String> {
        onNodeWithTag(tag).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        val parts = listOf("description", "shortcut", "detail").mapNotNull { part ->
            runCatching {
                part to onNodeWithTag("ciacola-tooltip-$part", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString { it.text }
            }.getOrNull()
        }.toMap()
        onNodeWithTag(tag).performMouseInput { moveTo(center.copy(y = -200f)) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        return parts
    }

    @Test
    fun slideCommandsNameTheirUndoStep() {
        val ws = workspace()
        val first = ws.store.document.slides.first { !it.skipped }.id
        assertNull(ws.store.undoLabel)

        ws.duplicateSlide(first)
        assertEquals("Duplicate slide", ws.store.undoLabel)
        ws.setSlideSkipped(true, first)
        assertEquals("Skip slide", ws.store.undoLabel)
        ws.moveSlide(1, ws.store.document.slides.first { !it.skipped }.id)
        assertEquals("Move slide down", ws.store.undoLabel)
        ws.deleteSlide(ws.store.document.slides.last { !it.skipped }.id)
        assertEquals("Delete slide", ws.store.undoLabel)

        assertTrue(ws.undo())
        assertEquals("Move slide down", ws.store.undoLabel)
        assertEquals("Delete slide", ws.store.redoLabel)
        assertTrue(ws.redo())
        assertEquals("Delete slide", ws.store.undoLabel)
        assertNull(ws.store.redoLabel)
        assertNull(ws.notice, "Duplicate, Skip, Move and Undo show no message: the stage and the menus show the change")
    }

    @Test
    fun editMenuNamesTheChangeAndReadsPlainWhenThereIsNothing() = runComposeUiTest {
        val ws = workspace()
        val bar = JMenuBar()
        val actions = StudioMenuActions(
            onOpenDeck = {},
            onExportPdf = {},
            onExportVideo = {},
            onExportSlideImage = {},
            isExporting = false,
            reducedMotion = false,
            onToggleReducedMotion = {},
            ambientLoopsPaused = false,
            onToggleAmbientLoopsPaused = {},
        )
        val sections = StudioMenuSections(
            stageWindowItems = {},
            deckItems = {},
            showItems = {},
            timelineItems = {},
            reviewItems = {},
            themeItems = {},
            linterItems = {},
            insightsSettingsItem = {},
            inspectorTabItems = {},
        )
        setContent {
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        fun editItems(): List<Pair<String, Boolean>> {
            val edit = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "Edit" }
            return (0 until 2).map { edit.getItem(it).let { item -> item.text to item.isEnabled } }
        }

        assertEquals(listOf("Undo" to false, "Redo" to false), editItems())

        runOnIdle { ws.duplicateSlide() }
        waitForIdle()
        assertEquals(listOf("Undo Duplicate slide" to true, "Redo" to false), editItems())

        runOnIdle { ws.undo() }
        waitForIdle()
        assertEquals(listOf("Undo" to false, "Redo Duplicate slide" to true), editItems())
    }

    @Test
    fun undoShowsNoToastAndTheAppBarTooltipNamesTheChange() = runComposeUiTest {
        val ws = workspace()
        val keymap = StudioKeymap.Default
        ws.duplicateSlide()
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Column(Modifier.size(1_440.dp, 200.dp)) {
                    StudioAppBar(model = appBarModel(ws), actions = noActions, deckSwitcher = { Text("Deck") })
                    StudioNoticeBanner(ws.notice, onDismiss = ws::dismissNotice)
                    Box(Modifier.size(400.dp, 100.dp))
                }
            }
        }
        waitForIdle()
        val undo = tooltipText("ciacola-app-bar-undo")
        assertEquals("Undo Duplicate slide", undo["description"])
        assertEquals(keymap.shortcutText(StudioActions.Undo), undo["shortcut"], "the shortcut hint comes from the keymap")
        assertNull(undo["detail"])

        runOnIdle { ws.undo() }
        waitForIdle()
        onNodeWithTag("ciacola-stage-shortcut-toast", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(StudioNoticeBannerLabels.TEST_TAG).assertDoesNotExist()
        onNodeWithContentDescription("Undo").assertExists()
        val redo = tooltipText("ciacola-app-bar-redo")
        assertEquals("Redo Duplicate slide", redo["description"])
        assertEquals(keymap.shortcutText(StudioActions.Redo), redo["shortcut"])
        val nothing = tooltipText("ciacola-app-bar-undo")
        assertEquals("Undo", nothing["description"])
        assertEquals("Nothing to undo", nothing["detail"])
    }

    @Test
    fun aFailedDeckOpenShowsAnErrorBannerThatStaysUntilDismissed() = runComposeUiTest {
        val ws = workspace()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(900.dp, 200.dp)) {
                    StudioNoticeBanner(ws.notice, onDismiss = ws::dismissNotice)
                }
            }
        }
        waitForIdle()
        onNodeWithTag(StudioNoticeBannerLabels.TEST_TAG).assertDoesNotExist()

        runOnIdle { ws.showDeckOpenFailed("Broken deck", IOException("the file is not valid JSON")) }
        waitForIdle()
        onNodeWithTag(StudioNoticeBannerLabels.TEST_TAG).assertExists()
        onNodeWithText("Could not open “Broken deck”: the file is not valid JSON").assertExists()
        assertEquals(StudioNotice.Kind.Error, ws.notice?.kind)

        // An edit and its Undo do not hide an error: only the close button does.
        runOnIdle {
            ws.duplicateSlide()
            ws.undo()
        }
        waitForIdle()
        onNodeWithTag(StudioNoticeBannerLabels.TEST_TAG).assertExists()

        onNodeWithContentDescription(StudioNoticeBannerLabels.DISMISS_DESCRIPTION, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(StudioNoticeBannerLabels.TEST_TAG).assertDoesNotExist()
        assertNull(ws.notice)
    }

    @Test
    fun skippingTheLastPlayingSlideIsRefusedWithAWarningThatTheNextEditClears() {
        val ws = workspace()
        val playing = ws.store.document.slides.filter { !it.skipped }
        playing.dropLast(1).forEach { assertTrue(ws.setSlideSkipped(true, it.id)) }
        assertNull(ws.notice)

        assertTrue(!ws.setSlideSkipped(true, playing.last().id))
        assertEquals(StudioNotice(ws.notice!!.seq, LAST_PLAYING_SLIDE_MESSAGE, StudioNotice.Kind.Warning), ws.notice)
        assertTrue(!ws.deleteSlide(playing.last().id))
        assertEquals(LAST_PLAYING_SLIDE_MESSAGE, ws.notice?.message)

        assertTrue(ws.undo())
        assertNull(ws.notice, "Undo makes the refusal stale")
    }

    @Test
    fun deletingASlideNamesTheMagicMoveThatTheThemeOnStageNowPlays() {
        val ws = workspace(
            document = DeckDocument(
                id = "theme-magic-move",
                defaultTheme = "dark",
                themes = mapOf(
                    "dark" to DeckThemeSpec(preset = "stageDark"),
                    "light" to DeckThemeSpec(
                        preset = "stageLight",
                        motion = ThemeMotionDefaults(transition = TransitionSpec(type = TransitionType.MagicMove)),
                    ),
                ),
                slides = listOf("A", "B", "C").map { SlideSpec(id = it.lowercase(), title = it) },
            ),
            themeName = "light",
        )

        assertTrue(ws.deleteSlide("b"))

        assertEquals("Deleted “B”. Magic Move from “A” now morphs into “C”.", ws.notice?.message)
    }

    @Test
    fun deckOpenFailureMessageFallsBackToTheErrorType() {
        assertEquals("Could not open “A”: disk full", deckOpenFailedMessage("A", IOException("disk full")))
        assertEquals("Could not open “A”: IOException", deckOpenFailedMessage("A", IOException()))
    }
}
