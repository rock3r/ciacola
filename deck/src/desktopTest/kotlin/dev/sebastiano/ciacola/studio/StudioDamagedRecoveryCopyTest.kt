package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.inspector.sync.RecoveryCopyEntry
import dev.sebastiano.ciacola.inspector.sync.RecoverySource
import dev.sebastiano.ciacola.inspector.sync.SyncStatusSeverity
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** Opening a damaged recovery copy over an open deck keeps the deck and tells the author. */
@OptIn(ExperimentalTestApi::class)
class StudioDamagedRecoveryCopyTest {

    @Test
    fun theAuthorIsToldWhenACopyCannotReplaceTheOpenDeck() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-damaged-copy")
        val file = dir.resolve("talk.deck.json")
        fun deck(title: String) = CanonicalJson.print(DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s1"))))
        Files.writeString(file, deck("Open"))
        val damaged = dir.resolve("damaged.deck.json").also { Files.writeString(it, "{ damaged") }
        val good = dir.resolve("good.deck.json").also { Files.writeString(it, deck("Copy")) }
        val store = DeckDocumentStore()
        val sync = DeckFileSync(file, dir.resolve("recovery"), store)
        try {
            assertEquals(DeckLoadState.Loaded, runBlocking { sync.open() })
            var controller: DocumentSyncController? = null
            setContent { controller = rememberDocumentSyncController(store, sync, DeckEntry(id = "talk", title = "Talk")) }
            waitForIdle()
            val c = checkNotNull(controller)
            fun entry(path: java.nio.file.Path) =
                RecoveryCopyEntry(path.toString(), "copy", path, RecoverySource.AppDataRecovery, modifiedMillis = 0L)

            runOnIdle { c.openRecoveryEntry(entry(damaged)) }
            assertEquals("Open", store.document.title)
            assertFalse(store.canUndo, "nothing was opened")
            assertEquals(SyncStatusSeverity.Error, c.statusNotice?.severity)

            runOnIdle { c.openRecoveryEntry(entry(good)) }
            assertEquals("Copy", store.document.title)
            assertNull(c.statusNotice)
        } finally {
            sync.close()
            dir.toFile().deleteRecursively()
        }
    }
}
