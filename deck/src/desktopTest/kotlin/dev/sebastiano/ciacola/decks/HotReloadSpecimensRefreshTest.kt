package dev.sebastiano.ciacola.decks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Text
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.discoverEntries
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.refreshCatalogForHotReload
import dev.sebastiano.ciacola.replications.jewel.ALL_JEWEL_AND_NJPT_SPECIMENS
import dev.sebastiano.ciacola.studio.mergeDiscoveredAndExternalDecks
import dev.sebastiano.ciacola.studio.openRecoveryCopyIntoStore
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HotReloadSpecimensRefreshTest {

    @Test
    fun `refreshSpecimens rebuilds registries while keeping reference stability between refreshes`() {
        val beforeFoundation = AllDocumentDecks.foundation.specimens
        val beforeShaders = AllDocumentDecks.shadersQuickie2025.specimens
        val beforeJewel = AllDocumentDecks.jewelTalk2024.specimens
        val beforeNjpt = AllDocumentDecks.notJustPlainText2024.specimens
        val beforeTypography = typographySpecimens
        val beforeAll = AllDocumentDecks.allSpecimens
        val beforeJewelCatalog = ALL_JEWEL_AND_NJPT_SPECIMENS

        assertSame(beforeFoundation, AllDocumentDecks.foundation.specimens)
        assertSame(beforeFoundation, foundationSpecimens)
        assertSame(beforeShaders, shadersQuickieSpecimens)
        assertSame(beforeJewel, jewelTalkSpecimens)
        assertSame(beforeNjpt, notJustPlainTextSpecimens)
        assertSame(beforeTypography, typographySpecimens)
        assertSame(beforeAll, AllDocumentDecks.allSpecimens)
        assertSame(beforeJewelCatalog, ALL_JEWEL_AND_NJPT_SPECIMENS)
        assertSame(beforeFoundation, AllDocumentDecks.resolveSpecimensForDeck("foundation"))
        assertSame(beforeAll, AllDocumentDecks.resolveSpecimensForDeck("unknown-custom-deck"))

        val prevEpoch = AllDocumentDecks.specimensEpoch
        val nextEpoch = AllDocumentDecks.refreshSpecimens()
        assertTrue(nextEpoch > prevEpoch)

        val afterFoundation = AllDocumentDecks.foundation.specimens
        val afterShaders = AllDocumentDecks.shadersQuickie2025.specimens
        val afterJewel = AllDocumentDecks.jewelTalk2024.specimens
        val afterNjpt = AllDocumentDecks.notJustPlainText2024.specimens
        val afterTypography = typographySpecimens
        val afterAll = AllDocumentDecks.allSpecimens
        val afterJewelCatalog = ALL_JEWEL_AND_NJPT_SPECIMENS

        assertNotSame(beforeFoundation, afterFoundation)
        assertNotSame(beforeShaders, afterShaders)
        assertNotSame(beforeJewel, afterJewel)
        assertNotSame(beforeNjpt, afterNjpt)
        assertNotSame(beforeTypography, afterTypography)
        assertNotSame(beforeAll, afterAll)
        assertNotSame(beforeJewelCatalog, afterJewelCatalog)

        assertSame(afterFoundation, AllDocumentDecks.foundation.specimens)
        assertSame(afterFoundation, foundationSpecimens)
        assertSame(afterShaders, shadersQuickieSpecimens)
        assertSame(afterJewel, jewelTalkSpecimens)
        assertSame(afterNjpt, notJustPlainTextSpecimens)
        assertSame(afterTypography, typographySpecimens)
        assertSame(afterAll, AllDocumentDecks.allSpecimens)
        assertSame(afterJewelCatalog, ALL_JEWEL_AND_NJPT_SPECIMENS)
        assertEquals(beforeFoundation.ids, afterFoundation.ids)
        assertEquals(beforeShaders.ids, afterShaders.ids)
        assertEquals(beforeJewel.ids, afterJewel.ids)
        assertEquals(beforeNjpt.ids, afterNjpt.ids)
        assertEquals(beforeTypography.ids, afterTypography.ids)
        assertEquals(beforeAll.ids, afterAll.ids)
        assertEquals(beforeJewelCatalog, afterJewelCatalog)
    }

    @Test
    fun `refreshSpecimens picks up added or split specimens across AllDocumentDecks and DeckCatalog`() {
        val tmpDir = Files.createTempDirectory("ciacola-hotreload-catalog-")
        try {
            Files.writeString(
                tmpDir.resolve("custom-deck.deck.json"),
                """{"format":1,"id":"custom-deck","title":"Custom Deck","slides":[{"id":"s1"}]}""",
                StandardCharsets.UTF_8,
            )

            var includeSplitSpecimen = false
            AllDocumentDecks.withSpecimenBuildersForTesting(
                DocumentDeckSpecimenBuilders(
                    foundation = {
                        deckSpecimens {
                            specimen(FOUNDATION_AMBIENT_MESH_REF, label = "Ambient Vertex Mesh") {
                                content { Box(Modifier.fillMaxSize()) }
                            }
                            if (includeSplitSpecimen) {
                                specimen("foundation.hotSplitCard", label = "Hot Split Card") {
                                    content { Text("Split card") }
                                }
                            }
                        }
                    },
                ),
            ) {
                val initialFoundation = AllDocumentDecks.foundation.specimens
                assertNull(initialFoundation.find("foundation.hotSplitCard"))
                assertNull(AllDocumentDecks.allSpecimens.find("foundation.hotSplitCard"))

                // Populate DeckCatalog dirCatalogCache within TTL before hot reload.
                val cachedEntriesBefore = DeckCatalog.discoverEntries(tmpDir, forceRefresh = false)
                assertNull(
                    DeckCatalog.byId(DeckCatalog.FOUNDATION_ID, cachedEntriesBefore)
                        .specimens.find("foundation.hotSplitCard"),
                )

                // Simulate Compose Hot Reload recompiling FoundationSpecimens with the new specimen.
                includeSplitSpecimen = true
                AllDocumentDecks.refreshSpecimens()
                DeckCatalog.refreshCatalogForHotReload()

                val refreshedFoundation = AllDocumentDecks.foundation.specimens
                assertNotSame(initialFoundation, refreshedFoundation)
                assertNotNull(refreshedFoundation.find("foundation.hotSplitCard"))
                assertNotNull(foundationSpecimens.find("foundation.hotSplitCard"))
                assertNotNull(AllDocumentDecks.resolveSpecimensForDeck("foundation").find("foundation.hotSplitCard"))
                assertNotNull(AllDocumentDecks.allSpecimens.find("foundation.hotSplitCard"))
                assertNotNull(AllDocumentDecks.resolveSpecimensForDeck("custom-deck").find("foundation.hotSplitCard"))

                // Even with forceRefresh = false, DeckCatalog must expose the refreshed specimens.
                val refreshedEntries = DeckCatalog.discoverEntries(tmpDir, forceRefresh = false)
                assertNotNull(
                    DeckCatalog.byId(DeckCatalog.FOUNDATION_ID, refreshedEntries)
                        .specimens.find("foundation.hotSplitCard"),
                )
                assertNotNull(
                    DeckCatalog.byIdOrNull("custom-deck", refreshedEntries)
                        ?.specimens?.find("foundation.hotSplitCard"),
                )
            }
        } finally {
            tmpDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `openRecoveryCopyIntoStore and sessionOpenedExternalDecks resolve refreshed specimens after hot reload`() {
        val tmpDir = Files.createTempDirectory("ciacola-hotreload-recovery-")
        try {
            var includeHotWidget = false
            AllDocumentDecks.withSpecimenBuildersForTesting(
                DocumentDeckSpecimenBuilders(
                    foundation = {
                        deckSpecimens {
                            specimen(FOUNDATION_AMBIENT_MESH_REF, label = "Ambient Vertex Mesh") {
                                content { Box(Modifier.fillMaxSize()) }
                            }
                            if (includeHotWidget) {
                                specimen("foundation.hotRecoveredWidget", label = "Recovered Widget") {
                                    content { Text("Recovered") }
                                }
                            }
                        }
                    },
                ),
            ) {
                val staleExternalEntry = DeckEntry(
                    id = "foundation",
                    title = "Foundation External",
                    specimens = DeckSpecimenRegistry.Empty,
                    externalFilePath = tmpDir.resolve("ext-foundation.deck.json").toString(),
                )
                val doc = DeckDocument(
                    id = "foundation",
                    title = "Recovered Title",
                    slides = listOf(
                        SlideSpec(
                            id = "s1",
                            nodes = listOf(
                                NodeSpec(
                                    id = "sp1",
                                    frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 240.0),
                                    specimen = SpecimenPayload(ref = "foundation.hotRecoveredWidget"),
                                ),
                            ),
                        ),
                    ),
                )
                val recoveryFile = tmpDir.resolve("recovery.deck.json")
                Files.writeString(recoveryFile, CanonicalJson.print(doc), StandardCharsets.UTF_8)

                // Hot reload adds the new specimen after staleExternalEntry was captured.
                includeHotWidget = true
                AllDocumentDecks.refreshSpecimens()

                val store = DeckDocumentStore(
                    initialDocument = doc.copy(title = "Initial"),
                    initialLoad = DeckLoadState.Loaded,
                    specimens = AllDocumentDecks.resolveSpecimensForDeck("foundation"),
                )
                openRecoveryCopyIntoStore(recoveryFile, staleExternalEntry, store)
                assertEquals("Recovered Title", store.document.title)
                assertTrue(
                    store.lintIssues.none { it.code == "UNKNOWN_SPECIMEN_REF" },
                    "openRecoveryCopyIntoStore must validate against refreshed specimens; got ${store.lintIssues}",
                )

                val merged = mergeDiscoveredAndExternalDecks(
                    discovered = emptyList(),
                    sessionOpenedExternalDecks = listOf(staleExternalEntry),
                )
                assertEquals(1, merged.size)
                assertSame(AllDocumentDecks.resolveSpecimensForDeck("foundation"), merged.single().specimens)
                assertNotNull(merged.single().specimens.find("foundation.hotRecoveredWidget"))
            }
        } finally {
            tmpDir.toFile().deleteRecursively()
        }
    }
}
