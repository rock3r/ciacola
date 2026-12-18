package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jetbrains.skiko.MainUIDispatcher

/**
 * The full-deck check in Studio runs its engine work off the UI thread. This test checks that it finds
 * exactly what the check found when it ran on the UI thread: the same findings, in the same order, with
 * the same IDs and stage positions. It covers every bundled deck, as shipped and after edits.
 */
class FullDeckCheckSameFindingsTest {

    private fun bundled(reg: DocumentDeckRegistration): DeckDocument {
        val raw = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(reg.resourcePath)) {
            "Missing ${reg.resourcePath}"
        }.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
        val decoded = DeckDocumentCodec.decode(rawText = raw, specimens = reg.specimens, effects = BuildEffectRegistry.Standard)
        return (decoded as DeckDecodeResult.Success).document
    }

    /** Edits that change findings: dim text, moved nodes, a removed slide and two swapped slides. */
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

    /** The check as it ran before: the engine on the UI thread (the AWT event thread). */
    private suspend fun onUiThread(reg: DocumentDeckRegistration, document: DeckDocument): List<DocumentLintIssue> =
        DocumentDeckLintEngine(specimens = reg.specimens, effects = BuildEffectRegistry.Standard).use { engine ->
            OffscreenSceneThread.run {
                engine.lintFullDeck(
                    document = document,
                    themeNames = document.themes.keys.toList(),
                    ignoreStore = InsightsIgnoreStore.readOnly(warn = {}),
                ).issues
            }
        }

    /** The check as Studio runs it now: through the controller, which publishes on the UI thread. */
    private suspend fun throughController(reg: DocumentDeckRegistration, document: DeckDocument): List<DocumentLintIssue> {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, specimens = reg.specimens)
        val uiScope = CoroutineScope(SupervisorJob() + MainUIDispatcher)
        try {
            controller.startFullDeckAudit(scope = uiScope, themeNames = document.themes.keys.toList()).join()
            assertEquals(null, controller.lastError, "${reg.id}: the check completes")
            return controller.allIssues
        } finally {
            uiScope.cancel()
            controller.close()
        }
    }

    private fun assertSameFindings(label: String, before: List<DocumentLintIssue>, after: List<DocumentLintIssue>) {
        assertEquals(before.size, after.size, "$label: finding count")
        before.zip(after).forEachIndexed { i, (b, a) -> assertEquals(b, a, "$label: finding $i") }
        assertEquals(before, after, label)
    }

    @Test
    fun bundledDecksGetTheSameFindingsOffTheUiThread() = runBlocking {
        var total = 0
        for (reg in AllDocumentDecks.entries) {
            val document = bundled(reg)
            val before = onUiThread(reg, document)
            assertSameFindings(reg.id, before, throughController(reg, document))
            total += before.size
        }
        assertTrue(total > 0, "the bundled decks have findings to compare")
    }

    @Test
    fun editedDecksGetTheSameFindingsOffTheUiThread() = runBlocking {
        var changed = 0
        for (reg in AllDocumentDecks.entries) {
            val original = bundled(reg)
            val document = edited(original)
            val before = onUiThread(reg, document)
            assertSameFindings("${reg.id} (edited)", before, throughController(reg, document))
            if (before != onUiThread(reg, original)) changed++
        }
        assertTrue(changed > 0, "the edits change the findings, so the comparison covers new results")
    }
}
