package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.effects.connectorHeadsOf
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Connector section: ends, anchors, style, stroke, heads and gap (#154). */
@OptIn(ExperimentalTestApi::class)
class ConnectorSectionTest {

    private fun setup(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val box = { id: String, x: Double -> NodeSpec(id = id, name = "Box $id", frame = FrameSpec(x = x, y = 100.0, w = 200.0, h = 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"))) }
        val doc = DeckDocument(
            id = "connector-doc",
            title = "Connectors",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        box("a", 100.0),
                        box("b", 600.0),
                        NodeSpec(id = "label", frame = FrameSpec(x = 100.0, y = 400.0, w = 300.0, h = 80.0), text = TextPayload(value = RichTextValue.Plain("Label"))),
                        NodeSpec(
                            id = "link",
                            connector = ConnectorPayload(
                                from = "a",
                                to = "b",
                                fromAnchor = "topCenter",
                                toAnchor = "diagonal",
                                stroke = StrokeSpec(color = "accent", width = 4.0),
                                heads = LineHeads(end = HeadStyle.Filled),
                            ),
                        ),
                        NodeSpec(id = "link2", connector = ConnectorPayload(from = "b", to = "label")),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("link")
        return store to controller
    }

    private fun DeckDocumentStore.connector(id: String) = document.slides.single().nodes.first { it.id == id }.connector!!

    private fun ComposeUiTest.show(c: DocumentElementInspectorController, height: Dp = 2400.dp) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, height)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    @Test
    fun anEndPointsAtAnotherElementOfThisConnectorOnly() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        onNodeWithTag("ciacola-doc-inspector-connector-section").assertExists()
        pick("ciacola-doc-connector-to", "Label")
        assertEquals("label", store.connector("link").to)
        assertEquals("label", store.connector("link2").to, "the other connector keeps its own end")
        assertEquals("b", store.connector("link2").from)

        // With two connectors selected the ends would be ambiguous: they lock.
        runOnIdle { c.selectNodes(setOf("link", "link2"), primaryId = "link") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-connector-single-notice", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-connector-from", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun anEndLeavesOutTheElementAtTheOtherEnd() = runComposeUiTest {
        val (_, c) = setup()
        show(c)
        val names = listOf("Box a", "Box b", "Label")
        assertEquals(listOf("Box a", "Label"), itemsOf("ciacola-doc-connector-from", names))
        assertEquals(listOf("Box b", "Label"), itemsOf("ciacola-doc-connector-to", names))
    }

    @Test
    fun theEndPickersNameElementsAsLayersDoesOnThisBuild() = runComposeUiTest {
        val later = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("value", "Later words") } })
        val nodes = listOf(
            NodeSpec(id = "words", frame = FrameSpec(x = 100.0, y = 400.0, w = 300.0, h = 80.0), text = TextPayload(value = RichTextValue.Plain("First words")), builds = listOf(later)),
            NodeSpec(id = "demo", frame = FrameSpec(x = 600.0, y = 100.0, w = 200.0, h = 100.0), specimen = SpecimenPayload(ref = "demo.interop")),
            NodeSpec(id = "link", connector = ConnectorPayload(from = "words", to = "demo")),
        )
        val doc = DeckDocument(id = "connector-names", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)))
        val declaration = SpecimenDeclaration(id = "demo.interop", label = "Swing + Compose", params = emptyList(), tracks = emptyList(), loops = emptyList(), content = {})
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded), specimens = DeckSpecimenRegistry(listOf(declaration)))
        c.selectLocation("s1", 1)
        c.selectNode("link")
        show(c)
        assertPickerShows("ciacola-doc-connector-from", "Later words")
        assertPickerShows("ciacola-doc-connector-to", "Swing + Compose")
        assertEquals(listOf("Later words"), itemsOf("ciacola-doc-connector-from", listOf("First words", "Later words")))
    }

    @Test
    fun aConnectorFromAnElementToItselfStillShowsBothEndsAndCanBeChanged() = runComposeUiTest {
        val (store, c) = setup()
        c.setConnectorField(listOf("to"), JsonPrimitive("label"), "Edit connector end", nodeId = "link")
        c.setConnectorField(listOf("from"), JsonPrimitive("label"), "Edit connector end", nodeId = "link")
        show(c)
        assertPickerShows("ciacola-doc-connector-from", "Label")
        assertPickerShows("ciacola-doc-connector-to", "Label")
        pick("ciacola-doc-connector-from", "Box a")
        assertEquals("a" to "label", store.connector("link").let { it.from to it.to })
    }

    @Test
    fun anchorsAndStyleWriteWhatTheRendererReads() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        // `topCenter` is DECK-SCHEMA's name for the top side: recognised, no note (#321).
        onNodeWithTag("ciacola-doc-connector-from-anchor").assertTextContains("Top")
        onNodeWithTag("ciacola-doc-connector-from-anchor-note", useUnmergedTree = true).assertDoesNotExist()
        // `diagonal` is not a side at all, so it reads as Auto and the picker says so.
        onNodeWithTag("ciacola-doc-connector-to-anchor").assertTextContains("diagonal · Auto")
        onNodeWithTag("ciacola-doc-connector-to-anchor-note", useUnmergedTree = true).assertTextContains("Studio draws it as Auto", substring = true)
        pick("ciacola-doc-connector-from-anchor", "Top")
        assertEquals("top", store.connector("link").fromAnchor)
        pick("ciacola-doc-connector-style", "Orthogonal")
        assertEquals("orthogonal", store.connector("link").style)
    }

    /** Selects both connectors and the text, after [differ] made the second connector different. */
    private fun ComposeUiTest.showBoth(differ: DocumentElementInspectorController.() -> Unit = {}): DeckDocumentStore {
        val (store, c) = setup()
        c.differ()
        c.selectNodes(setOf("link", "link2", "label"), primaryId = "link")
        show(c, height = 700.dp) // Within the test window, so every row can be scrolled into reach.
        return store
    }

    /** [tag] shows `Mixed`, and picking [item] gives both connectors [picked] in one undo step. */
    private fun <T> ComposeUiTest.assertMixedThenPick(store: DeckDocumentStore, tag: String, item: String, picked: T, read: (ConnectorPayload) -> T) {
        fun shown() = listOf("link", "link2").map { read(store.connector(it)) }
        val before = shown()
        val label = store.document.slides.single().nodes.first { it.id == "label" }
        assertPickerShows(tag, "Mixed")
        onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
        pick(tag, item)
        assertEquals(listOf(picked, picked), shown())
        assertEquals(label, store.document.slides.single().nodes.first { it.id == "label" }, "the text is no connector")
        runOnIdle { store.undo() }
        assertEquals(before, shown(), "one undo step")
    }

    @Test
    fun differentFromSidesShowMixedAndAPickReachesBoth() = runComposeUiTest {
        assertMixedThenPick(showBoth(), "ciacola-doc-connector-from-anchor", "Bottom", "bottom") { it.fromAnchor }
    }

    @Test
    fun differentToSidesShowMixedAndAPickReachesBoth() = runComposeUiTest {
        assertMixedThenPick(showBoth(), "ciacola-doc-connector-to-anchor", "Bottom", "bottom") { it.toAnchor }
    }

    @Test
    fun differentStylesShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = showBoth { setConnectorField(listOf("style"), JsonPrimitive("line"), "Edit connector style", nodeId = "link2") }
        assertMixedThenPick(store, "ciacola-doc-connector-style", "Orthogonal", "orthogonal") { it.style }
    }

    @Test
    fun differentStartHeadsShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = showBoth { setConnectorHead(start = true, HeadStyle.Filled, nodeEditTarget(listOf("link2"))) }
        assertMixedThenPick(store, "ciacola-doc-connector-head-start", "Open", HeadStyle.Open) { connectorHeadsOf(it).start }
    }

    @Test
    fun differentEndHeadsShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = showBoth { setConnectorHead(start = false, HeadStyle.None, nodeEditTarget(listOf("link2"))) }
        assertMixedThenPick(store, "ciacola-doc-connector-head-end", "Open", HeadStyle.Open) { connectorHeadsOf(it).end }
    }

    @Test
    fun differentStrokesShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = showBoth { setConnectorStrokeColor("#FF0000", nodeEditTarget(listOf("link2"))) }
        onNodeWithTag("ciacola-doc-connector-stroke-value-name", useUnmergedTree = true).assertTextEquals("Mixed")
        press(onNodeWithTag("ciacola-doc-connector-stroke-token-dropdown", useUnmergedTree = true))
        press(onNodeWithTag("ciacola-doc-connector-stroke-token-foreground", useUnmergedTree = true))
        assertEquals(listOf("foreground", "foreground"), listOf("link", "link2").map { store.connector(it).stroke?.color })
        runOnIdle { store.undo() }
        assertEquals(listOf("accent", "#FF0000"), listOf("link", "link2").map { store.connector(it).stroke?.color }, "one undo step")
    }

    private fun ComposeUiTest.pickForeground() {
        press(onNodeWithTag("ciacola-doc-connector-stroke-token-dropdown", useUnmergedTree = true))
        press(onNodeWithTag("ciacola-doc-connector-stroke-token-foreground", useUnmergedTree = true))
    }

    @Test
    fun aColourOnTheDefaultLineKeepsItsWidth() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNodes(setOf("link", "link2"), primaryId = "link")
        show(c)
        // Only "link" stores a stroke, but both draw the accent colour.
        onNodeWithTag("ciacola-doc-connector-stroke-value-name", useUnmergedTree = true).assertTextEquals("Accent")
        pickForeground()
        val foreground = StrokeSpec(color = "foreground", width = 4.0)
        assertEquals(listOf(foreground, foreground), listOf("link", "link2").map { store.connector(it).stroke })
        runOnIdle { store.undo() }
        assertEquals(listOf(StrokeSpec(color = "accent", width = 4.0), null), listOf("link", "link2").map { store.connector(it).stroke }, "one undo step")
    }

    @Test
    fun aColourDragOnTheDefaultLineKeepsItsWidthInOneUndoStep() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNode("link2")
        show(c, height = 1400.dp)
        press(onNodeWithTag("ciacola-doc-connector-stroke-token-dropdown", useUnmergedTree = true))
        val canvas = onNodeWithTag("ciacola-doc-connector-stroke-sv-canvas", useUnmergedTree = true)
        canvas.performMouseInput {
            moveTo(center)
            press()
        }
        waitForIdle()
        for ((x, y) in listOf(1.2f to -0.2f, 1.2f to 1.2f)) {
            canvas.performMouseInput { moveTo(Offset(width * x, height * y)) }
            waitForIdle()
            assertEquals(4.0, store.connector("link2").stroke?.width)
        }
        canvas.performMouseInput { release() }
        waitForIdle()
        assertEquals(StrokeSpec(color = "#000000", width = 4.0), store.connector("link2").stroke)
        runOnIdle { store.undo() }
        assertEquals(null, store.connector("link2").stroke, "one undo step")
    }

    @Test
    fun aColourForThisBuildKeepsTheWidthAndTheOtherBuild() = runComposeUiTest {
        val (store, c) = buildsSetup()
        c.editAllBuilds = false
        show(c)
        pickForeground()
        assertEquals(null, store.connector("link2").stroke)
        assertEquals(StrokeSpec(color = "foreground", width = 4.0), store.connector("link2", 1).stroke)
    }

    @Test
    fun aColourForAllBuildsKeepsTheWidthOfEachBuild() = runComposeUiTest {
        val (store, c) = buildsSetup()
        c.editAllBuilds = false
        c.setConnectorStrokeColor("#FF0000", c.nodeEditTarget(listOf("link2")))
        c.setConnectorWidths("Edit connector width", mapOf("link2" to 9.0))
        c.editAllBuilds = true
        show(c)
        pickForeground()
        assertEquals(StrokeSpec(color = "foreground", width = 4.0), store.connector("link2").stroke)
        assertEquals(StrokeSpec(color = "foreground", width = 9.0), store.connector("link2", 1).stroke)
    }

    @Test
    fun aColourOnTheFirstBuildLeavesTheStrokeOfALaterBuild() = runComposeUiTest {
        val (store, c) = buildsSetup()
        c.editAllBuilds = false
        // A deck can store a colour alone, which draws 1 px wide.
        c.setConnectorField(listOf("stroke", "color"), JsonPrimitive("#FF0000"), "Edit connector stroke")
        c.selectLocation("s1", 0)
        c.selectNode("link2")
        show(c)
        pickForeground()
        assertEquals(StrokeSpec(color = "foreground", width = 4.0), store.connector("link2").stroke)
        assertEquals(StrokeSpec(color = "#FF0000", width = 1.0), store.connector("link2", 1).stroke, "the later build looks the same")
    }

    @Test
    fun theWidthShowsWhenOnlyALaterConnectorHasAStrokeAndGivesTheOtherNone() = runComposeUiTest {
        val (store, c) = setup()
        val withoutStroke = store.connector("link2")
        c.selectNodes(setOf("link", "link2"), primaryId = "link2")
        show(c)
        val width = onNodeWithTag("ciacola-scrub-input-ciacola-doc-connector-width", useUnmergedTree = true)
        width.assertTextEquals("4")
        width.performClick()
        width.performTextReplacement("8")
        width.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(8.0, store.connector("link").stroke?.width)
        assertEquals(withoutStroke, store.connector("link2"), "a width gives no stroke to a connector without one")
    }

    @Test
    fun headsAndGapEditTheLine() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        pick("ciacola-doc-connector-head-start", "Open")
        assertEquals(LineHeads(start = HeadStyle.Open, end = HeadStyle.Filled), store.connector("link").heads)
        val gap = onNodeWithTag("ciacola-scrub-input-ciacola-doc-connector-gap", useUnmergedTree = true)
        gap.performClick()
        gap.performTextReplacement("24")
        gap.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(24.0, store.connector("link").gap)
    }

    @Test
    fun aHeadKeepsTheDefaultHeadAtTheOtherEnd() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNode("link2")
        show(c)
        // This connector names no heads. The slide draws the default of its style: a filled arrow at the end.
        onNodeWithTag("ciacola-doc-connector-head-start").assertTextContains("None")
        onNodeWithTag("ciacola-doc-connector-head-end").assertTextContains("Filled")
        pick("ciacola-doc-connector-head-start", "Open")
        assertEquals(LineHeads(start = HeadStyle.Open, end = HeadStyle.Filled), store.connector("link2").heads)
        runOnIdle { store.undo() }
        assertEquals(null, store.connector("link2").heads, "one undo step")
    }

    @Test
    fun theDefaultHeadCanBeRemovedOnOneBuild() = runComposeUiTest {
        val (store, c) = buildsSetup()
        c.editAllBuilds = false
        show(c)
        pick("ciacola-doc-connector-head-end", "None")
        val link = store.connector("link2", 1)
        assertEquals(LineHeads(), link.heads)
        assertEquals(null, store.connector("link2").heads, "the base keeps the default arrow")
    }

    @Test
    fun aHeadForAllBuildsFollowsTheStyleOfEachBuild() = runComposeUiTest {
        val (store, c) = buildsSetup()
        c.editAllBuilds = false
        c.setConnectorField(listOf("style"), JsonPrimitive("line"), "Edit connector style")
        c.editAllBuilds = true
        show(c)
        pick("ciacola-doc-connector-head-start", "Open")
        assertEquals(LineHeads(start = HeadStyle.Open, end = HeadStyle.Filled), store.connector("link2").heads, "an arrow keeps its end head")
        assertEquals(LineHeads(start = HeadStyle.Open), store.connector("link2", 1).heads, "a line gets no end head")
    }

    @Test
    fun aHeadOnTheFirstBuildAddsNoArrowToALaterLine() = runComposeUiTest {
        val (store, c) = buildsSetup()
        c.editAllBuilds = false
        c.setConnectorField(listOf("style"), JsonPrimitive("line"), "Edit connector style")
        c.selectLocation("s1", 0)
        c.selectNode("link2")
        show(c)
        pick("ciacola-doc-connector-head-start", "Open")
        assertEquals(LineHeads(start = HeadStyle.Open, end = HeadStyle.Filled), store.connector("link2").heads)
        assertEquals(LineHeads(start = HeadStyle.Open), store.connector("link2", 1).heads, "the line takes the new start head only")
    }

    /** The same slide with two builds, on the second one, with the connector that names no heads selected. */
    private fun buildsSetup(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val nodes = setup().first.document.slides.single().nodes
        val doc = DeckDocument(id = "connector-heads", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNode("link2")
        return store to c
    }

    private fun DeckDocumentStore.connector(id: String, beat: Int) =
        JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.first { it.id == id }, beat).connector!!

    @Test
    fun aConnectorHasNoLayoutBecauseItsEndsPlaceIt() = runComposeUiTest {
        val (_, c) = setup()
        show(c)
        // Its X/Y/W/H would be its container's: editing them would move another element.
        onNodeWithTag("ciacola-doc-inspector-frame-section").assertDoesNotExist()
        onNodeWithTag("ciacola-doc-connector-position-note", useUnmergedTree = true).assertExists()

        // With a box selected too, Layout is back for the box.
        runOnIdle { c.selectNodes(setOf("link", "a"), primaryId = "a") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-inspector-frame-section").assertExists()
    }

    @Test
    fun aWidthForAllBuildsSkipsTheBuildsWithoutAStroke() = runComposeUiTest {
        val nodes = setup().first.document.slides.single().nodes
        val doc = DeckDocument(id = "connector-builds", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNode("link2")
        // Only build 1 gives this connector a stroke of its own.
        c.editAllBuilds = false
        c.setConnectorField(listOf("stroke", "color"), JsonPrimitive("#FF0000"), "Edit connector stroke")
        c.editAllBuilds = true
        show(c)
        val width = onNodeWithTag("ciacola-scrub-input-ciacola-doc-connector-width", useUnmergedTree = true)
        width.performClick()
        width.performTextReplacement("9")
        width.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        val link = store.document.slides.single().nodes.first { it.id == "link2" }
        assertEquals(StrokeSpec(color = "#FF0000", width = 9.0), JsonMergePatch.resolveNodeAtBeat(link, 1).connector?.stroke)
        assertEquals(null, link.connector?.stroke, "the base keeps the default line")
    }
}
