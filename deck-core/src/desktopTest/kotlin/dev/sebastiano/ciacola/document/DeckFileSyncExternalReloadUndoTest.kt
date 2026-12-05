package dev.sebastiano.ciacola.document

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Verifies that a clean external reload is counted for Studio's passive reload cue and is an
 * ordinary undo step: undo restores Studio's previous version and saves it, redo re-applies the
 * disk version, and local edits made after a reload are undone before the reload.
 */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncExternalReloadUndoTest {

    private fun makeDoc(title: String, headline: String = title): DeckDocument = DeckDocument(
        id = "sync-test",
        title = title,
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "h", text = TextPayload(value = RichTextValue.Plain(headline))),
                ),
            ),
        ),
    )

    private fun writeCanonicalAtomic(target: Path, doc: DeckDocument) {
        val tmp = target.parent.resolve(".ext-${System.nanoTime()}.tmp")
        Files.writeString(tmp, CanonicalJson.print(doc), StandardCharsets.UTF_8)
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    @Test
    fun cleanExternalReloadIsCountedAndUndoRestoresStudioVersionThenRedoReappliesDisk() = runBlocking {
        val dir = Files.createTempDirectory("external-reload-undo")
        try {
            val target = dir.resolve("deck.deck.json")
            Files.writeString(target, CanonicalJson.print(makeDoc("V1")))
            val store = DeckDocumentStore()
            val sync = DeckFileSync(targetFile = target, recoveryRootDir = dir.resolve("rec"), store = store)
            try {
                assertEquals(DeckLoadState.Loaded, sync.open())
                assertEquals(0L, sync.externalReloadCount, "opening the deck is not a reload")

                // Without any earlier Studio edit, the reload is still counted and undoable.
                writeCanonicalAtomic(target, makeDoc("V2-Disk"))
                sync.pollExternalChangesNow()
                assertEquals("V2-Disk", store.document.title)
                assertEquals(1L, sync.externalReloadCount)
                assertTrue(store.canUndo)

                store.undo()
                assertEquals("V1", store.document.title)
                assertEquals(SyncState.Saved, sync.flushNow())
                assertEquals(CanonicalJson.print(makeDoc("V1")), Files.readString(target))
                sync.pollExternalChangesNow()
                assertEquals(1L, sync.externalReloadCount, "Studio's own save is not a reload")

                store.redo()
                assertEquals("V2-Disk", store.document.title)
                assertEquals(SyncState.Saved, sync.flushNow())
                assertEquals(CanonicalJson.print(makeDoc("V2-Disk")), Files.readString(target))

                // A rewrite with the same content (for example, reformatted JSON) is not counted.
                Files.writeString(target, CanonicalJson.print(makeDoc("V2-Disk")) + "\n")
                sync.pollExternalChangesNow()
                assertEquals(1L, sync.externalReloadCount)

                // A local edit after a reload is undone first; the reload stays until undone itself.
                writeCanonicalAtomic(target, makeDoc("V3-Disk"))
                sync.pollExternalChangesNow()
                assertEquals(2L, sync.externalReloadCount)
                assertTrue(store.edit { makeDoc("V4-Local") })
                store.undo()
                assertEquals("V3-Disk", store.document.title)
                store.redo()
                assertEquals("V4-Local", store.document.title)

                // An external change over unsaved edits is a conflict, not a reload.
                writeCanonicalAtomic(target, makeDoc("V5-Disk"))
                sync.pollExternalChangesNow()
                assertIs<SyncState.Conflict>(store.sync)
                assertEquals("V4-Local", store.document.title)
                assertEquals(2L, sync.externalReloadCount)
            } finally {
                sync.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sameSizeAtomicReplaceWithinOneTimestampTickIsStillDetected() = runBlocking {
        val dir = Files.createTempDirectory("external-reload-same-tick")
        try {
            val target = dir.resolve("deck.deck.json")
            Files.writeString(target, CanonicalJson.print(makeDoc("V1")))
            // Without file keys (some Windows filesystems) only size and mtime are available.
            if (Files.readAttributes(target, BasicFileAttributes::class.java).fileKey() == null) return@runBlocking
            val store = DeckDocumentStore()
            val sync = DeckFileSync(targetFile = target, recoveryRootDir = dir.resolve("rec"), store = store)
            try {
                assertEquals(DeckLoadState.Loaded, sync.open())
                val tick = Files.getLastModifiedTime(target)

                // Same byte length and the same modification time: only the file identity changes.
                writeCanonicalAtomic(target, makeDoc("V2"))
                Files.setLastModifiedTime(target, tick)
                assertEquals(Files.size(target), CanonicalJson.print(makeDoc("V1")).toByteArray().size.toLong())
                sync.pollExternalChangesNow()
                assertEquals("V2", store.document.title)

                writeCanonicalAtomic(target, makeDoc("V3"))
                Files.setLastModifiedTime(target, tick)
                sync.pollExternalChangesNow()
                assertEquals("V3", store.document.title)
            } finally {
                sync.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
