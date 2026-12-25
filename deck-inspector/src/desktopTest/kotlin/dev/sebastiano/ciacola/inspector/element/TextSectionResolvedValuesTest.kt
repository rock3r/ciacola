package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.click
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Text section shows the size, line height, weight and font a node renders with (#178). */
@OptIn(ExperimentalTestApi::class)
class TextSectionResolvedValuesTest {

    private val doc = DeckDocument(
        id = "text-values",
        title = "Text values",
        defaultTheme = "dark",
        fonts = listOf(DeckFontDeclaration(family = "Inter"), DeckFontDeclaration(family = "JetBrains Mono")),
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = mapOf(
                    "body" to TextStyleOverride(font = "Inter", size = 60.0, lineHeight = 80.0, weight = 600),
                ),
            ),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    text("themed", TextPayload(value = RichTextValue.Plain("Themed body"), style = "body", font = "JetBrains Mono")),
                    text("preset", TextPayload(value = RichTextValue.Plain("Preset subheading"), style = "subheading")),
                    text(
                        "sized",
                        TextPayload(
                            value = RichTextValue.Plain("Own size"),
                            style = "body",
                            size = 50.0,
                            align = "center",
                            color = "accent",
                            italic = true,
                            verticalAlign = "bottom",
                            autofit = true,
                        ),
                    ),
                    text("boxed", TextPayload(value = RichTextValue.Plain("Text box"), style = "body", layout = TextLayouts.BOX)),
                ),
            ),
        ),
    )

    private fun text(id: String, payload: TextPayload) =
        NodeSpec(id = id, frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0), text = payload)

    private fun ComposeUiTest.showInspectorFor(vararg nodeIds: String): DeckDocumentStore {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNodes(nodeIds.toSet(), primaryId = nodeIds.first())
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return store
    }

    private fun ComposeUiTest.menuShows(row: String, value: String) =
        onNode(hasText(value) and hasAnyAncestor(hasTestTag("ciacola-doc-text-$row-dropdown")), useUnmergedTree = true).assertExists()

    private fun ComposeUiTest.pickFromMenu(row: String, value: String) {
        // A MenuComboBox opens from the pointer or the keyboard, not from a semantics click.
        onNodeWithTag("ciacola-doc-text-$row-dropdown", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        // The menu item merges its label, so the merged node carries the click.
        onNodeWithText(value).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    /** Checks that [ids] have [picked] now, and [before] again after one undo step. */
    private fun <T> DeckDocumentStore.assertPickedInOneStep(ids: List<String>, picked: T, before: List<T>, read: (TextPayload) -> T) {
        fun values() = ids.map { id -> read(checkNotNull(document.slides.single().nodes.first { it.id == id }.text)) }
        assertEquals(ids.map { picked }, values(), "the pick reaches every selected text")
        undo()
        assertEquals(before, values(), "one undo step brings every value back")
    }

    @Test
    fun `different styles show Mixed, and a pick reaches every text`() = runComposeUiTest {
        val store = showInspectorFor("themed", "preset")
        menuShows("style", "Mixed")
        pickFromMenu("style", "Body")
        store.assertPickedInOneStep(listOf("themed", "preset"), "body", listOf("body", "subheading")) { it.style }
    }

    @Test
    fun `different fonts show Mixed, and the first text's font can be picked for every text`() = runComposeUiTest {
        val store = showInspectorFor("themed", "preset")
        menuShows("font", "Mixed")
        pickFromMenu("font", "JetBrains Mono")
        store.assertPickedInOneStep(listOf("themed", "preset"), "JetBrains Mono", listOf("JetBrains Mono", null)) { it.font }
    }

    @Test
    fun `different weights show Mixed, and a pick reaches every text`() = runComposeUiTest {
        val store = showInspectorFor("themed", "preset")
        menuShows("weight", "Mixed")
        pickFromMenu("weight", "600")
        store.assertPickedInOneStep(listOf("themed", "preset"), 600, listOf(null, null)) { it.weight }
    }

    @Test
    fun `different alignments select no button, and a pick reaches every text`() = runComposeUiTest {
        val store = showInspectorFor("themed", "sized")
        for (value in listOf("start", "center", "end")) {
            onNodeWithTag("ciacola-doc-text-align-$value", useUnmergedTree = true).assertIsNotSelected()
        }
        // The button is below the test window, where a pointer click does not reach.
        onNodeWithTag("ciacola-doc-text-align-start", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        store.assertPickedInOneStep(listOf("themed", "sized"), "start", listOf(null, "center")) { it.align }
    }

    @Test
    fun `a node styled by the theme shows the theme's line height and weight`() = runComposeUiTest {
        showInspectorFor("themed")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-size", useUnmergedTree = true).assertTextEquals("60")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-line-height", useUnmergedTree = true).assertTextEquals("80")
        menuShows("weight", "600")
    }

    @Test
    fun `a node with only the preset style shows the preset's values in document units`() = runComposeUiTest {
        showInspectorFor("preset")
        // stageDark subheading: 36sp / 44sp, Medium; the stage renders at density 2.
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-size", useUnmergedTree = true).assertTextEquals("72")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-line-height", useUnmergedTree = true).assertTextEquals("88")
        menuShows("weight", "500")
    }

    @Test
    fun `a node with its own size and no line height shows Auto`() = runComposeUiTest {
        showInspectorFor("sized")
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-size", useUnmergedTree = true).assertTextEquals("50")
        onNodeWithTag("ciacola-scrub-placeholder-ciacola-doc-text-line-height", useUnmergedTree = true).assertTextEquals("Auto")
    }

    @Test
    fun `an Auto line height next to a set one shows Mixed, and typing the set one reaches both`() = runComposeUiTest {
        val store = showInspectorFor("sized", "themed")
        onNodeWithTag("ciacola-scrub-placeholder-ciacola-doc-text-line-height", useUnmergedTree = true).assertTextEquals("Mixed")
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-text-line-height", useUnmergedTree = true)
        field.performScrollTo()
        field.performClick()
        field.performTextReplacement("80")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(mapOf("sized" to 80.0, "themed" to 80.0), store.lineHeights("sized", "themed"))
    }

    @Test
    fun `different colours show Mixed, and a pick reaches every text`() = runComposeUiTest {
        val store = showInspectorFor("themed", "sized")
        onNodeWithTag("ciacola-doc-text-color-value-name", useUnmergedTree = true).assertTextEquals("Mixed")
        onNodeWithTag("ciacola-doc-text-color-modified-dot", useUnmergedTree = true).assertExists("the second text has a colour to reset")
        // The row is below the test window, where a pointer click does not reach.
        onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-color-token-foreground", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        store.assertPickedInOneStep(listOf("themed", "sized"), "foreground", listOf(null, "accent")) { it.color }
    }

    private fun ComposeUiTest.toggle(tag: String) =
        onNode(isToggleable() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))), useUnmergedTree = true)

    /** The button of a segmented control whose label has [tag]. */
    private fun ComposeUiTest.segment(tag: String) =
        onNode(isSelectable() and hasAnyDescendant(hasTestTag(tag)), useUnmergedTree = true)

    private fun ComposeUiTest.assertNoneSelected(vararg tags: String) {
        for (tag in tags) segment(tag).assertIsNotSelected()
    }

    private fun ComposeUiTest.press(tag: String) {
        // These rows are below the test window, where a pointer click does not reach.
        segment(tag).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private val mixedState = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate)

    @Test
    fun `an italic text next to an upright one is in between, and a click turns both italic`() = runComposeUiTest {
        val store = showInspectorFor("sized", "themed")
        toggle("ciacola-doc-text-italic").assert(mixedState)
        toggle("ciacola-doc-text-italic").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        store.assertPickedInOneStep(listOf("sized", "themed"), true, listOf(true, null)) { it.italic }
    }

    @Test
    fun `a text box next to a text area selects no layout, and a pick reaches both`() = runComposeUiTest {
        val store = showInspectorFor("boxed", "themed")
        assertNoneSelected("ciacola-doc-text-layout-box", "ciacola-doc-text-layout-area")
        press("ciacola-doc-text-layout-box")
        store.assertPickedInOneStep(listOf("boxed", "themed"), true, listOf(true, false)) { it.isTextBox }
    }

    @Test
    fun `different vertical alignments select none, and a pick reaches only the text areas`() = runComposeUiTest {
        val store = showInspectorFor("boxed", "themed", "sized")
        assertNoneSelected("ciacola-doc-text-vertical-top", "ciacola-doc-text-vertical-middle", "ciacola-doc-text-vertical-bottom")
        press("ciacola-doc-text-vertical-middle")
        assertNull(store.document.slides.single().nodes.first { it.id == "boxed" }.text?.verticalAlign, "a text box has no vertical alignment")
        store.assertPickedInOneStep(listOf("themed", "sized"), "middle", listOf(null, "bottom")) { it.verticalAlign }
    }

    @Test
    fun `text areas that differ in Shrink text to fit are in between, and a click turns it on for them only`() = runComposeUiTest {
        val store = showInspectorFor("boxed", "sized", "themed")
        toggle("ciacola-doc-text-autofit").assert(mixedState)
        toggle("ciacola-doc-text-autofit").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertNull(store.document.slides.single().nodes.first { it.id == "boxed" }.text?.autofit, "a text box does not shrink its text")
        store.assertPickedInOneStep(listOf("sized", "themed"), true, listOf(true, null)) { it.autofit }
    }

    private fun DeckDocumentStore.lineHeights(vararg ids: String): Map<String, Double?> =
        document.slides.single().nodes.filter { it.id in ids }.associate { it.id to it.text?.lineHeight }

    @Test
    fun `the font menu lists Theme default first, then the deck's fonts, and Theme default clears the node's font`() = runComposeUiTest {
        val store = showInspectorFor("themed")
        onNodeWithTag("ciacola-doc-text-font-dropdown", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        val items = listOf("Theme default", "Inter", "JetBrains Mono")
        for (item in items) onAllNodesWithText(item, useUnmergedTree = true).fetchSemanticsNodes().let { assert(it.isNotEmpty()) { "missing $item" } }
        assertEquals(0, onAllNodesWithText("System Serif", useUnmergedTree = true).fetchSemanticsNodes().size, "no hard-coded families")
        // The menu item merges its label, so the merged node carries the click.
        onNodeWithText("Theme default").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertNull(store.document.slides.single().nodes.first { it.id == "themed" }.text?.font, "Theme default removes the node's own font")
    }
}
