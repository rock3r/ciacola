package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Each Layers row draws a Jewel icon for its layer's kind, not a hand-drawn glyph or a text character (#201). */
@OptIn(ExperimentalTestApi::class)
class LayersTreeIconsTest {

    private val frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 40.0)

    private fun nodes(): List<NodeSpec> = listOf(
        NodeSpec(id = "text", frame = frame, text = TextPayload(value = RichTextValue.Plain("Title"))),
        NodeSpec(id = "code", frame = frame, code = CodePayload(value = "val x = 1")),
        NodeSpec(id = "rect", frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect)),
        NodeSpec(id = "ellipse", frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Ellipse)),
        NodeSpec(id = "line", frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Line)),
        NodeSpec(id = "image", frame = frame, image = ImagePayload(src = "photo.png")),
        NodeSpec(id = "specimen", frame = frame, specimen = SpecimenPayload(ref = "demo.pulse")),
        NodeSpec(
            id = "group",
            frame = frame,
            stack = ContainerPayload(children = listOf(NodeSpec(id = "child", frame = frame, text = TextPayload(value = RichTextValue.Plain("Child"))))),
        ),
    )

    @Test
    fun `each kind of layer maps to its icon`() {
        val byId = nodes().associate { it.id to layerIcon(it) }
        assertEquals(AllIconsKeys.Nodes.TextArea, byId["text"])
        assertEquals(AllIconsKeys.Nodes.Tag, byId["code"])
        assertEquals(InspectorIcons.LayerRectangle, byId["rect"])
        assertEquals(InspectorIcons.LayerEllipse, byId["ellipse"])
        assertEquals(InspectorIcons.LayerLine, byId["line"])
        assertEquals(AllIconsKeys.FileTypes.Image, byId["image"])
        assertEquals(AllIconsKeys.FileTypes.UiForm, byId["specimen"])
        assertEquals(AllIconsKeys.Debugger.RestoreLayout, byId["group"])
        assertEquals(8, byId.values.toSet().size, "every kind has its own icon")
    }

    @Test
    fun `every row draws an icon with no text, and the row's name says the kind`() {
        for (isDark in listOf(true, false)) {
            runComposeUiTest {
                val doc = DeckDocument(id = "d", title = "d", slides = listOf(SlideSpec(id = "s1", nodes = nodes())))
                val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
                val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
                setKeymapContent {
                    CiacolaJewelTheme(isDark = isDark) {
                        Box(Modifier.size(320.dp, 600.dp)) { DocumentLayersTree(controller = controller) }
                    }
                }
                waitForIdle()
                for (id in listOf("text", "code", "rect", "ellipse", "line", "image", "specimen", "group")) {
                    onNodeWithTag("ciacola-doc-node-icon-$id", useUnmergedTree = true).assertIsDisplayed()
                    val icon = onNodeWithTag("ciacola-doc-node-icon-$id", useUnmergedTree = true).fetchSemanticsNode()
                    assertNull(icon.textUnder(), "the $id row's icon draws no text")
                    // The icon is decorative: the row already says the kind.
                    assertNull(icon.config.getOrNull(SemanticsProperties.ContentDescription), "the $id icon has no name of its own")
                    val row = onNodeWithTag("ciacola-doc-node-item-$id", useUnmergedTree = true).fetchSemanticsNode()
                    val name = row.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()
                    assertTrue(name.contains(", "), "the $id row's name says its name and kind: '$name'")
                }
            }
        }
    }

    private fun SemanticsNode.textUnder(): String? {
        val own = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        return own ?: children.firstNotNullOfOrNull { it.textUnder() }
    }
}
