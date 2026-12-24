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
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Editing the scale with All builds on: an element that grows on a later build still grows. */
@OptIn(ExperimentalTestApi::class)
class ScaleOnAllBuildsTest {

    /** One shape with [base], and a change to each of [onBuild1] on build 1, parked on build 1 with All builds on. */
    private fun setup(base: ScaleValue?, vararg onBuild1: JsonElement): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val node = NodeSpec(
            id = "a",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
            scale = base,
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = onBuild1.map { Build.Change(beat = 1, set = buildJsonObject { put("scale", it) }) },
        )
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
        val store = DeckDocumentStore(DeckDocument(id = "scale", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 1)
        controller.selectNode("a")
        controller.editAllBuilds = true
        return store to controller
    }

    private fun DeckDocumentStore.scaleAt(beat: Int) =
        JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.single(), beat).scale

    private fun xy(x: Double, y: Double) = buildJsonObject { put("x", x); put("y", y) }

    @Test
    fun `Scale X and Y separately keeps the scale of each build`() = runComposeUiTest {
        val (store, c) = setup(base = null, JsonPrimitive(2.0))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-scale-non-uniform", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(ScaleValue.NonUniform(1.0, 1.0), store.scaleAt(0))
        assertEquals(ScaleValue.NonUniform(2.0, 2.0), store.scaleAt(1))
        store.undo()
        assertEquals(null, store.scaleAt(0), "one undo step")
        assertEquals(ScaleValue.Uniform(2.0), store.scaleAt(1))
    }

    @Test
    fun `back to one scale keeps the scale of each build`() {
        val (store, c) = setup(base = ScaleValue.NonUniform(1.0, 1.5), xy(2.0, 3.0))
        assertTrue(c.setScaleMode(listOf("a"), separate = false))
        assertEquals(ScaleValue.Uniform(1.0), store.scaleAt(0))
        assertEquals(ScaleValue.Uniform(2.0), store.scaleAt(1))
    }

    @Test
    fun `back to one scale works when a build sets only one axis`() {
        for (allBuilds in listOf(true, false)) {
            val (store, c) = setup(base = ScaleValue.NonUniform(1.0, 1.0), buildJsonObject { put("x", 2.0) })
            if (!allBuilds) {
                c.selectLocation("s1", 0)
                c.editAllBuilds = false
            }
            assertTrue(c.setScaleMode(listOf("a"), separate = false))
            assertEquals(ScaleValue.Uniform(1.0), store.scaleAt(0))
            assertEquals(if (allBuilds) ScaleValue.Uniform(2.0) else ScaleValue.NonUniform(2.0, 1.0), store.scaleAt(1), "all builds: $allBuilds")
        }
    }

    @Test
    fun `the horizontal scale keeps the vertical scale of each build`() {
        val (store, c) = setup(base = ScaleValue.NonUniform(1.0, 1.0), xy(2.0, 3.0))
        GridPropertyEditor(c, NonUniformScaleXProperty, c.editTargets()).commit(150.0)
        assertEquals(ScaleValue.NonUniform(1.5, 1.0), store.scaleAt(0))
        assertEquals(ScaleValue.NonUniform(1.5, 3.0), store.scaleAt(1))
    }

    @Test
    fun `the same scale on every build leaves no change behind`() {
        val (store, c) = setup(base = ScaleValue.NonUniform(1.0, 3.0), xy(2.0, 3.0))
        GridPropertyEditor(c, NonUniformScaleXProperty, c.editTargets()).commit(150.0)
        assertEquals(ScaleValue.NonUniform(1.5, 3.0), store.scaleAt(0))
        assertEquals(emptyList(), store.document.slides.single().nodes.single().builds)
    }

    @Test
    fun `two changes on one build both get the new horizontal scale`() {
        val (store, c) = setup(base = ScaleValue.NonUniform(1.0, 1.0), xy(2.0, 2.0), xy(3.0, 3.0))
        GridPropertyEditor(c, NonUniformScaleXProperty, c.editTargets()).commit(150.0)
        val node = store.document.slides.single().nodes.single()
        assertEquals(ScaleValue.NonUniform(1.5, 1.0), store.scaleAt(0))
        assertEquals(ScaleValue.NonUniform(1.5, 2.0), JsonMergePatch.resolveNodeAfterBuild(node, 0).scale)
        assertEquals(ScaleValue.NonUniform(1.5, 3.0), JsonMergePatch.resolveNodeAfterBuild(node, 1).scale)
    }
}
