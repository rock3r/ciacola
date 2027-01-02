@file:OptIn(ExperimentalTestApi::class)

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.AtomicExchangeResult
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertIs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The audience never sees a message about the deck file. The author sees it again after the show. */
class SyncBannerDuringShowTest {
    private val root: Path = Files.createTempDirectory("sync-banner-show")
    private val deck = DeckDocument(id = "talk", title = "Talk", slides = listOf(SlideSpec(id = "s1", title = "Title")))
    private val deckFile: Path = Files.writeString(root.resolve("talk.deck.json"), CanonicalJson.print(deck))
    private val store = DeckDocumentStore()
    private val fullDisk = object : AtomicFileOps by NativeAtomicFileOps {
        override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult = throw IOException("No space left on device")
    }
    private val sync = DeckFileSync(deckFile, root.resolve("recovery"), store, fileOps = fullDisk)
    private val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)

    @AfterTest
    fun tearDown() {
        controller.close()
        sync.close()
        root.toFile().deleteRecursively()
    }

    private fun ComposeUiTest.assertHiddenDuringTheShow() {
        var presenting by mutableStateOf(false)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller, isAudiencePresenting = presenting) }
        }
        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertIsDisplayed()
        presenting = true
        waitForIdle()
        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertDoesNotExist()
        presenting = false
        waitForIdle()
        onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertIsDisplayed()
    }

    @Test
    fun aReadOnlyDeckShowsNoMessageToTheAudience() = runComposeUiTest {
        store.loadInitial(deck, readOnlyReason = "Read-only file")
        assertIs<SyncState.ReadOnly>(store.sync)
        assertHiddenDuringTheShow()
    }

    @Test
    fun aFailedSaveShowsNoMessageToTheAudience() = runComposeUiTest {
        runBlocking {
            sync.open()
            store.edit("Local") { it.copy(title = "Local") }
            assertIs<SyncState.WriteFailed>(sync.flushNow())
        }
        assertHiddenDuringTheShow()
    }
}
