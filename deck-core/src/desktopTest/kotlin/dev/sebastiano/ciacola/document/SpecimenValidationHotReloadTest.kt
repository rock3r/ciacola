package dev.sebastiano.ciacola.document

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SpecimenValidationHotReloadTest {

    private fun sampleDocument(ref: String = "demo.splitWidget"): DeckDocument = DeckDocument(
        id = "hotreload-store-doc",
        title = "Hot Reload Store Doc",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "sp1",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 240.0),
                        specimen = SpecimenPayload(ref = ref),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun configureValidationRevalidatesLoadedDocumentWithoutLosingUndoHistory() {
        val doc = sampleDocument()
        val store = DeckDocumentStore(specimens = DeckSpecimenRegistry.Empty)
        store.loadInitial(doc)
        assertTrue(
            store.lintIssues.any { it.code == "UNKNOWN_SPECIMEN_REF" && it.address == "s1/sp1" },
            "Expected initial UNKNOWN_SPECIMEN_REF, got ${store.lintIssues}",
        )

        assertTrue(store.edit("Rename title") { it.copy(title = "Edited Title") })
        assertTrue(store.canUndo)
        val revisionBefore = store.revision

        val refreshedSpecimens = deckSpecimens {
            specimen("demo.splitWidget", label = "Split Widget") {
                content { Box(Modifier.fillMaxSize()) }
            }
        }
        store.configureValidation(specimens = refreshedSpecimens)

        assertFalse(
            store.lintIssues.any { it.code == "UNKNOWN_SPECIMEN_REF" },
            "configureValidation should clear UNKNOWN_SPECIMEN_REF in place; got ${store.lintIssues}",
        )
        assertTrue(store.canUndo, "configureValidation must preserve undo history")
        assertEquals(revisionBefore, store.revision, "configureValidation must not bump document revision")
        assertEquals("Edited Title", store.document.title)
    }

    @Test
    fun fileSyncUpdateSpecimensUpdatesValidationForDiskReloads() = runBlocking {
        val dir = Files.createTempDirectory("ciacola-sync-hotreload-")
        try {
            val target = dir.resolve("talk.deck.json")
            val doc = sampleDocument()
            Files.writeString(target, CanonicalJson.print(doc), StandardCharsets.UTF_8)

            val store = DeckDocumentStore(specimens = DeckSpecimenRegistry.Empty)
            val sync = DeckFileSync(
                targetFile = target,
                recoveryRootDir = dir.resolve("rec"),
                store = store,
                specimenRegistry = DeckSpecimenRegistry.Empty,
            )
            sync.use {
                it.open()
                assertTrue(store.lintIssues.any { issue -> issue.code == "UNKNOWN_SPECIMEN_REF" })

                val refreshedSpecimens = deckSpecimens {
                    specimen("demo.splitWidget", label = "Split Widget") {
                        content { Box(Modifier.fillMaxSize()) }
                    }
                }
                it.updateSpecimens(refreshedSpecimens)
                assertTrue(store.lintIssues.none { issue -> issue.code == "UNKNOWN_SPECIMEN_REF" })

                // Simulate external disk edit updating slide title; DeckFileSync must validate using refreshed specimens.
                Files.writeString(
                    target,
                    CanonicalJson.print(doc.copy(title = "Updated From Disk")),
                    StandardCharsets.UTF_8,
                )
                it.pollExternalChangesNow()
                assertEquals("Updated From Disk", store.document.title)
                assertTrue(
                    store.lintIssues.none { issue -> issue.code == "UNKNOWN_SPECIMEN_REF" },
                    "External disk reload after updateSpecimens must not report UNKNOWN_SPECIMEN_REF; got ${store.lintIssues}",
                )
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
