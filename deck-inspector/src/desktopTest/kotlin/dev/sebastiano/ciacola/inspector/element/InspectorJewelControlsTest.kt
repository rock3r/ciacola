package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.InspectorSegmented
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Design pane's choice rows and toolbars are stock Jewel controls (#152, #201): each is one Tab
 * stop, the arrow keys move inside it, and the chosen option carries the selected state.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorJewelControlsTest {

    private fun setup(select: String, build: Int = 0): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "jewel-controls",
            title = "Jewel controls",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(id = "title", frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 100.0), text = TextPayload(value = RichTextValue.Plain("Title"))),
                        NodeSpec(id = "other", frame = FrameSpec(x = 300.0, y = 500.0, w = 200.0, h = 100.0), text = TextPayload(value = RichTextValue.Plain("Other"))),
                        NodeSpec(
                            id = "snippet",
                            frame = FrameSpec(x = 100.0, y = 300.0, w = 800.0, h = 200.0),
                            code = CodePayload(value = "val a = 1", language = "kotlin"),
                        ),
                        NodeSpec(
                            id = "line",
                            frame = FrameSpec(x = 100.0, y = 700.0, w = 400.0, h = 4.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "accent", width = 4.0)),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", build)
        c.selectNode(select)
        return store to c
    }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun DeckDocumentStore.node(id: String): NodeSpec = document.slides.single().nodes.first { it.id == id }

    /** The focusable segmented control (a selectable group) around the option tagged [optionTag]. */
    private fun ComposeUiTest.segmentsHolding(optionTag: String): SemanticsNodeInteraction =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and hasAnyDescendant(hasTestTag(optionTag)), useUnmergedTree = true)

    /** The segment that holds the option tagged [optionTag]: the node that carries its selected state. */
    private fun ComposeUiTest.segment(optionTag: String): SemanticsNodeInteraction =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasAnyDescendant(hasTestTag(optionTag)), useUnmergedTree = true)

    @Test
    fun textAlignmentIsOneStopWhereTheArrowsMoveAndSpaceOrEnterPick() = runComposeUiTest {
        val (store, c) = setup("title")
        show(c)
        onNodeWithTag("ciacola-doc-text-align-start", useUnmergedTree = true).assertIsSelected()
        onNodeWithTag("ciacola-doc-text-align-center", useUnmergedTree = true).assertIsNotSelected()
        val group = onNodeWithTag("ciacola-doc-text-align", useUnmergedTree = true)
        group.requestFocus()
        waitForIdle()
        // The highlight starts on the chosen alignment, and an arrow only moves it.
        group.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("Align center, 2 of 3", group.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        assertNull(store.node("title").text?.align, "an arrow does not pick")
        group.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals("center", store.node("title").text?.align)
        onNodeWithTag("ciacola-doc-text-align-center", useUnmergedTree = true).assertIsSelected()
        onNodeWithTag("ciacola-doc-text-align-start", useUnmergedTree = true).assertIsNotSelected()
        group.performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("end", store.node("title").text?.align)
        onNodeWithTag("ciacola-doc-text-align-end", useUnmergedTree = true).assertIsSelected()
    }

    @Test
    fun theAlignToolbarIsOneStopAndEnterRunsTheHighlightedAction() = runComposeUiTest {
        val (store, c) = setup("title")
        c.selectNodes(setOf("title", "other"), primaryId = "title")
        show(c)
        val toolbar = onNodeWithTag("ciacola-doc-align-toolbar", useUnmergedTree = true)
        toolbar.requestFocus()
        waitForIdle()
        // Align left, then Right moves to Align center horizontally; Enter runs it on the selection.
        toolbar.performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.Enter) }
        waitForIdle()
        fun centreX(id: String): Double = checkNotNull(store.node(id).frame).let { checkNotNull(it.x) + checkNotNull(it.w) / 2 }
        assertEquals(centreX("title"), centreX("other"), 0.5, "both are centred on one vertical line")
    }

    @Test
    fun codeFitIsAJewelSegmentedControlWhereRightPicksTheNextFit() = runComposeUiTest {
        val (store, c) = setup("snippet")
        show(c)
        segment("ciacola-doc-code-fit-default").assertIsSelected()
        segmentsHolding("ciacola-doc-code-fit-default").requestFocus()
        waitForIdle()
        segmentsHolding("ciacola-doc-code-fit-default").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("fillWidth", store.node("snippet").code?.fit)
        segment("ciacola-doc-code-fit-fillwidth").assertIsSelected()
        segment("ciacola-doc-code-fit-default").assertIsNotSelected()
        segmentsHolding("ciacola-doc-code-fit-default").performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertNull(store.node("snippet").code?.fit, "Left goes back to Default")
    }

    @Test
    fun strokeCapMovesWithTheArrowsAndAClickPicks() = runComposeUiTest {
        val (store, c) = setup("line")
        show(c)
        segment("ciacola-doc-shape-stroke-cap-round").assertIsSelected()
        segmentsHolding("ciacola-doc-shape-stroke-cap-round").requestFocus()
        waitForIdle()
        segmentsHolding("ciacola-doc-shape-stroke-cap-round").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("square", store.node("line").shape?.stroke?.cap)
        onNodeWithTag("ciacola-doc-shape-stroke-cap-butt", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("butt", store.node("line").shape?.stroke?.cap)
        segment("ciacola-doc-shape-stroke-cap-butt").assertIsSelected()
    }

    @Test
    fun theApplyScopeMovesWithTheArrows() = runComposeUiTest {
        val (_, c) = setup("title", build = 1)
        show(c)
        // Edits go to every build until the author picks This build.
        segment("ciacola-doc-apply-scope-all").assertIsSelected()
        segmentsHolding("ciacola-doc-apply-scope-all").requestFocus()
        waitForIdle()
        segmentsHolding("ciacola-doc-apply-scope-all").performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertFalse(c.editAllBuilds, "Left picks This build")
        segment("ciacola-doc-apply-scope-this").assertIsSelected()
        segment("ciacola-doc-apply-scope-all").assertIsNotSelected()
    }

    @Test
    fun rotationAndScaleLabelsAreIconsNotTextGlyphs() = runComposeUiTest {
        val (_, c) = setup("title")
        show(c)
        for (tag in listOf("ciacola-scrub-label-ciacola-doc-rotation", "ciacola-scrub-label-ciacola-doc-scale")) {
            val label = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            val texts = buildList {
                fun visit(node: androidx.compose.ui.semantics.SemanticsNode) {
                    node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
                    node.children.forEach(::visit)
                }
                visit(label)
            }
            assertTrue(texts.isEmpty(), "$tag draws an icon, not text: $texts")
        }
    }

    @Test
    fun theDeckThemeSegmentedAdapterIsAJewelSegmentedControl() = runComposeUiTest {
        var chosen by mutableStateOf("stageDark")
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(300.dp, 60.dp)) {
                    InspectorSegmented(
                        options = listOf("stageDark", "keynoteLight"),
                        selected = chosen,
                        label = { if (it == "stageDark") "Dark" else "Light" },
                        testTag = { "preset-$it" },
                        onSelect = { chosen = it },
                    )
                }
            }
        }
        waitForIdle()
        segment("preset-stageDark").assertIsSelected()
        segmentsHolding("preset-stageDark").requestFocus()
        waitForIdle()
        segmentsHolding("preset-stageDark").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("keynoteLight", chosen)
        segment("preset-keynoteLight").assertIsSelected()
        segment("preset-stageDark").assertIsNotSelected()
    }
}
