package dev.sebastiano.ciacola.inspector

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorWindow
import dev.sebastiano.ciacola.inspector.design.rememberDocumentThemeInspectorWindow
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.inspector.lint.rememberDocumentDeckLintWindow
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The Issues and Theme windows take their arguments once each frame is applied, never while
 * composing (#228). Each test reads a field in the same composition, right after the call that used
 * to set it there: it must still hold the value from before.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorWindowCompositionPurityTest {

    @Test
    fun theIssuesWindowTakesItsArgumentsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val store = DeckDocumentStore()
        val controller = DocumentDeckLintController(store)
        var slide by mutableStateOf(1)
        val seenWhileComposing = mutableListOf<Int>()
        lateinit var window: DocumentDeckLintWindow
        setContent {
            val current = slide
            window = rememberDocumentDeckLintWindow(controller = controller, currentSlideIndexProvider = { current })
            seenWhileComposing += Snapshot.withoutReadObservation { window.currentSlideIndexProvider() }
        }
        waitForIdle()
        runOnIdle { slide = 2 }
        waitForIdle()

        assertEquals(listOf(1, 1), seenWhileComposing.take(2), "the window changes after the frame is applied")
        assertEquals(2, window.currentSlideIndexProvider())
    }

    @Test
    fun theIssuesWindowKeepsInsightsCallbacksTheHostSetsAfterTheCall() = runComposeUiTest {
        val store = DeckDocumentStore()
        val controller = DocumentDeckLintController(store)
        var recompose by mutableIntStateOf(0)
        val hostCheckDeck: (CoroutineScope) -> Unit = {}
        lateinit var window: DocumentDeckLintWindow
        setContent {
            recompose
            window = rememberDocumentDeckLintWindow(controller = controller)
            // A host may set the Insights callbacks on the window after this call, as Studio's root has
            // done. An argument that did not change must not clear them.
            window.onExternalCheckDeck = hostCheckDeck
        }
        waitForIdle()
        runOnIdle { recompose++ }
        waitForIdle()

        assertSame(hostCheckDeck, window.onExternalCheckDeck)
    }

    @Test
    fun theThemeWindowTakesItsArgumentsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val store = DeckDocumentStore()
        val first = DocumentThemeInspectorController(store)
        val second = DocumentThemeInspectorController(store)
        var controller by mutableStateOf(first)
        val seenWhileComposing = mutableListOf<DocumentThemeInspectorController>()
        lateinit var window: DocumentThemeInspectorWindow
        setContent {
            val current = controller
            window = rememberDocumentThemeInspectorWindow(controller = current)
            seenWhileComposing += Snapshot.withoutReadObservation { window.controller }
        }
        waitForIdle()
        runOnIdle { controller = second }
        waitForIdle()

        assertEquals(listOf(first, first), seenWhileComposing.take(2), "the window changes after the frame is applied")
        assertSame(second, window.controller)
    }
}
