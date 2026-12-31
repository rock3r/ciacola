package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.jewel.ui.component.Text

/**
 * Focus and `Esc` in the recovery picker and the close guard, drawn inline so the test can read
 * them. In Studio they are native dialog windows: `SyncDialogSpectreTest` checks that they block the
 * Studio window, take the keyboard, and give it back when they close.
 */
@OptIn(ExperimentalTestApi::class)
class SyncDialogFocusTest {

    private fun sampleDeck(title: String = "Sync Dialog Test Deck"): DeckDocument = DeckDocument(
        id = "sync-dialog-deck",
        title = title,
        slides = listOf(SlideSpec(id = "slide-1", title = "Title")),
    )

    private fun writeDeck(path: Path, doc: DeckDocument) {
        Files.createDirectories(path.parent)
        Files.writeString(path, CanonicalJson.print(doc), StandardCharsets.UTF_8)
    }

    @Test
    fun dialogsKeepTabInsideAcrossOverflowingRowsAndHandleBusyAndStackedDialogs() =
        runDesktopComposeUiTest(width = 1000, height = 640) {
            val tempDir = Files.createTempDirectory("ciacola-modal-focus-")
            val deckFile = tempDir.resolve("modal.deck.json")
            val recoveryDir = tempDir.resolve("app-recovery")
            writeDeck(deckFile, sampleDeck())

            val store = DeckDocumentStore()
            val sync = DeckFileSync(deckFile, recoveryDir, store)
            runBlocking {
                sync.open()
                store.edit("Edit") { it.copy(title = "Mine") }
                writeDeck(deckFile, sampleDeck("External"))
                sync.flushNow()
                // Create 35 recovery copies so LazyColumn overflows and last row is not initially composed
                repeat(35) { idx ->
                    sync.saveRecoveryCopy(label = "overflow-${idx.toString().padStart(2, '0')}")
                }
            }
            // The banner actions run in the controller's scope; this test has no Swing main dispatcher.
            val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Default)

            try {
                setKeymapContent {
                    CiacolaJewelTheme(isDark = false) {
                        DocumentLoadStateGate(store = store, controller = controller, onAllowClose = {}) {
                            Text("Stage Canvas")
                        }
                    }
                }

                waitForIdle()
                // Focus the background "Open Recovery Copy…" button and open the modal.
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).requestFocus()
                waitForIdle()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).assertIsFocused()

                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).performClick()
                // The picker opens once the recovery copies are listed on the sync's IO dispatcher, which
                // waitForIdle() does not wait for (#288). The controller opens it on another thread, so wait for
                // the picker in the UI: the test can see the controller's state before Compose is told about it.
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodesWithTag(SyncUiTestTags.RECOVERY_PICKER).fetchSemanticsNodes().isNotEmpty()
                }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).assertExists()

                // Opening the picker blocks nothing in the store: the conflict is still there.
                assertTrue(controller.recoveryPickerOpen)
                assertEquals(SyncState.Conflict::class, store.sync::class)

                // Initial focus enters Close. Pressing Shift+Tab with 35 overflowing rows must scroll
                // to the last row and focus its Open button without leaking behind the modal.
                val lastIdx = controller.recoveryEntries.lastIndex
                assertTrue(lastIdx >= 34, "Expected >= 35 recovery entries, got ${controller.recoveryEntries.size}")
                val lastLabel = controller.recoveryEntries.last().label
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsFocused()
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).performKeyInput {
                    withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) }
                }
                waitForIdle()
                val focusedAfterShiftTab = onAllNodes(isFocused()).fetchSemanticsNodes()
                assertEquals(
                    1,
                    focusedAfterShiftTab.size,
                    "Expected 1 focused node after Shift+Tab, got: $focusedAfterShiftTab",
                )
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsNotFocused()
                onNodeWithText(SyncBannerLabels.KEEP_STUDIO_VERSION).assertIsNotFocused()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).assertIsNotFocused()
                onNodeWithText(lastLabel).assertIsDisplayed()
                onNodeWithTag(SyncUiTestTags.recoveryEntryOpen(lastIdx)).assertIsFocused()
                onAllNodes(isFocused()).assertCountEquals(1)

                // Tab from the bottom row wraps back to Close (and stays inside the modal).
                onNodeWithTag(SyncUiTestTags.recoveryEntryOpen(lastIdx)).performKeyInput {
                    pressKey(Key.Tab)
                }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsFocused()
                onAllNodes(isFocused()).assertCountEquals(1)

                // Open Close Guard ON TOP of the still-open Recovery Picker, then test busy Esc guard
                // and focus restoration back to the Recovery Picker when Close Guard closes.
                runBlocking { controller.requestClose {} }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.CLOSE_GUARD_DIALOG).assertExists()
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertIsFocused()

                // While busy, both buttons disable, focus stays inside Close Guard, and Escape does NOT dismiss.
                runOnIdle { controller.setBusyForTest(true) }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.CLOSE_GUARD_DIALOG).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertIs<CloseGuardState.Confirming>(controller.closeGuard)
                onNode(hasTestTag(SyncUiTestTags.CLOSE_GUARD_DIALOG) and hasAnyDescendant(isFocused()))
                    .assertExists()
                assertFalse(
                    onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).fetchSemanticsNode()
                        .config.getOrNull(SemanticsProperties.Focused) == true,
                )
                assertFalse(
                    onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).fetchSemanticsNode()
                        .config.getOrNull(SemanticsProperties.Focused) == true,
                )

                // Once no longer busy, Cancel regains focus, Tab/Shift+Tab wrap inside Close Guard, and Escape closes it.
                runOnIdle { controller.setBusyForTest(false) }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertIsFocused()

                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).performKeyInput {
                    withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) }
                }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE).assertIsFocused()

                onNodeWithTag(SyncUiTestTags.BTN_SAVE_RECOVERY_AND_CLOSE).performKeyInput { pressKey(Key.Tab) }
                waitForIdle()
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).assertIsFocused()

                // Dismiss Close Guard via Escape -> focus returns to underlying Recovery Picker's Close button!
                onNodeWithTag(SyncUiTestTags.BTN_CANCEL_CLOSE).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertEquals(CloseGuardState.Idle, controller.closeGuard)
                assertTrue(controller.recoveryPickerOpen)
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).assertIsFocused()

                // Dismiss Recovery Picker via Escape -> focus restores back to BTN_OPEN_RECOVERY!
                onNodeWithTag(SyncUiTestTags.BTN_RECOVERY_CLOSE).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertFalse(controller.recoveryPickerOpen)
                onNodeWithTag(SyncUiTestTags.RECOVERY_PICKER).assertDoesNotExist()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY).assertIsFocused()
            } finally {
                sync.close()
                tempDir.toFile().deleteRecursively()
            }
        }
}
