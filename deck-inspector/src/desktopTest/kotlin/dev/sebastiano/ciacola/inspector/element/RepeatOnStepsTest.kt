package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Edits of a repeat and of particle settings on a build where a `change` sets them: the build shows the edit. */
@OptIn(ExperimentalTestApi::class)
class RepeatOnStepsTest {

    private fun change(key: String, value: JsonObject, beat: Int = 1) = Build.Change(beat = beat, set = buildJsonObject { put(key, value) })

    private fun copies(count: Int) = buildJsonObject { put("count", count) }

    private fun shape(repeat: RepeatSpec?, vararg builds: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
        repeat = repeat,
        builds = builds.toList(),
    )

    private fun setup(node: NodeSpec, beat: Int, allBuilds: Boolean): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = listOf(node))
        val store = DeckDocumentStore(DeckDocument(id = "repeats", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", beat)
        c.selectNode("n")
        c.editAllBuilds = allBuilds
        return store to c
    }

    private val DeckDocumentStore.node get() = document.slides.single().nodes.single()

    private fun DeckDocumentStore.repeats() = (0..2).map { JsonMergePatch.resolveNodeAtBeat(node, it).repeat }

    private fun DocumentElementInspectorController.repeat(transform: (RepeatSpec?) -> RepeatSpec?) =
        editRepeat("Edit repeat", target = nodeEditTarget(listOf("n")), transform = transform)

    @Test
    fun `copies typed on a build that changes them reach all builds`() = runComposeUiTest {
        val before = shape(RepeatSpec(count = 10), change("repeat", copies(40)))
        val (store, c) = setup(before, beat = 1, allBuilds = true)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-ciacola-repeat-count", useUnmergedTree = true)
        field.performScrollTo().performClick()
        field.performTextReplacement("20")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(20, 20, 20), store.repeats().map { it?.count })
        store.undo()
        assertEquals(before, store.node, "one undo step")
    }

    @Test
    fun `with This build only the shown build changes`() {
        val (store, c) = setup(shape(RepeatSpec(count = 10), change("repeat", copies(40)), change("repeat", copies(50), beat = 2)), beat = 1, allBuilds = false)
        c.repeat { it?.copy(count = 20) }
        assertEquals(listOf(10, 20, 50), store.repeats().map { it?.count })
    }

    @Test
    fun `an edit of a repeat that only a change adds is not lost`() {
        val (store, c) = setup(shape(null, change("repeat", copies(40))), beat = 1, allBuilds = true)
        c.repeat { it?.copy(count = 20) }
        assertEquals(listOf(null, 20, 20), store.repeats().map { it?.count })
    }

    @Test
    fun `copies turned off on a build that changes them are gone there`() {
        val node = shape(RepeatSpec(count = 10), change("repeat", copies(40)))
        val (thisBuild, c) = setup(node, beat = 1, allBuilds = false)
        c.repeat { null }
        assertEquals(listOf(10, null, null), thisBuild.repeats().map { it?.count })
        val (allBuilds, all) = setup(node, beat = 1, allBuilds = true)
        all.repeat { null }
        assertEquals(listOf(null, null, null), allBuilds.repeats())
    }

    @Test
    fun `an edit on all builds keeps the other fields each build sets`() {
        val (store, c) = setup(shape(RepeatSpec(count = 10), change("repeat", copies(40))), beat = 1, allBuilds = true)
        c.repeat { it?.copy(scale = RepeatRamp(to = 0.5)) }
        assertEquals(listOf(10, 40, 40), store.repeats().map { it?.count })
        assertEquals(List(3) { RepeatRamp(to = 0.5) }, store.repeats().map { it?.scale })
    }

    @Test
    fun `a step set on one build stays valid when the first build becomes a grid`() {
        val (store, c) = setup(shape(RepeatSpec(count = 10, step = Vec2(3.0, 3.0)), change("repeat", copies(40))), beat = 1, allBuilds = false)
        c.repeat { it?.copy(step = Vec2(8.0, 3.0)) }
        c.selectLocation("s1", 0)
        c.selectNode("n")
        c.repeat { it?.copy(layout = RepeatLayouts.GRID, count = null, step = null) }
        assertEquals(emptyList(), store.lastRejectedEditErrors)
        assertEquals(listOf(null, Vec2(8.0, 3.0), Vec2(8.0, 3.0)), store.repeats().map { it?.step })
    }

    @Test
    fun `a repeat that no change sets is still edited in the element itself`() {
        val (store, c) = setup(shape(RepeatSpec(count = 10)), beat = 1, allBuilds = false)
        c.repeat { it?.copy(count = 20) }
        assertEquals(shape(RepeatSpec(count = 20)), store.node)
    }

    @Test
    fun `an edit on the first build leaves the copies of a later one`() {
        val (store, c) = setup(shape(RepeatSpec(count = 10), change("repeat", copies(40))), beat = 0, allBuilds = true)
        c.repeat { it?.copy(count = 20) }
        assertEquals(listOf(20, 40, 40), store.repeats().map { it?.count })
    }

    @Test
    fun `a particle setting edited on a build that changes it reaches the whole slide`() {
        val drag = change("particles", buildJsonObject { put("drag", 4.0) })
        val node = NodeSpec(id = "n", particles = ParticlesPayload(drag = 1.0), builds = listOf(drag))
        val (store, c) = setup(node, beat = 1, allBuilds = false)
        c.editParticles("Edit drag", target = c.nodeEditTarget(listOf("n"))) { it.copy(drag = 2.0) }
        assertEquals(listOf(2.0, 2.0, 2.0), (0..2).map { JsonMergePatch.resolveNodeAtBeat(store.node, it).particles?.drag })
        store.undo()
        assertEquals(node, store.node)
    }
}
