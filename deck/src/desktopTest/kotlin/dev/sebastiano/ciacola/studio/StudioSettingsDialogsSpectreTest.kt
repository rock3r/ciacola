package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Dialog
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * The Deck Theme and Insights settings dialogs in the full Studio window, in both themes (#193, #217).
 *
 * Each one is a native modal dialog window owned by the Studio window, with a proper window title.
 * It takes the keyboard when it opens. `Esc` and its Close button close it, and the stage gets the
 * keyboard back. After it closes, `Esc` works in the Studio window again.
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, each case saves the Studio window with the dialog drawn
 * where it shows on screen, and the dialog window on its own. Captures read the windows' own
 * surfaces, never the desktop.
 */
class StudioSettingsDialogsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun deckThemeDialogInDarkTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        deckTheme(DeckThemePreset.StageDark)
    }

    @Test
    fun deckThemeDialogInLightTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        deckTheme(DeckThemePreset.KeynoteLight)
    }

    @Test
    fun insightsSettingsDialogInDarkTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        insights(DeckThemePreset.StageDark)
    }

    @Test
    fun insightsSettingsDialogInLightTheme(): Unit = runSpectreTest(timeout = 150.seconds) {
        insights(DeckThemePreset.KeynoteLight)
    }

    private fun themeName(preset: DeckThemePreset) = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"

    private suspend fun deckTheme(preset: DeckThemePreset) {
        val theme = themeName(preset)
        with(launch(preset, "deck-theme-dialog-$theme")) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            focusStage()
            capture("studio-$theme.png")

            // F7 on the stage opens the dialog in a window the Studio window owns, and it takes the keyboard.
            inputFor(window).tap(KeyEvent.VK_F7)
            val dialog = awaitDialog(DECK_THEME_DIALOG_TITLE)
            assertTrue(studioWorkspace.themeSheetOpen)
            assertOwnedModal(dialog)
            awaitFocusInside(dialog)
            captureDialog(dialog, "deck-theme-dialog-$theme")

            // Esc closes it, and the stage gets the keyboard back.
            inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
            awaitClosed(dialog, DECK_THEME_DIALOG_TITLE)
            assertFalse(studioWorkspace.themeSheetOpen)
            awaitStageFocus()

            // Esc still works in the Studio window: it clears the selection.
            assertEscStillWorks()

            // The Close button closes it too.
            onUi { studioWorkspace.toggleDesignSystemEditor() }
            val again = awaitDialog(DECK_THEME_DIALOG_TITLE)
            awaitFocusInside(again)
            clickClose(again, StudioSettingsDialogTags.DECK_THEME_CLOSE)
            awaitClosed(again, DECK_THEME_DIALOG_TITLE)
            assertFalse(studioWorkspace.themeSheetOpen)
            awaitStageFocus()
        }
    }

    private suspend fun insights(preset: DeckThemePreset) {
        val theme = themeName(preset)
        with(launch(preset, "insights-dialog-$theme")) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            focusStage()

            onUi { studioWorkspace.openInsightsSettings() }
            val dialog = awaitDialog(INSIGHTS_SETTINGS_DIALOG_TITLE)
            assertOwnedModal(dialog)
            awaitFocusInside(dialog)
            captureDialog(dialog, "insights-settings-dialog-$theme")

            inputFor(dialog).tap(KeyEvent.VK_ESCAPE)
            awaitClosed(dialog, INSIGHTS_SETTINGS_DIALOG_TITLE)
            assertFalse(studioWorkspace.insightsSettingsOpen)
            awaitStageFocus()
            assertEscStillWorks()

            onUi { studioWorkspace.openInsightsSettings() }
            val again = awaitDialog(INSIGHTS_SETTINGS_DIALOG_TITLE)
            awaitFocusInside(again)
            clickClose(again, StudioSettingsDialogTags.INSIGHTS_CLOSE)
            awaitClosed(again, INSIGHTS_SETTINGS_DIALOG_TITLE)
            assertFalse(studioWorkspace.insightsSettingsOpen)
        }
    }

    private suspend fun launch(preset: DeckThemePreset, worker: String): QaStudio {
        val paths = Files.createTempDirectory("ciacola-settings-dialogs-").let { root ->
            CiacolaAppPaths(
                configDir = root.resolve("config"),
                cacheDir = root.resolve("cache"),
                logDir = root.resolve("logs"),
                dataDir = root.resolve("data"),
            )
        }
        return qa.launchStudio(
            preset = preset,
            windowSize = DpSize(1360.dp, 860.dp),
            deckId = "foundation",
            worker = worker,
            insightsSheet = { InsightsDialog(it, paths) },
        )
    }

    private suspend fun QaStudio.focusStage() {
        onUi { review.stageFocusRequester.requestFocus() }
        awaitStageFocus()
    }

    private suspend fun QaStudio.awaitStageFocus() {
        automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
        settle()
    }

    /** Selects an element on the slide, then one Esc in the Studio window clears the selection. */
    private suspend fun QaStudio.assertEscStillWorks() {
        val element = studioWorkspace.elementController
        val nodeId = onUi { store.document.slides.first().nodes.first().id }
        onUi { element.selectNode(nodeId) }
        settle()
        assertEquals(nodeId, onUi { element.selectedNodeId }, "precondition: an element is selected")
        // Wait for the held-key filter of the closed dialog to let go before the next press.
        automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
        inputFor(window).tap(KeyEvent.VK_ESCAPE)
        automator.waitUntil(description = "Esc clears the selection after the dialog closed", timeout = 5.seconds) {
            element.selectedNodeId == null && element.selectedNodeIds.isEmpty()
        }
    }

    private suspend fun QaStudio.awaitDialog(title: String): ComposeDialog {
        var dialog: ComposeDialog? = null
        automator.waitUntil(description = "'$title' dialog shown", timeout = 10.seconds) {
            dialog = dialogs(title).firstOrNull()
            dialog != null
        }
        settle()
        return checkNotNull(dialog)
    }

    private suspend fun QaStudio.awaitClosed(dialog: ComposeDialog, title: String) {
        automator.waitUntil(description = "'$title' dialog closed", timeout = 5.seconds) {
            !dialog.isShowing && dialogs(title).isEmpty()
        }
        settle()
    }

    /** A control inside [dialog] has the keyboard. */
    private suspend fun QaStudio.awaitFocusInside(dialog: ComposeDialog) {
        val bounds = onUi { Rectangle(dialog.locationOnScreen, dialog.size) }
        automator.waitUntil(description = "'${dialog.title}' has the keyboard", timeout = 5.seconds) {
            automator.allNodes().any { node ->
                val box = node.boundsOnScreen
                node.isFocused && box != null && bounds.contains(box.centerX, box.centerY)
            }
        }
    }

    private suspend fun QaStudio.clickClose(dialog: ComposeDialog, tag: String) {
        val close = automator.waitForNode(tag = tag, timeout = 5.seconds)
        val center = checkNotNull(close.centerOnScreen) { "$tag has no bounds" }
        val input = inputFor(dialog)
        input.mouseMove(center.x, center.y)
        input.mousePress()
        input.mouseRelease()
    }

    private suspend fun QaStudio.assertOwnedModal(dialog: ComposeDialog) {
        onUi {
            assertSame(window, dialog.owner, "'${dialog.title}' is owned by the Studio window")
            assertTrue(dialog.isModal, "'${dialog.title}' is modal")
            assertEquals(Dialog.ModalityType.DOCUMENT_MODAL, dialog.modalityType)
        }
    }

    private fun dialogs(title: String): List<ComposeDialog> =
        Window.getWindows().filterIsInstance<ComposeDialog>().filter { it.title == title && it.isShowing }

    /**
     * Saves the dialog window on its own, and the Studio window with the dialog drawn at its place on
     * screen, from the windows' own surfaces.
     */
    private suspend fun QaStudio.captureDialog(dialog: ComposeDialog, name: String) {
        val dir = captureDir ?: return
        dir.mkdirs()
        settle()
        val base = screenshot()
        val dialogImage = assertNotNull(onUi { dialogSurface(dialog) }, "the dialog has a surface to capture")
        ImageIO.write(dialogImage, "png", File(dir, "$name.png"))
        val scale = pixelScale()
        val (dx, dy) = onUi { ((dialog.x - window.x) * scale).toInt() to ((dialog.y - window.y) * scale).toInt() }
        val out = BufferedImage(base.width, base.height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.drawImage(base, 0, 0, null)
            g.drawImage(dialogImage, dx, dy, null)
            // The capture has no window frame or title bar: mark the dialog window's edge.
            g.color = java.awt.Color.GRAY
            g.drawRect(dx, dy, dialogImage.width - 1, dialogImage.height - 1)
        } finally {
            g.dispose()
        }
        ImageIO.write(out, "png", File(dir, "studio-with-$name.png"))
    }

    private fun dialogSurface(dialog: ComposeDialog): BufferedImage? {
        val bitmap = findSkiaLayer(dialog)?.screenshot() ?: return null
        return try {
            val raw = bitmap.toBufferedImage()
            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                val g = argb.createGraphics()
                try {
                    g.drawImage(raw, 0, 0, null)
                } finally {
                    g.dispose()
                }
            }
        } finally {
            Reference.reachabilityFence(bitmap)
            bitmap.close()
        }
    }

    @Composable
    private fun InsightsDialog(workspace: StudioWorkspaceController, paths: CiacolaAppPaths) {
        val scope = rememberCoroutineScope()
        val controller = remember(workspace) {
            StudioInsightsController(lintController = workspace.lintController, appPaths = paths)
        }
        StudioInsightsSettingsDialog(controller, scope, onClose = { workspace.closeInsightsSettings() })
    }
}
