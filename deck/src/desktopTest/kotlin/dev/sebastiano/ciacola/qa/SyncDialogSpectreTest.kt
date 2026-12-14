package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.sync.CLOSE_GUARD_TITLE
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.inspector.sync.RECOVERY_PICKER_TITLE
import dev.sebastiano.ciacola.inspector.sync.SyncUiTestTags
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Dialog
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import org.jetbrains.skiko.toBufferedImage
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * The recovery picker and the close guard are native modal dialog windows, not a scrim drawn in
 * the Studio window (#221).
 *
 * Each dialog is owned by the window it opens from and blocks it. It takes the keyboard without a
 * click and `Esc` closes it. A close guard that opens
 * while the picker is open is owned by the picker, so it shows on top of it; `Esc` closes only the
 * close guard and gives the keyboard back to the picker.
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, each theme saves the Studio window with the dialog drawn
 * where it shows on screen. Captures read the windows' own surfaces, never the desktop.
 */
@OptIn(ExperimentalPathApi::class)
class SyncDialogSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun syncDialogsAreNativeModalWindowsInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        dialogs(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun syncDialogsAreNativeModalWindowsInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        dialogs(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun dialogs(preset: DeckThemePreset, theme: String) {
        val decks = createWritableDecksTempCopy("ciacola-sync-dialogs-")
        try {
            val studio = qa.launchStudio(
                preset = preset,
                windowSize = DpSize(1280.dp, 800.dp),
                deckId = "foundation",
                decksDir = decks,
                mountSyncGate = true,
                worker = "sync-dialogs-$theme",
            )
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                val sync = checkNotNull(studioWorkspace.syncController) { "the sync gate is mounted" }
                repeat(3) { sync.fileSync.saveRecoveryCopy(label = "placeholder-$it") }

                // The recovery picker opens in a dialog window the Studio window owns.
                onUi { sync.openRecoveryPicker() }
                val picker = awaitDialog(RECOVERY_PICKER_TITLE)
                assertOwnedModal(picker, owner = window)
                awaitFocused(SyncUiTestTags.BTN_RECOVERY_CLOSE)
                capture(picker, "recovery-picker-$theme")

                // A close guard opened over the picker is owned by the picker and takes the keyboard.
                makeConflict(sync, decks.resolve("foundation.deck.json"))
                onUi { sync.requestClose {} }
                val guard = awaitDialog(CLOSE_GUARD_TITLE)
                assertOwnedModal(guard, owner = picker)
                assertIs<CloseGuardState.Confirming>(sync.closeGuard)
                awaitFocused(SyncUiTestTags.BTN_CANCEL_CLOSE)

                // Esc closes only the close guard. The picker gets the keyboard back.
                SyntheticInput(guard).tap(KeyEvent.VK_ESCAPE)
                awaitClosed(guard, CLOSE_GUARD_TITLE)
                assertEquals(CloseGuardState.Idle, sync.closeGuard)
                assertTrue(sync.recoveryPickerOpen, "Esc in the close guard must not close the picker")
                awaitFocused(SyncUiTestTags.BTN_RECOVERY_CLOSE)

                // Esc closes the picker.
                SyntheticInput(picker).tap(KeyEvent.VK_ESCAPE)
                awaitClosed(picker, RECOVERY_PICKER_TITLE)
                assertFalse(sync.recoveryPickerOpen)

                // On its own, the close guard is owned by the Studio window.
                onUi { sync.requestClose {} }
                val alone = awaitDialog(CLOSE_GUARD_TITLE)
                assertOwnedModal(alone, owner = window)
                awaitFocused(SyncUiTestTags.BTN_CANCEL_CLOSE)
                // The close guard fits its height to its short text: it opens at its maximum height
                // and then shrinks.
                automator.waitUntil(description = "the close guard fits its text", timeout = 5.seconds) {
                    alone.contentPane.height in 80 until 300
                }
                settle()
                capture(alone, "close-guard-$theme")
                SyntheticInput(alone).tap(KeyEvent.VK_ESCAPE)
                awaitClosed(alone, CLOSE_GUARD_TITLE)
                assertEquals(CloseGuardState.Idle, sync.closeGuard)
            }
        } finally {
            decks.deleteRecursively()
        }
    }

    /** An unsaved edit in Studio and a change on disk to the same deck: the next save is a conflict. */
    private suspend fun QaStudio.makeConflict(sync: DocumentSyncController, deckFile: Path) {
        val onDisk = store.document
        onUi { store.edit("Placeholder edit") { it.copy(title = "Placeholder title (Studio)") } }
        Files.writeString(deckFile, CanonicalJson.print(onDisk.copy(title = "Placeholder title (disk)")))
        sync.fileSync.flushNow()
        automator.waitUntil(description = "the deck has a conflict", timeout = 10.seconds) {
            store.sync is SyncState.Conflict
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

    private suspend fun QaStudio.awaitFocused(tag: String) {
        automator.waitUntil(description = "$tag has the keyboard", timeout = 5.seconds) {
            automator.findOneByTestTag(tag)?.isFocused == true
        }
    }

    private suspend fun assertOwnedModal(dialog: ComposeDialog, owner: Window) {
        runOnEdt {
            assertSame(owner, dialog.owner, "'${dialog.title}' is owned by the window it opens from")
            assertTrue(dialog.isModal, "'${dialog.title}' is modal")
            assertEquals(Dialog.ModalityType.DOCUMENT_MODAL, dialog.modalityType)
            assertTrue(dialog !== owner && dialog.isDisplayable, "'${dialog.title}' is a native window of its own")
        }
    }

    private fun dialogs(title: String): List<ComposeDialog> =
        Window.getWindows().filterIsInstance<ComposeDialog>().filter { it.title == title && it.isShowing }

    /** Saves the Studio window with [dialog] drawn at its place on screen, from the windows' own surfaces. */
    private suspend fun QaStudio.capture(dialog: ComposeDialog, name: String) {
        val dir = captureDir ?: return
        settle()
        val base = screenshot()
        val dialogImage = assertNotNull(runOnEdt { captureDialogOnEdt(dialog) }, "the dialog has a surface to capture")
        val scale = pixelScale()
        val (dx, dy) = runOnEdt {
            ((dialog.x - window.x) * scale).toInt() to ((dialog.y - window.y) * scale).toInt()
        }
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
        ImageIO.write(out, "png", File(dir, "$name.png"))
    }

    private fun captureDialogOnEdt(dialog: ComposeDialog): BufferedImage? {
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
}
