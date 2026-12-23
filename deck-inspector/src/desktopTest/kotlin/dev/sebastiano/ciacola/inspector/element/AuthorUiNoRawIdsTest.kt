package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HistoryActionNames
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.ManualDelayRemapNotice
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.namesForQuotedNodeIds
import dev.sebastiano.ciacola.inspector.lint.plainLintSentence
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Authors never see an internal id: undo names, the fragment delay notices and the Issues panel
 * name elements and fields in words (#180).
 */
class AuthorUiNoRawIdsTest {

    private val speedParam = ParamSpec.FloatParam(name = "flowSpeed", label = "Flow speed", defaultValue = 1f, range = 0f..4f)
    private val specimens = DeckSpecimenRegistry(
        listOf(SpecimenDeclaration(id = "shaders.flow", label = "Flow", params = listOf(speedParam), tracks = emptyList(), loops = emptyList(), content = {})),
    )

    private fun controller(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "ids",
            slides = listOf(
                SlideSpec(
                    id = "s1-intro",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "n-18-glass",
                            loupe = LoupePayload(
                                target = "n-17-title",
                                mode = "glass",
                                maxZoom = 4.0,
                                children = listOf(NodeSpec(id = "n-17-title", text = TextPayload(value = RichTextValue.Plain("Hello stage")))),
                            ),
                        ),
                        NodeSpec(id = "n-19-flow", frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 100.0), specimen = SpecimenPayload(ref = "shaders.flow")),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store, specimens = specimens)
        c.selectLocation("s1-intro", 0)
        return store to c
    }

    private fun assertNoRawId(text: String?) {
        val shown = HistoryActionNames.undoTitle(text)
        for (raw in listOf("n-17", "n-18", "n-19", "s1-intro", "loupe.", "specimen.", "flowSpeed", "maxZoom")) {
            assertFalse(raw in shown, "“$shown” shows the raw key $raw")
        }
    }

    @Test
    fun `loupe and specimen edits name the field in words in Edit Undo`() {
        val (store, c) = controller()
        c.selectNode("n-18-glass")
        assertTrue(c.setLoupeField("maxZoom", JsonPrimitive(3.0)))
        assertEquals("Undo Edit loupe max zoom", HistoryActionNames.undoTitle(store.undoLabel))
        assertTrue(c.resetLoupeField("maxZoom"))
        assertNoRawId(store.undoLabel)

        c.selectNode("n-19-flow")
        assertTrue(c.setSpecimenParamRaw("flowSpeed", JsonPrimitive(2.0)))
        assertEquals("Undo Edit flow speed", HistoryActionNames.undoTitle(store.undoLabel))
        assertTrue(c.setSpecimenParamRaw("flowSpeed", JsonPrimitive(3.0), allBeats = true))
        assertNoRawId(store.undoLabel)
        assertTrue(c.resetSpecimenParam("flowSpeed"))
        assertNoRawId(store.undoLabel)
    }

    @Test
    fun `chart and text edits store a label in words`() {
        val (store, c) = controller()
        val chart = ChartPayload(categories = listOf("A"), series = listOf(ChartSeries("s", listOf(1.0))))
        val text = TextPayload(value = RichTextValue.Plain("Hello"))
        store.edit("Add") { doc ->
            doc.copy(slides = doc.slides.map { it.copy(nodes = it.nodes + NodeSpec(id = "chart", chart = chart) + NodeSpec(id = "text", text = text)) })
        }
        c.selectNode("chart")
        assertTrue(c.setChartType(ChartType.Line))
        assertEquals("Edit chart type", store.undoLabel)

        c.selectNode("text")
        assertTrue(c.setTextFont("Inter", declare = listOf(DeckFontDeclaration(family = "Inter"))))
        assertEquals("Edit text font", store.undoLabel)
    }

    @Test
    fun `undo names use the element name, or a plain word when it is not on the slide`() {
        val (_, c) = controller()
        assertEquals("Hello stage", c.displayNameOf("n-17-title"))
        assertEquals("element", c.displayNameOf("gone-42"), "A missing element is never named by its id")
    }

    @Test
    fun `dropped fragment delays name the words, never the fragment key`() {
        val notices = listOf(
            ManualDelayRemapNotice(oldAddress = "shader#0", reason = "x"),
            ManualDelayRemapNotice(oldAddress = "shader#1", reason = "x"),
            ManualDelayRemapNotice(oldAddress = "-pure#0", reason = "x"),
        )
        assertEquals(listOf("“shader”", "“shader” (2nd)", "“pure” (leaving)"), notices.map { it.fragmentName })
        val toast = remapToastText(notices)
        assertFalse('#' in toast, toast)
        assertEquals("Removed the manual delay of “shader”.", remapToastText(notices.take(1)))
    }

    @Test
    fun `issues name elements quoted by id in a lint detail`() {
        val (store, _) = controller()
        val doc = store.document
        assertEquals(
            "Glass loupe “Hello stage” zooms up to 4×",
            namesForQuotedNodeIds("Glass loupe 'n-17-title' zooms up to 4×", doc, "s1-intro"),
        )
        assertEquals("Unknown 'value' stays", namesForQuotedNodeIds("Unknown 'value' stays", doc, "s1-intro"))
        val issue = DocumentLintIssue(
            id = "connector:x",
            code = "CONNECTOR_UNKNOWN_NAME",
            severity = LintSeverity.Warning,
            source = DocumentLintSource.StaticValidation,
            slideIndex = 0,
            slideId = "s1-intro",
            nodeId = "n-17-title",
            title = "Unknown connector side",
            detail = "Connector 'n-17-title' has side \"up\", which the renderer does not know.",
        )
        val sentence = plainLintSentence(issue, doc)
        assertFalse("n-17" in sentence, sentence)
        assertTrue("“Hello stage”" in sentence, sentence)
    }
}
