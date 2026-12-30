package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A close guard with a very long reason and error keeps both of its buttons inside the dialog, where
 * they can be clicked. The text scrolls above them.
 */
@OptIn(ExperimentalTestApi::class)
class SyncDialogOverflowTest {

    @Test
    fun closeGuardKeepsItsButtonsVisibleWithAVeryLongErrorMessage() = runDesktopComposeUiTest(width = 1000, height = 800) {
        val tempDir = Files.createTempDirectory("ciacola-close-guard-overflow-")
        val deckFile = tempDir.resolve("overflow.deck.json")
        val deck = DeckDocument(
            id = "overflow-deck",
            title = "Overflow",
            slides = listOf(SlideSpec(id = "slide-1", title = "Title")),
        )
        Files.writeString(deckFile, CanonicalJson.print(deck), StandardCharsets.UTF_8)
        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, tempDir.resolve("app-recovery"), store)
        runBlocking { sync.open() }
        val controller = DocumentSyncController(store, sync)
        val longPath = (1..40).joinToString("/") { "nested-folder-$it" }
        val longText = "java.nio.file.AccessDeniedException: /placeholder/$longPath/overflow.deck.json " +
            "at sun.nio.fs.UnixException.translateToIOException(UnixException.java:90) ".repeat(12)

        try {
            setKeymapContent {
                CiacolaJewelTheme(isDark = false) {
                    DocumentCloseGuardDialog(controller = controller, onAllowClose = {})
                }
            }
            runOnIdle {
                controller.showCloseGuardForTest(
                    CloseGuardState.Confirming(
                        flushResult = CloseFlushResult.HeldWriteFailed(WriteFailure.BeforeExchange(longText)),
                        errorMessage = "Studio could not save the recovery copy. $longText",
                    ),
                )
            }
            waitForIdle()

            val dialog = onNodeWithTag(SyncUiTestTags.CLOSE_GUARD_DIALOG).boundsInRoot()
            val cancel = onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE)
            val save = onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE)
            for (button in listOf(cancel, save)) {
                button.assertIsDisplayed()
                val bounds = button.boundsInRoot()
                assertTrue(
                    bounds.top >= dialog.top && bounds.bottom <= dialog.bottom,
                    "Button $bounds must lie inside the close guard $dialog",
                )
            }
            // The dialog stops growing at its maximum height and the text scrolls.
            assertTrue(dialog.height <= 420f + 1f, "Close guard grew to ${dialog.height} dp")

            cancel.performClick()
            waitForIdle()
            assertEquals(CloseGuardState.Idle, controller.closeGuard)
        } finally {
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    private fun SemanticsNodeInteraction.boundsInRoot(): Rect = fetchSemanticsNode().boundsInRoot
}
