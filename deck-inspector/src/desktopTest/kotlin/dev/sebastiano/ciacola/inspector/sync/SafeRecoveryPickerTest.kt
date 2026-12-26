package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.QuarantineKind
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.SyncStep
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.inspector.insights.TestFoldersRule
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** What the author can do in the recovery picker and the banner while a copy is in use. */
@OptIn(ExperimentalTestApi::class)
class SafeRecoveryPickerTest {
    @get:Rule
    val folders = TestFoldersRule()

    private lateinit var root: Path
    private lateinit var deckFile: Path
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("safe-recovery-picker").also(folders::deleteAfterTest)
        deckFile = Files.writeString(root.resolve("talk.deck.json"), CanonicalJson.print(deck("Base")))
    }

    private fun deck(title: String) = DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s", title = "S")))

    @Test
    fun dismissIsOffWhileTheBannerOffersTheVersion() = runComposeUiTest {
        var outsideEdit = true
        val sync = DeckFileSync(
            targetFile = deckFile,
            recoveryRootDir = root.resolve("recovery"),
            store = store,
            stepHook = { step ->
                if (step == SyncStep.WriteAfterCheck && outsideEdit) {
                    outsideEdit = false
                    Files.writeString(deckFile, CanonicalJson.print(deck("Outside")))
                }
            },
        )
        val controller = DocumentSyncController(store, sync)
        try {
            runBlocking {
                sync.open()
                store.edit { deck("Mine") }
                sync.flushNow()
                assertIs<SyncState.Conflict>(store.sync)
                controller.openRecoveryPicker()
            }
            val offered = controller.recoveryEntries.single { it.quarantineEntry?.kind == QuarantineKind.Theirs }
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    DocumentRecoveryPickerPanel(controller = controller, entries = listOf(offered))
                }
            }
            onNodeWithText("Dismiss").assertIsNotEnabled()

            runBlocking { controller.keepMine() }
            waitForIdle()
            onNodeWithText("Dismiss").assertIsEnabled()
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun theBannerGoesBackToTheDeckFile() = runComposeUiTest {
        val sync = DeckFileSync(deckFile, root.resolve("recovery"), store)
        val controller = DocumentSyncController(store, sync)
        try {
            store.loadInitial(deck("Base"), readOnlyReason = "Another Studio has the deck open.")
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller) }
            }
            onNodeWithText(SyncBannerLabels.READ_ONLY_TEXT, useUnmergedTree = true).assertExists()
            onNodeWithText(SyncBannerLabels.SHOW_DECK_FILE, useUnmergedTree = true).assertDoesNotExist()

            store.viewRecoveryCopy(deck("Copy"), "copy.deck.json", emptyList())
            waitForIdle()
            onNodeWithText(SyncBannerLabels.VIEWED_COPY_TEXT, useUnmergedTree = true).assertExists()
            onNodeWithText(SyncBannerLabels.SHOW_DECK_FILE, useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals("Base", store.document.title)
            assertNull(store.viewedCopy)
            onNodeWithText(SyncBannerLabels.READ_ONLY_TEXT, useUnmergedTree = true).assertExists()
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun aCopyDoesNotReplaceUnsavedEditsOfAReadOnlyDeck() {
        val sync = DeckFileSync(deckFile, root.resolve("recovery"), store)
        var asked = 0
        val controller = DocumentSyncController(store, sync, onOpenRecoveryFile = { asked++; true })
        try {
            store.loadInitial(deck("Base"), readOnlyReason = null)
            store.edit { deck("Mine") }
            store.setSyncState(SyncState.ReadOnly("The file has a newer format."))

            controller.openRecoveryEntry(
                RecoveryCopyEntry("copy", "copy", root.resolve("copy.deck.json"), RecoverySource.AppDataRecovery, 0L),
            )

            assertEquals(0, asked)
            assertEquals("Mine", store.document.title)
            assertEquals(SyncStatusSeverity.Error, controller.statusNotice?.severity)
        } finally {
            controller.close()
            sync.close()
        }
    }
}
