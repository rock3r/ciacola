package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `Go to Build N` leads to a build step that shows the layer, also inside a container with builds. */
@OptIn(ExperimentalTestApi::class)
class LayersFirstBeatInContainersTest {

    private fun text(id: String, vararg builds: Build) =
        NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(id)), builds = builds.toList())

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve")

    private fun group(vararg children: NodeSpec, builds: List<Build>) =
        NodeSpec(id = "grp", stack = ContainerPayload(children = children.toList()), builds = builds)

    private fun states(rows: List<LayerRow>, beat: Int) = buildLayerBeatStates(rows, beat, DeckSpecimenRegistry())

    @Test
    fun `a layer in a group that builds in later goes to the build of the group`() {
        val rows = buildLayerRows(listOf(group(text("child"), builds = listOf(enter(2)))), collapsed = emptySet())

        assertEquals(2, rows.first { it.node.id == "child" }.firstBeat)
        for (beat in 0..1) {
            val child = states(rows, beat).getValue("child")
            assertFalse(child.presentOnBeat, "hidden with its group on step $beat")
            assertTrue(child.offersGoToBuild, "step $beat offers the step that shows it")
        }
        assertTrue(states(rows, 2).getValue("child").presentOnBeat)
    }

    @Test
    fun `the later of the two builds counts, whichever has it`() {
        val laterChild = buildLayerRows(listOf(group(text("child", enter(3)), builds = listOf(enter(1)))), collapsed = emptySet())
        assertEquals(3, laterChild.first { it.node.id == "child" }.firstBeat)
        val laterGroup = buildLayerRows(listOf(group(text("child", enter(1)), builds = listOf(enter(3)))), collapsed = emptySet())
        assertEquals(3, laterGroup.first { it.node.id == "child" }.firstBeat)
    }

    @Test
    fun `a loupe that builds in later does not hide the layers inside it`() {
        val loupe = NodeSpec(
            id = "loupe",
            loupe = LoupePayload(children = listOf(text("child")), target = "child"),
            builds = listOf(enter(2)),
        )
        val rows = buildLayerRows(listOf(loupe), collapsed = emptySet())

        val onBase = states(rows, 0)
        assertFalse(onBase.getValue("loupe").presentOnBeat, "its lens is not there yet")
        assertTrue(onBase.getValue("child").presentOnBeat, "the stage draws the child without the lens")
        assertEquals(0, rows.first { it.node.id == "child" }.firstBeat)
    }

    @Test
    fun `the not-present notice goes to the build that shows the group and the layer`() = runComposeUiTest {
        val nodes = listOf(group(text("child", enter(1)), builds = listOf(enter(2))))
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = nodes)
        val store = DeckDocumentStore(DeckDocument(id = "d", title = "d", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val navigated = mutableListOf<Int>()
        val controller = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("child")
            onNavigateToBeat = { navigated += it }
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 900.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-doc-go-to-build", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(listOf(2), navigated)
    }
}
