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
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/** The Paste key and Edit ▸ Paste add copied media, with the wiring that Studio uses. */
@OptIn(ExperimentalTestApi::class)
class StudioMediaPasteCommandsTest {
    private val temp: Path = Files.createTempDirectory("ciacola-media-paste")
    private val store = createLoadedTestDeckStore(DeckDocument(id = "talk", slides = listOf(SlideSpec(id = "s1"))))
    private val clipboard = FakeClipboard()
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store),
        elementController = DocumentElementInspectorController(store),
        themeController = DocumentThemeInspectorController(store),
        lintController = DocumentDeckLintController(store, deckDir = temp),
    ).also { it.media.clipboard = clipboard }
    private val bar = JMenuBar()
    private val images get() = store.document.slides.single().nodes.mapNotNull { it.image?.src }

    @AfterTest
    fun cleanUp() {
        temp.toFile().deleteRecursively()
    }

    private fun ComposeUiTest.showStudio() {
        workspace.isStageFocusedProvider = { true }
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            StudioWorkspaceSyncEffects(workspace, activeSlideId = "s1", activeBeatIndex = 0)
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { Menu("Edit") { ClipboardItems(workspace) } }
                onDispose { composition.dispose() }
            }
            Box(Modifier.size(600.dp, 400.dp).studioKeyTestHost(workspace).testTag("stage").focusable())
        }
        waitForIdle()
        onNodeWithTag("stage").requestFocus()
        waitForIdle()
    }

    private val pasteItem: JMenuItem
        get() = bar.getMenu(0).let { edit -> (0 until edit.itemCount).mapNotNull { edit.getItem(it) } }.single { it.text == "Paste" }

    @Test
    fun theEditMenuPastesMediaAndIsOffWithoutAny() = runComposeUiTest {
        showStudio()
        assertFalse(pasteItem.isEnabled, "nothing is copied")

        clipboard.held = pictureOf(picture(-1))
        runOnIdle { workspace.media.refresh() }
        waitForIdle()
        assertTrue(pasteItem.isEnabled)

        runOnUiThread { pasteItem.doClick(0) }
        waitUntil(timeoutMillis = 5_000) { images.isNotEmpty() }
        assertEquals(listOf("pasted-image.png"), images)
    }

    @Test
    fun theKeyPastesMediaWithoutARefresh() = runComposeUiTest {
        showStudio()
        clipboard.held = pictureOf(picture(-1))

        onNodeWithTag("stage").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.V) } }
        waitUntil(timeoutMillis = 5_000) { images.isNotEmpty() }
        assertEquals(listOf("pasted-image.png"), images)
    }
}
