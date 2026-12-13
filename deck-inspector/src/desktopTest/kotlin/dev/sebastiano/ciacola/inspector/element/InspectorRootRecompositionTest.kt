package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorUi
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Design and Theme inspector roots read only the small values they show, so an edit that
 * changes nothing they show does not recompose them (#229).
 */
@OptIn(ExperimentalTestApi::class)
class InspectorRootRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    private fun count(scope: String): Int = counts[scope]?.get() ?: 0

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun DeckDocument.withNode(id: String, opacity: Double): DeckDocument = copy(
        slides = slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == id) n.copy(opacity = opacity) else n }) },
    )

    private fun DeckDocument.withTitleSize(size: Double): DeckDocument = copy(
        themes = themes.mapValues { (_, t) -> t.copy(typography = t.typography + ("title" to TextStyleOverride(size = size))) },
    )

    /** Runs [edit] [times] times, idling after each, and returns how often each root composed meanwhile. */
    private fun ComposeUiTest.recompositionsDuring(times: Int, edit: (Int) -> Unit): Map<String, Int> {
        waitForIdle()
        val before = mapOf(
            StudioCompositionProbe.ElementInspectorRoot to count(StudioCompositionProbe.ElementInspectorRoot),
            StudioCompositionProbe.ThemeInspectorRoot to count(StudioCompositionProbe.ThemeInspectorRoot),
        )
        repeat(times) { i ->
            runOnIdle { edit(i) }
            waitForIdle()
        }
        return before.mapValues { (scope, start) -> count(scope) - start }
    }

    @Test
    fun `an edit that the inspector roots do not show leaves them alone`() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("a")
        }
        val theme = DocumentThemeInspectorController(store)
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Row {
                    Box(Modifier.size(380.dp, 1000.dp)) { DocumentElementInspectorUi(controller = element, onCopyText = { true }) }
                    Box(Modifier.size(420.dp, 1000.dp)) { DocumentThemeInspectorUi(controller = theme) }
                }
            }
        }

        // Another element on the same slide, each edit then saved as autosave does: neither root shows it.
        val otherElement = recompositionsDuring(EDITS) { i ->
            store.edit("Opacity of b") { it.withNode("b", 0.5 - i * 0.05) }
            store.markSaved(store.revision)
        }
        // The theme's type scale: the Design root does not show it.
        val themeEdit = recompositionsDuring(EDITS) { i -> store.edit("Title size") { it.withTitleSize(60.0 + i) } }
        // The selected element: the Design root shows it, the Theme root does not.
        val selectedElement = recompositionsDuring(EDITS) { i -> store.edit("Opacity of a") { it.withNode("a", 0.5 - i * 0.05) } }

        println("#229 Design/Theme root recompositions over $EDITS edits each:")
        println("  edit another element and save: $otherElement")
        println("  edit the theme:         $themeEdit")
        println("  edit the selected node: $selectedElement")

        assertEquals(0, otherElement.getValue(StudioCompositionProbe.ElementInspectorRoot), "Design root, another element edited")
        assertEquals(0, otherElement.getValue(StudioCompositionProbe.ThemeInspectorRoot), "Theme root, another element edited")
        assertEquals(0, themeEdit.getValue(StudioCompositionProbe.ElementInspectorRoot), "Design root, theme edited")
        assertEquals(0, selectedElement.getValue(StudioCompositionProbe.ThemeInspectorRoot), "Theme root, selected element edited")
        assertEquals(EDITS, selectedElement.getValue(StudioCompositionProbe.ElementInspectorRoot), "the Design root still shows each edit of its node")
    }

    private companion object {
        const val EDITS = 5
    }
}
