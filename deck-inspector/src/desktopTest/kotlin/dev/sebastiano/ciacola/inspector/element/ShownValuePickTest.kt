package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** With `This build` on a later build, picking the value a row already shows adds no change and no undo step. */
@OptIn(ExperimentalTestApi::class)
class ShownValuePickTest {

    private fun node(id: String, block: NodeSpec.() -> NodeSpec) =
        NodeSpec(id = id, frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)).block()

    private fun text(id: String, align: String? = null) = node(id) { copy(text = TextPayload(value = RichTextValue.Plain("words"), align = align)) }

    private fun lens(id: String, mode: String?) = node(id) {
        val target = NodeSpec(id = "$id-target", text = TextPayload(value = RichTextValue.Plain("zoom me")))
        copy(loupe = LoupePayload(target = "$id-target", mode = mode, children = listOf(target)))
    }

    private fun setup(vararg nodes: NodeSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList()), SlideSpec(id = "s2", title = "Second"))
        val store = DeckDocumentStore(DeckDocument(id = "picks", slides = slides), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 1)
        return store to controller
    }

    /** Selects [ids] (the first is the primary one) with `This build` on build 1. */
    private fun DocumentElementInspectorController.pickThisBuild(vararg ids: String) {
        selectNodes(ids.toSet(), primaryId = ids.first())
        editAllBuilds = false
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.first().nodes.first { it.id == id }

    private fun DeckDocumentStore.shown(id: String) = JsonMergePatch.resolveNodeAtBeat(node(id), 1)

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.pick(tag: String, item: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        // The menu is the last match: its button shows the same text.
        onAllNodesWithText(item).let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
        waitForIdle()
    }

    /** Picks each `tag to item` of the only selected node [id] and expects an unchanged deck. */
    private fun assertPicksChangeNothing(node: NodeSpec, vararg picks: Pair<String, String>, others: List<NodeSpec> = emptyList()) = runComposeUiTest {
        val (store, c) = setup(node, *others.toTypedArray())
        c.pickThisBuild(node.id)
        val before = store.document
        show(c)
        for ((tag, item) in picks) {
            pick(tag, item)
            assertEquals(before, store.document, "Picking $item in $tag changes nothing")
            assertFalse(store.canUndo, "Picking $item in $tag adds no undo step")
        }
    }

    @Test
    fun `loupe menus`() = assertPicksChangeNothing(
        lens("a", mode = "glass"),
        "ciacola-loupe-mode" to "Glass",
        "ciacola-loupe-shape" to "Circle",
        "ciacola-loupe-bitmapSampling" to "Smooth",
    )

    @Test
    fun `the mode of a loupe that stores none`() = assertPicksChangeNothing(lens("a", mode = null), "ciacola-loupe-mode" to "Callout")

    @Test
    fun `zoom menus`() = assertPicksChangeNothing(
        node("a") { copy(zoom = ZoomPayload(target = "s2")) },
        "ciacola-zoom-target" to "Second",
        "ciacola-zoom-beat" to "First build step",
        "ciacola-zoom-background" to "Target slide's",
    )

    @Test
    fun `mark menus`() = assertPicksChangeNothing(
        node("a") { copy(mark = MarkPayload(anchor = "t")) },
        "ciacola-mark-style" to "Highlight",
        "ciacola-mark-shape" to "Marker",
        others = listOf(text("t")),
    )

    @Test
    fun `text style menu`() = assertPicksChangeNothing(text("a"), "ciacola-doc-text-style-dropdown" to "Body")

    @Test
    fun `image fit menu`() = assertPicksChangeNothing(node("a") { copy(image = ImagePayload(src = "a.png")) }, "ciacola-doc-image-fit" to "Contain")

    @Test
    fun `the language of code that stores an alias`() = assertPicksChangeNothing(
        node("a") { copy(code = CodePayload(value = "val x = 1", language = "kt")) },
        "ciacola-doc-code-language" to "Kotlin",
    )

    @Test
    fun `connector menus`() = assertPicksChangeNothing(
        NodeSpec(id = "a", connector = ConnectorPayload(from = "t", to = "u")),
        "ciacola-doc-connector-from-anchor" to "Auto",
        "ciacola-doc-connector-to-anchor" to "Auto",
        "ciacola-doc-connector-style" to "Arrow",
        "ciacola-doc-connector-head-start" to "None",
        others = listOf(text("t"), text("u")),
    )

    @Test
    fun `the text colour a row shows and Clear on a text without one`() = runComposeUiTest {
        val (store, c) = setup(text("a"))
        c.pickThisBuild("a")
        val before = store.document
        show(c)
        for (choice in listOf("token-foreground", "clear")) {
            onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("ciacola-doc-text-color-$choice", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(before, store.document, "$choice changes nothing")
            assertFalse(store.canUndo)
        }
    }

    @Test
    fun `Clear on a text without a fill adds no empty surface`() = runComposeUiTest {
        val (store, c) = setup(text("a"))
        c.pickThisBuild("a")
        val before = store.document
        show(c)
        onNodeWithTag("ciacola-doc-surface-fill-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-surface-fill-clear", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(before, store.document)
        assertFalse(store.canUndo)
    }

    @Test
    fun `the head and cap a line shows without storing them`() {
        val (store, c) = setup(node("a") { copy(shape = ShapePayload(geometry = ShapeGeometry.Line)) })
        c.pickThisBuild("a")
        val before = store.document
        c.setShapeHead(start = true, HeadStyle.None)
        c.setShapeStrokeCap("round")
        assertEquals(before, store.document)
        assertFalse(store.canUndo)

        assertTrue(c.setShapeStrokeCap("butt"))
        assertEquals("butt", store.shown("a").shape?.stroke?.cap, "another cap is still written")
    }

    @Test
    fun `in a mixed selection only the text that differs changes`() = runComposeUiTest {
        val (store, c) = setup(text("a", align = "end"), text("b"))
        c.pickThisBuild("a", "b")
        show(c)
        // `a` shows Right: two steps back is Left.
        val align = onNodeWithTag("ciacola-doc-text-align", useUnmergedTree = true)
        align.requestFocus()
        align.performKeyInput { pressKey(Key.DirectionLeft); pressKey(Key.DirectionLeft); pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals("start", store.shown("a").text?.align)
        assertEquals("end", store.node("a").text?.align, "the base keeps its value")
        assertEquals(emptyList(), store.node("b").builds, "it showed Left already")
    }

    /** A mark that is underlined on the base, with a change on build 1 that sets [style]. */
    private fun markWithChange(style: String) = node("a") {
        val set = JsonMergePatch.nestedPatch(listOf("mark", "style"), JsonPrimitive(style))
        copy(mark = MarkPayload(anchor = "t", style = "underline"), builds = listOf(Build.Change(beat = 1, set = set)))
    }

    @Test
    fun `a change that sets the same value as the base stays`() {
        val (store, c) = setup(markWithChange("underline"), text("t"))
        c.pickThisBuild("a")
        val before = store.document
        c.setMarkField("style", JsonPrimitive("underline"))
        assertEquals(before, store.document)
        assertFalse(store.canUndo)
    }

    @Test
    fun `the value of the base is written on a build that shows another one`() {
        val (store, c) = setup(markWithChange("box"), text("t"))
        c.pickThisBuild("a")
        assertTrue(c.setMarkField("style", JsonPrimitive("underline")))
        assertEquals("underline", store.shown("a").mark?.style)
        assertEquals(1, store.node("a").builds.size, "the change stays, with the new value")
    }

    @Test
    fun `All builds still writes the base and removes the change`() {
        val (store, c) = setup(markWithChange("box"), text("t"))
        c.selectNode("a")
        assertTrue(c.editAllBuilds)
        assertTrue(c.setMarkField("style", JsonPrimitive("box")))
        assertEquals("box", store.node("a").mark?.style)
        assertTrue(store.node("a").builds.none { it is Build.Change && "mark" in it.set })
    }
}
