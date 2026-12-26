package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The Style menu of the inspector tells a text without a style from a Body text, and can set and remove the style. */
@OptIn(ExperimentalTestApi::class)
class TextWithoutStyleMenuTest {

    private fun text(id: String, style: String?) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("words"), style = style),
    )

    private fun ComposeUiTest.show(vararg ids: String, beat: Int = 0, allBuilds: Boolean = true): DeckDocumentStore {
        val document = DeckDocument(
            id = "no-style",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to TextStyleOverride(size = 90.0)))),
            slides = listOf(SlideSpec(id = "s1", beats = List(2) { BeatSpec() }, nodes = listOf(text("plain", null), text("styled", "body")))),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", beat)
        controller.selectNodes(ids.toSet(), primaryId = ids.first())
        controller.editAllBuilds = allBuilds
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.assertRowShows(value: String) {
        onNode(hasText(value) and hasAnyAncestor(hasTestTag(STYLE)), useUnmergedTree = true).assertExists()
    }

    /** The style of [id] on the first and the second build. */
    private fun DeckDocumentStore.styles(id: String): List<String?> {
        val node = document.slides.single().nodes.first { it.id == id }
        return List(2) { JsonMergePatch.resolveNodeAtBeat(node, it).text?.style }
    }

    /** Undoes one step and expects the deck of the start, with nothing more to undo. */
    private fun DeckDocumentStore.assertOneStepBackTo(before: DeckDocument) {
        undo()
        assertEquals(before, document)
        assertFalse(canUndo, "the pick is one undo step")
    }

    @Test
    fun `a text without a style shows None, and Body gives it the style`() = runComposeUiTest {
        val store = show("plain")
        val before = store.document
        assertRowShows("None")
        pick(STYLE, "Body")
        assertEquals(listOf<String?>("body", "body"), store.styles("plain"))
        assertRowShows("Body")
        store.assertOneStepBackTo(before)
    }

    @Test
    fun `Body with This build gives the style on that build only`() = runComposeUiTest {
        val store = show("plain", beat = 1, allBuilds = false)
        val before = store.document
        pick(STYLE, "Body")
        assertEquals(listOf(null, "body"), store.styles("plain"))
        store.assertOneStepBackTo(before)
    }

    @Test
    fun `None with This build removes the style on that build only`() = runComposeUiTest {
        val store = show("styled", beat = 1, allBuilds = false)
        val before = store.document
        assertRowShows("Body")
        pick(STYLE, "None")
        assertEquals(listOf("body", null), store.styles("styled"))
        assertRowShows("None")
        store.assertOneStepBackTo(before)
    }

    @Test
    fun `None with All builds removes the style on every build`() = runComposeUiTest {
        val store = show("styled", beat = 1)
        val before = store.document
        pick(STYLE, "None")
        assertEquals(listOf<String?>(null, null), store.styles("styled"))
        store.assertOneStepBackTo(before)
    }

    @Test
    fun `a Body text next to one without a style shows Mixed, and None reaches both`() = runComposeUiTest {
        val store = show("styled", "plain")
        val before = store.document
        assertRowShows("Mixed")
        pick(STYLE, "None")
        assertEquals(listOf<String?>(null, null), store.styles("styled"))
        assertEquals(listOf<String?>(null, null), store.styles("plain"))
        store.assertOneStepBackTo(before)
    }

    @Test
    fun `Pair Fonts locks a role only for a text that takes its font from the theme`() {
        val controller = DocumentElementInspectorController(DeckDocumentStore(DeckDocument(id = "pair"), initialLoad = DeckLoadState.Loaded))
        assertEquals(FontRole.Body, controller.textFontSheetTarget("body").pairRole)
        assertNull(controller.textFontSheetTarget(null).pairRole)
    }

    private companion object {
        const val STYLE = "ciacola-doc-text-style-dropdown"
    }
}
