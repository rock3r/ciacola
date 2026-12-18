package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The full-deck check keeps its contrast backdrop renders and uses them again for equal render inputs.
 * This test checks that the kept renders change no finding: on every bundled deck, a check with the
 * render cache finds exactly what a check without it finds (same findings, order, IDs and positions).
 * It covers a first check, a check of the same deck again, and a check after edits, where the cache
 * serves the slides whose masked backdrop did not change.
 */
class DeckCheckRenderCacheSameFindingsTest {

    private fun bundled(reg: DocumentDeckRegistration): DeckDocument {
        val raw = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(reg.resourcePath)) {
            "Missing ${reg.resourcePath}"
        }.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
        val decoded = DeckDocumentCodec.decode(rawText = raw, specimens = reg.specimens, effects = BuildEffectRegistry.Standard)
        return (decoded as DeckDecodeResult.Success).document
    }

    /** Recolored text, moved nodes, a removed slide and two swapped slides. */
    private fun edited(document: DeckDocument): DeckDocument {
        fun NodeSpec.edit(slideIndex: Int): NodeSpec = when {
            text != null && slideIndex % 3 == 0 -> copy(text = text!!.copy(color = "#202020"))
            frame != null && slideIndex % 4 == 1 -> copy(frame = frame!!.copy(x = (frame!!.x ?: 0.0) + 400.0))
            else -> this
        }
        val slides = document.slides.mapIndexed { i, slide ->
            slide.copy(nodes = slide.nodes.mapIndexed { n, node -> if (n == 0) node.edit(i) else node })
        }.dropLast(1).toMutableList()
        if (slides.size > 2) slides[1] = slides[2].also { slides[2] = slides[1] }
        return document.copy(slides = slides)
    }

    private suspend fun check(engine: DocumentDeckLintEngine, document: DeckDocument): List<DocumentLintIssue> =
        withContext(Dispatchers.Default) {
            engine.lintFullDeck(
                document = document,
                themeNames = document.themes.keys.toList(),
                ignoreStore = InsightsIgnoreStore.readOnly(warn = {}),
            ).issues
        }

    private suspend fun uncached(reg: DocumentDeckRegistration, document: DeckDocument): List<DocumentLintIssue> =
        DocumentDeckLintEngine(specimens = reg.specimens, renderCacheMaxBytes = 0L).use { check(it, document) }

    private fun assertSameFindings(label: String, expected: List<DocumentLintIssue>, actual: List<DocumentLintIssue>) {
        assertEquals(expected.size, actual.size, "$label: finding count")
        expected.zip(actual).forEachIndexed { i, (e, a) -> assertEquals(e, a, "$label: finding $i") }
    }

    @Test
    fun keptRendersChangeNoFindingOnAnyBundledDeck() = runBlocking {
        var editHits = 0
        var compared = 0
        for (reg in AllDocumentDecks.entries) {
            val original = bundled(reg)
            val changed = edited(original)
            val expectedOriginal = uncached(reg, original)
            val expectedChanged = uncached(reg, changed)
            DocumentDeckLintEngine(specimens = reg.specimens).use { engine ->
                assertSameFindings("${reg.id}: first check", expectedOriginal, check(engine, original))
                assertSameFindings("${reg.id}: same deck again", expectedOriginal, check(engine, original))
                val before = engine.renderCacheStats()
                assertSameFindings("${reg.id}: after edits", expectedChanged, check(engine, changed))
                editHits += engine.renderCacheStats().hits - before.hits
                // A cleared cache must also give the same findings.
                engine.clearCache()
                assertSameFindings("${reg.id}: after clearing the cache", expectedChanged, check(engine, changed))
            }
            compared += expectedOriginal.size + expectedChanged.size
        }
        assertTrue(compared > 0, "the bundled decks have findings to compare")
        assertTrue(editHits > 0, "the check after edits uses kept renders, so the comparison covers cache hits")
    }
}
