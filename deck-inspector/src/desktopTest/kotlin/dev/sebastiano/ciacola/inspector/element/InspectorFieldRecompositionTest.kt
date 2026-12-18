package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Design inspector's number fields recompose only when what they show changes. A stage drag
 * moves X and Y only, so W, H, rotation, scale and the text fields stay as they are. An edit of one
 * property, or typing the element's text, recomposes no field whose value stays the same. Before
 * this, every number field recomposed on every drag move and on every key.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorFieldRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun fieldCounts(): Map<String, Int> = counts.entries
        .filter { it.key.startsWith("${StudioCompositionProbe.InspectorNumberField}:") }
        .associate { it.key.substringAfter(':') to it.value.get() }

    private fun ComposeUiTest.recompositionsDuring(times: Int, step: (Int) -> Unit): Map<String, Int> {
        waitForIdle()
        val before = fieldCounts()
        repeat(times) { i ->
            runOnIdle { step(i) }
            waitForIdle()
        }
        return before.mapValues { (tag, start) -> (fieldCounts()[tag] ?: 0) - start }
    }

    @Test
    fun `a stage drag and an edit recompose only the fields whose values change`() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1_400.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val shown = fieldCounts().keys
        for (tag in listOf(X, Y, W, H, ROTATION, SCALE, TEXT_SIZE)) assertTrue(tag in shown, "the inspector shows $tag: $shown")

        // A horizontal stage drag: only X shows a new value on each move.
        runOnIdle { c.beginMultiDrag("a") }
        val drag = recompositionsDuring(STEPS) { i -> c.updateMultiDrag((i + 1) * 7.0, 0.0) }
        runOnIdle { c.cancelStageDragPreview() }
        waitForIdle()

        // One property edited, as a typed entry or a scrub step does.
        val rotation = recompositionsDuring(STEPS) { i ->
            c.applyPatchesToNodes("Edit rotation", mapOf("a" to buildJsonObject { put("rotation", (i + 1) * 5.0) }))
        }

        // Typing the element's text: each key is a document edit that no number field shows.
        val typing = recompositionsDuring(STEPS) { i ->
            c.applyWholeTextReplacement("Hello stage world" + "x".repeat(i + 1), live = true)
        }

        println("Number field recompositions in $STEPS steps:")
        println("  stage drag: ${drag.filterValues { it > 0 }}")
        println("  rotation edits: ${rotation.filterValues { it > 0 }}")
        println("  typing: ${typing.filterValues { it > 0 }}")

        assertTrue(drag.getValue(X) in 1..STEPS, "X follows the drag: $drag")
        assertEquals(emptyMap(), drag.filterKeys { it != X }.filterValues { it > 0 }, "the drag recomposes only X")
        assertTrue(rotation.getValue(ROTATION) in 1..STEPS, "rotation shows each edit: $rotation")
        assertEquals(emptyMap(), rotation.filterKeys { it != ROTATION }.filterValues { it > 0 }, "the edit recomposes only rotation")
        assertEquals(emptyMap(), typing.filterValues { it > 0 }, "typing recomposes no number field")
    }

    private companion object {
        const val STEPS = 10
        const val X = "ciacola-doc-frame-x"
        const val Y = "ciacola-doc-frame-y"
        const val W = "ciacola-doc-frame-w"
        const val H = "ciacola-doc-frame-h"
        const val ROTATION = "ciacola-doc-rotation"
        const val SCALE = "ciacola-doc-scale"
        const val TEXT_SIZE = "ciacola-doc-text-size"
    }
}
