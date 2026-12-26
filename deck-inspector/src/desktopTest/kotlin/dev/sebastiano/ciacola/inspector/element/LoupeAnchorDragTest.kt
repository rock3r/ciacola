package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Dragging the anchor handle of a loupe on the stage: each step keeps its own anchor, moved by the drag. */
@OptIn(ExperimentalTestApi::class)
class LoupeAnchorDragTest {

    /** What the lens magnifies. Its centre is at (600, 300). */
    private val box = NodeSpec(
        id = "box",
        frame = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
    )

    private fun lens(anchor: Vec2?, vararg builds: Build) = NodeSpec(
        id = "lens",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0),
        loupe = LoupePayload(target = "box", mode = LoupeModes.GLASS, anchor = anchor, children = listOf(box)),
        builds = builds.toList(),
    )

    private fun change(beat: Int, loupe: String) =
        Build.Change(beat = beat, set = Json.parseToJsonElement("""{"loupe":$loupe}""").jsonObject)

    private fun ComposeUiTest.mount(lens: NodeSpec, beat: Int, allBuilds: Boolean = true, registry: StageInspectionRegistry? = null): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "loupe-anchor-drag",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = listOf(lens))),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", beat)
            selectNode("lens")
            editAllBuilds = allBuilds
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
        return c
    }

    /** Drags the handle right and down in many small moves. The button stays down. */
    private fun ComposeUiTest.pullHandle() {
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val start = onNodeWithTag("ciacola-loupe-anchor-handle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center -
            overlay.fetchSemanticsNode().boundsInRoot.topLeft
        overlay.performMouseInput {
            moveTo(start)
            press()
            for (i in 1..9) moveTo(start + Offset(i * 7f, i * 4f))
        }
        waitForIdle()
    }

    private fun ComposeUiTest.letGo() {
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
    }

    private fun DocumentElementInspectorController.lens() = store.document.slides.single().nodes.single { it.id == "lens" }

    private fun DocumentElementInspectorController.anchor(beat: Int): Vec2? =
        JsonMergePatch.resolveNodeAtBeat(lens(), beat).loupe?.anchor

    private operator fun Vec2.minus(other: Vec2) = Vec2(x - other.x, y - other.y)

    private operator fun Vec2.plus(other: Vec2) = Vec2(x + other.x, y + other.y)

    @Test
    fun `on all builds each step keeps its own anchor moved by the drag`() = runComposeUiTest {
        val first = Vec2(600.25, 300.0)
        val second = Vec2(700.0, 450.5)
        val c = mount(lens(first, change(1, """{"anchor":{"x":700,"y":450.5}}""")), beat = 1)
        val initial = c.store.document
        pullHandle()
        letGo()
        val dragged = assertNotNull(c.anchor(1))
        assertNotEquals(second, dragged)
        assertEquals(Vec2(dragged.x.roundToInt().toDouble(), dragged.y.roundToInt().toDouble()), dragged, "the dragged anchor is in whole units")
        assertEquals(second - first, dragged - assertNotNull(c.anchor(0)), "the steps stay as far apart as they were")
        c.store.undo()
        assertEquals(initial, c.store.document)
        assertFalse(c.store.canUndo, "one drag is one undo step")
    }

    @Test
    fun `a step without an anchor keeps following its target`() = runComposeUiTest {
        val c = mount(lens(null, change(1, """{"anchor":{"x":700,"y":450}}""")), beat = 1)
        pullHandle()
        letGo()
        assertNotEquals(Vec2(700.0, 450.0), c.anchor(1))
        assertNull(c.anchor(0))
    }

    @Test
    fun `only the edited step gets an anchor when it has none`() = runComposeUiTest {
        val first = Vec2(500.0, 500.0)
        val c = mount(lens(first, change(1, """{"anchor":null}"""), change(2, """{"zoom":2.0}""")), beat = 1)
        pullHandle()
        letGo()
        val dragged = assertNotNull(c.anchor(1))
        val moved = dragged - Vec2(600.0, 300.0)
        assertNotEquals(Vec2(0.0, 0.0), moved)
        assertEquals(first + moved, c.anchor(0))
        assertNull(c.anchor(2), "the next change still follows the target")
        assertEquals(2.0, JsonMergePatch.resolveNodeAtBeat(c.lens(), 2).loupe?.zoom)
    }

    @Test
    fun `the handle is at the centre of the lens when the target fills only a part of its frame`() = runComposeUiTest {
        // As for a code card that is as wide as its code: the lens stays at the centre of the whole frame.
        val registry = StageInspectionRegistry()
        registry.record(
            StageNodeSnapshot(elementId = "box", kind = "node", label = "box", sceneIndex = 0, beatIndex = 0, stageBounds = Rect(400f, 200f, 800f, 400f)),
            contentSizeProvider = { Size(200f, 200f) },
        )
        mount(lens(null), beat = 0, registry = registry)
        val handle = onNodeWithTag("ciacola-loupe-anchor-handle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center -
            onNodeWithTag("ciacola-doc-stage-direct-edit").fetchSemanticsNode().boundsInRoot.topLeft
        assertEquals(600f, handle.x / (density.density * 0.5f), 2f)
        assertEquals(300f, handle.y / (density.density * 0.5f), 2f)
    }

    @Test
    fun `two changes on the edited step keep their distance`() {
        val first = change(1, """{"anchor":{"x":100,"y":400}}""")
        val second = change(1, """{"anchor":{"x":100,"y":600}}""")
        val doc = DeckDocument(
            id = "two-changes",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(lens(Vec2(100.0, 200.0), first, second)))),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 1)
            selectNode("lens")
            editAllBuilds = true
        }
        c.moveLoupeAnchor(from = Vec2(100.0, 600.0), to = Vec2(150.0, 610.0))
        assertEquals(Vec2(150.0, 210.0), c.anchor(0))
        val anchors = c.lens().builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(c.lens(), it).loupe?.anchor }
        assertEquals(listOf<Vec2?>(Vec2(150.0, 410.0), Vec2(150.0, 610.0)), anchors)
    }

    @Test
    fun `one anchor on every step is still stored once`() = runComposeUiTest {
        val c = mount(lens(Vec2(700.0, 450.0), change(1, """{"anchor":{"x":700,"y":450}}""")), beat = 1)
        pullHandle()
        letGo()
        assertNotEquals(Vec2(700.0, 450.0), c.anchor(1))
        assertEquals(c.lens().loupe?.anchor, c.anchor(1))
        assertEquals(emptyList(), c.lens().builds)
    }

    @Test
    fun `a drag on this build leaves the other steps alone`() = runComposeUiTest {
        val first = Vec2(600.0, 300.0)
        val c = mount(lens(first), beat = 1, allBuilds = false)
        pullHandle()
        letGo()
        assertEquals(first, c.anchor(0))
        assertNotEquals(first, c.anchor(1))
        assertEquals(c.anchor(1), c.anchor(2), "a later step takes the anchor from the step before it")
    }

    @Test
    fun `Esc puts the anchor of every step back`() = runComposeUiTest {
        val c = mount(lens(Vec2(600.0, 300.0), change(1, """{"anchor":{"x":700,"y":450}}""")), beat = 1)
        val initial = c.store.document
        pullHandle()
        assertNotEquals(initial, c.store.document)
        runOnIdle { c.cancelGesture() }
        letGo()
        assertEquals(initial, c.store.document)
        assertFalse(c.store.canUndo)
    }
}
