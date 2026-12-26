package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.insights.TestFoldersRule
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The notice about a recovery copy with edits that the deck file does not have. */
@OptIn(ExperimentalTestApi::class)
class CopyWithUnsavedEditsBannerTest {
    @get:Rule
    val folders = TestFoldersRule()

    private val store = DeckDocumentStore()
    private lateinit var copy: Path

    private fun deck(title: String) = DeckDocument(id = "deck", title = title, slides = listOf(SlideSpec(id = "s", title = "S")))

    private fun withCopy(block: ComposeUiTest.(DocumentSyncController) -> Unit) = runComposeUiTest {
        val root = Files.createTempDirectory("unsaved-copy-banner").also(folders::deleteAfterTest)
        val deckFile = Files.writeString(root.resolve("talk.deck.json"), CanonicalJson.print(deck("Saved")))
        val sync = DeckFileSync(deckFile, root.resolve("recovery"), store)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Default)
        try {
            runBlocking {
                sync.open()
                store.edit { deck("Unsaved") }
                copy = sync.saveRecoveryCopy(label = "close-recovery").getOrThrow()
                sync.open()
                controller.findCopiesWithUnsavedEdits()
            }
            block(controller)
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun itOpensThePickerAndHidesFromTheAudience() = withCopy { controller ->
        var presenting by mutableStateOf(true)
        setContent {
            CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller, isAudiencePresenting = presenting) }
        }
        waitForIdle()
        onNodeWithTag(CopyWithUnsavedEditsLabels.TEST_TAG).assertDoesNotExist()

        presenting = false
        waitForIdle()
        onNodeWithTag(CopyWithUnsavedEditsLabels.TEST_TAG).assertIsDisplayed()
        onNodeWithText(SyncBannerLabels.OPEN_RECOVERY, useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 10_000) { controller.recoveryPickerOpen }
        assertEquals(listOf(copy), controller.recoveryEntries.map { it.path })
    }

    @Test
    fun openingTheCopyEndsTheNotice() = withCopy { controller ->
        runBlocking {
            val entry = controller.refreshRecoveryEntries().single()
            controller.openRecoveryEntry(entry)?.join()
            assertTrue(controller.copiesWithUnsavedEdits.isEmpty())

            controller.findCopiesWithUnsavedEdits()
            assertTrue(controller.copiesWithUnsavedEdits.isEmpty(), "it does not come back")
        }
    }
}
