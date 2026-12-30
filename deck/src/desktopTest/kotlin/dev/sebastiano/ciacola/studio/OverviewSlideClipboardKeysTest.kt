@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewKeyBindings
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.text.Text
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/** The cut, copy and paste keys act on the slide that is selected in the Overview, and Edit ▸ Slide has the commands. */
@OptIn(ExperimentalTestApi::class)
class OverviewSlideClipboardKeysTest {
    private val scenes = Storyboard.build(title = "Keys") {
        scene(frames = listOf("a")) { Text("Scene 0") }
        scene(frames = listOf("b")) { Text("Scene 1") }
        scene(frames = listOf("c")) { Text("Scene 2") }
    }

    private val document = DeckDocument(
        id = "d",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        // The Overview does not show the skipped slide, so its second card is `b`.
        slides = listOf(SlideSpec(id = "a"), SlideSpec(id = "off", skipped = true), SlideSpec(id = "b"), SlideSpec(id = "c")),
    )

    private val workspace: StudioWorkspaceController = run {
        val store = createLoadedTestDeckStore(document)
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store).also { it.selectLocation("a", 0) },
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    @BeforeTest
    @AfterTest
    fun emptyClipboard() {
        StudioSlideClipboard.content = null
    }

    private fun ids() = workspace.store.document.slides.map { it.id }

    private fun ComposeUiTest.showOverview() {
        setContent {
            val animatic = rememberAnimatic(storyboard = { scenes })
            Box(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                CompositionLocalProvider(LocalOverviewKeyBindings provides workspace::overviewSlideClipboardKeys) {
                    EaselOverview(animatic, visibility = workspace.overview) { Easel(animatic) }
                }
            }
        }
        runOnIdle { workspace.overview.isVisible = true }
        settle()
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key, primary: Boolean = true) {
        onRoot().performKeyInput { if (primary) withKeyDown(PrimaryModifierKey) { pressKey(key) } else pressKey(key) }
        settle()
    }

    @Test
    fun theKeysActOnTheSelectedCard() = runComposeUiTest {
        showOverview()
        press(Key.V)
        assertEquals(document, workspace.store.document, "nothing is copied yet")

        press(Key.DirectionRight, primary = false)
        press(Key.C)
        assertEquals("b", StudioSlideClipboard.content?.copied?.single()?.slide?.id)
        press(Key.V)
        assertEquals(listOf("a", "off", "b", "b-copy", "c"), ids())
        press(Key.X)
        assertEquals(listOf("a", "off", "b-copy", "c"), ids())
    }

    @Test
    fun aReadOnlyDeckOnlyCopies() = runComposeUiTest {
        workspace.store.loadInitial(document, readOnlyReason = "An example")
        showOverview()
        press(Key.X)
        assertNull(StudioSlideClipboard.content)
        press(Key.C)
        assertEquals("a", StudioSlideClipboard.content?.copied?.single()?.slide?.id)
        press(Key.V)
        assertEquals(document, workspace.store.document)
    }

    @Test
    fun theEditMenuHasTheCommands() = runComposeUiTest {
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
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        fun items(menu: JMenu): List<JMenuItem> =
            (0 until menu.itemCount).mapNotNull { menu.getItem(it) }.flatMap { if (it is JMenu) listOf(it) + items(it) else listOf(it) }
        val editMenu = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "Edit" }
        fun item(title: String) = items(editMenu).single { it.text == title }
        val (cut, copy, paste) = listOf(StudioActions.CutSlide, StudioActions.CopySlide, StudioActions.PasteSlide).map { it.title }

        assertTrue(item(cut).isEnabled)
        assertFalse(item(paste).isEnabled, "nothing is copied yet")
        assertNull(item(copy).accelerator, "the usual keys stay with the elements")
        runOnIdle { item(copy).doClick() }
        waitForIdle()
        assertTrue(item(paste).isEnabled)
        runOnIdle { item(paste).doClick() }
        waitForIdle()
        assertEquals(listOf("a", "a-copy", "off", "b", "c"), ids())

        runOnIdle {
            workspace.overview.isVisible = true
            workspace.showSlide("a")
            workspace.overview.selection.select(listOf("a", "b"))
        }
        waitForIdle()
        assertTrue(item("Copy 2 Slides").isEnabled, "the items say how many slides are selected")
        assertEquals(paste, item(paste).text, "one slide is copied")
        runOnIdle { item("Delete 2 Slides").doClick() }
        waitForIdle()
        assertEquals(listOf("a-copy", "off", "c"), ids())
        runOnIdle { workspace.overview.close() }

        runOnIdle { workspace.store.loadInitial(document, readOnlyReason = "An example") }
        waitForIdle()
        assertEquals(listOf(false, true, false), listOf(cut, copy, paste).map { item(it).isEnabled }, "a read-only deck only copies")
    }
}
