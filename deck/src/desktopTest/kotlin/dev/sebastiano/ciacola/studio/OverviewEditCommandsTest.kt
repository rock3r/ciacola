@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentMarkOps
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * While the Overview covers the stage, no element command runs, by menu or by key: it would change
 * a selection that nobody can see. The slide commands, Undo and Redo stay on. For the same reason,
 * Add Highlight and Add Underline are off for a text that the current Build Step does not show.
 */
@OptIn(ExperimentalTestApi::class)
class OverviewEditCommandsTest {

    private val workspace: StudioWorkspaceController = run {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }
    private val element get() = workspace.elementController
    private val bar = JMenuBar()

    /** The menu bar and a focused stage in Edit mode, on the Design tab, with one text element selected. */
    private fun ComposeUiTest.showStudio() {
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
        workspace.isStageFocusedProvider = { true }
        workspace.activeTab = StudioInspectorTab.Design
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
            Box(Modifier.size(600.dp, 400.dp).studioKeyTestHost(workspace).testTag(STAGE).focusable())
        }
        waitForIdle()
        onNodeWithTag(STAGE).requestFocus()
        runOnIdle { selectATextElement() }
        waitForIdle()
    }

    private fun selectATextElement() {
        val slide = assertNotNull(element.activeSlide())
        val text = slide.nodes.firstOrNull { node ->
            element.selectNode(node.id)
            DocumentMarkOps.canAddMark(element)
        }
        assertNotNull(text, "the slide has a text element that takes a mark")
        // Studio's own element clipboard, not the system's: Paste needs something to paste.
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(element))
    }

    private fun ComposeUiTest.pressWithPrimary(key: Key) {
        onNodeWithTag(STAGE).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(key) } }
        waitForIdle()
    }

    private val editMenu: JMenu get() = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "Edit" }

    private fun items(menu: JMenu): List<JMenuItem> =
        (0 until menu.itemCount).mapNotNull { menu.getItem(it) }.flatMap { if (it is JMenu) listOf(it) + items(it) else listOf(it) }

    private fun item(title: String): JMenuItem = items(editMenu).single { it.text == title }

    private val clipboardItems = listOf("Cut", "Copy", "Paste", "Duplicate", "Delete", "Select All")
    private val elementItems = clipboardItems + listOf(
        "Arrange",
        StudioActions.AddAnimation.title,
        StudioActions.AddHighlight.title,
        StudioActions.AddUnderline.title,
    )
    private val slideItems = listOf(
        StudioActions.InsertSlide,
        StudioActions.DuplicateSlide,
        StudioActions.SkipSlide,
        StudioActions.DeleteSlide,
        StudioActions.AddTransition,
    ).map { it.title }

    private fun assertItems(elementsOn: Boolean, state: String) {
        for (title in elementItems) assertEquals(elementsOn, item(title).isEnabled, "$title $state")
        for (title in clipboardItems) {
            if (elementsOn) {
                assertNotNull(item(title).accelerator, "$title shows its key $state")
            } else {
                assertNull(item(title).accelerator, "$title leaves its key alone $state")
            }
        }
        for (title in slideItems) assertTrue(item(title).isEnabled, "$title stays on $state")
    }

    @Test
    fun theEditMenusElementItemsAreOffWhileTheOverviewIsOpen() = runComposeUiTest {
        showStudio()
        assertItems(elementsOn = true, state = "on the stage")

        runOnIdle { workspace.overview.isVisible = true }
        waitForIdle()
        assertItems(elementsOn = false, state = "in the Overview")

        runOnIdle { workspace.overview.isVisible = false }
        waitForIdle()
        assertItems(elementsOn = true, state = "after the Overview closed")

        // The grid itself reports that it shows, apart from the request to show it.
        runOnIdle { workspace.overviewOpen = true }
        waitForIdle()
        assertItems(elementsOn = false, state = "while the grid shows")
    }

    @Test
    fun theElementKeysDoNothingInTheOverview() = runComposeUiTest {
        showStudio()
        val selected = element.selectedNodeIds.toSet()
        val document = workspace.store.document
        assertEquals(1, selected.size)

        runOnIdle { workspace.overview.isVisible = true }
        waitForIdle()
        pressWithPrimary(Key.A)
        assertEquals(selected, element.selectedNodeIds.toSet(), "Select All leaves the hidden selection alone")
        pressWithPrimary(Key.D)
        assertEquals(document, workspace.store.document, "Duplicate leaves the hidden slide alone")

        runOnIdle { workspace.overview.isVisible = false }
        waitForIdle()
        pressWithPrimary(Key.A)
        assertTrue(element.selectedNodeIds.size > 1, "Select All works again after the Overview closed")
        pressWithPrimary(Key.D)
        assertTrue(workspace.store.document != document, "and so does Duplicate")
    }

    @Test
    fun undoAndRedoWorkInTheOverview() = runComposeUiTest {
        showStudio()
        runOnIdle {
            workspace.setSlideSkipped(true)
            workspace.overview.isVisible = true
        }
        waitForIdle()
        fun skipped() = workspace.store.document.slides.count { it.skipped }
        fun history(name: String) = items(editMenu).first { it.text.startsWith(name) }
        assertEquals(1, skipped())

        assertTrue(history("Undo").isEnabled, "Undo stays on")
        runOnIdle { history("Undo").doClick() }
        waitForIdle()
        assertEquals(0, skipped(), "Undo runs from the menu")

        assertTrue(history("Redo").isEnabled, "Redo stays on")
        runOnIdle { history("Redo").doClick() }
        waitForIdle()
        assertEquals(1, skipped(), "Redo runs from the menu")

        pressWithPrimary(Key.Z)
        assertEquals(0, skipped(), "Undo runs from its key")
    }

    @Test
    fun highlightAndUnderlineAreOffForATextThatTheStepDoesNotShow() = runComposeUiTest {
        showStudio()
        val slideId = assertNotNull(element.activeSlide()).id
        val text = assertNotNull(element.selectedNodeId)
        val marks = listOf(StudioActions.AddHighlight.title to Key.H, StudioActions.AddUnderline.title to Key.U)
        fun showStep(step: Int) {
            runOnIdle {
                element.selectLocation(slideId, step)
                element.selectNode(text)
            }
            waitForIdle()
        }
        fun pressMarkKey(key: Key) {
            onNodeWithTag(STAGE).performKeyInput {
                withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { withKeyDown(Key.AltLeft) { pressKey(key) } } }
            }
            waitForIdle()
        }
        runOnIdle {
            workspace.store.edit("Enter on step 1") { doc ->
                doc.copy(
                    slides = doc.slides.map { slide ->
                        if (slide.id != slideId) return@map slide
                        slide.copy(
                            beats = listOf(BeatSpec(), BeatSpec()),
                            nodes = slide.nodes.map { node ->
                                node.copy(builds = if (node.id == text) listOf(Build.Enter(beat = 1, effect = "dissolve")) else emptyList())
                            },
                        )
                    },
                )
            }
        }

        showStep(0)
        val document = workspace.store.document
        for ((title, key) in marks) {
            assertFalse(item(title).isEnabled, "$title is off: the text enters on the next step")
            pressMarkKey(key)
            assertEquals(document, workspace.store.document, "the key of $title leaves the hidden text alone")
        }

        for ((title, key) in marks) {
            showStep(1)
            assertTrue(item(title).isEnabled, "$title is on: this step shows the text")
            val before = workspace.store.document
            pressMarkKey(key)
            assertTrue(workspace.store.document != before, "and so is its key")
        }
    }

    private companion object {
        const val STAGE = "stage"
    }
}
