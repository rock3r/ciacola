package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.inspector.document.SP_TO_DOCUMENT_UNITS
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Design → Text shows the tracking, slant, alignment and colour a text gets from its style role, as the stage draws them. */
@OptIn(ExperimentalTestApi::class)
class TextRoleValuesShownTest {

    private fun setup(role: TextStyleOverride?, text: TextPayload, beat: Int = 0): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val node = NodeSpec(id = "a", frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 100.0), text = text)
        val typography = if (role == null) emptyMap() else mapOf("title" to role)
        val document = DeckDocument(
            id = "roles",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = typography)),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", beat)
        controller.selectNode("a")
        controller.editAllBuilds = beat == 0
        return store to controller
    }

    private fun title(align: String? = null) = TextPayload(value = RichTextValue.Plain("words"), style = "title", align = align)

    private fun DeckDocumentStore.shownText(beat: Int) =
        JsonMergePatch.resolveNodeAtBeat(document.slides.first().nodes.first { it.id == "a" }, beat).text

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.align(value: String) = onNodeWithTag("ciacola-doc-text-align-$value", useUnmergedTree = true)

    private fun ComposeUiTest.italic() =
        onNode(isToggleable() and (hasTestTag("ciacola-doc-text-italic") or hasAnyAncestor(hasTestTag("ciacola-doc-text-italic"))), useUnmergedTree = true)

    private fun ComposeUiTest.trackingField(): Double? =
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-tracking", useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text?.toDoubleOrNull()

    @Test
    fun `tracking of the preset role`() = runComposeUiTest {
        val (_, c) = setup(role = null, text = title())
        show(c)
        // The preset's title style has a letter spacing of -1 sp.
        assertEquals(-1.0 * SP_TO_DOCUMENT_UNITS, trackingField())
    }

    @Test
    fun `tracking of the deck theme's role`() = runComposeUiTest {
        val (_, c) = setup(role = TextStyleOverride(tracking = 5.0), text = title())
        show(c)
        assertEquals(5.0, trackingField())
    }

    @Test
    fun `one click turns off an italic that comes from the role`() = runComposeUiTest {
        val (store, c) = setup(role = TextStyleOverride(italic = true), text = title())
        show(c)
        italic().assertIsOn()
        italic().performClick()
        waitForIdle()
        assertEquals(false, store.shownText(0)?.italic)
        italic().assertIsOff()
    }

    @Test
    fun `a role's alignment is shown and Left can be picked on a later build`() = runComposeUiTest {
        val (store, c) = setup(role = TextStyleOverride(align = "center"), text = title(), beat = 1)
        show(c)
        align("center").assertIsSelected()
        align("start").assertIsNotSelected()
        align("start").performClick()
        waitForIdle()
        assertEquals("start", store.shownText(1)?.align)
        assertEquals(null, store.shownText(0)?.align, "the first build keeps the role's alignment")
        align("start").assertIsSelected()
    }

    @Test
    fun `right is shown as Align right`() = runComposeUiTest {
        val (_, c) = setup(role = null, text = title(align = "right"))
        show(c)
        align("end").assertIsSelected()
        align("start").assertIsNotSelected()
    }

    @Test
    fun `justified text selects no alignment button`() = runComposeUiTest {
        val (_, c) = setup(role = null, text = title(align = "justify"))
        show(c)
        for (value in listOf("start", "center", "end")) align(value).assertIsNotSelected()
    }

    @Test
    fun `Foreground can be picked on a later build of a text with a role colour`() = runComposeUiTest {
        val (store, c) = setup(role = TextStyleOverride(color = "accent"), text = title(), beat = 1)
        show(c)
        onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-color-token-foreground", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("foreground", store.shownText(1)?.color)
        assertEquals(null, store.shownText(0)?.color, "the first build keeps the role's colour")
    }

    @Test
    fun `the stage toolbar shows the colour of the role`() {
        val (store, _) = setup(role = TextStyleOverride(color = "accent"), text = title())
        assertEquals(listOf<String?>("accent"), toolbarValuesFor(store.document, title(), 0, 5).colors)
        val own = title().copy(color = "danger")
        assertEquals(listOf<String?>("danger"), toolbarValuesFor(store.document, own, 0, 5).colors)
    }
}
