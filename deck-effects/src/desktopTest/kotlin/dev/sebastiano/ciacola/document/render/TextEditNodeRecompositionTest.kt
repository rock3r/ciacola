package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.document.MarkPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers

class TextEditNodeRecompositionTest {
    private fun doc(text: String) = DeckDocument(
        id = "text-edit-recomp",
        title = "Text edit recomposition",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "edited", frame = FrameSpec(100.0, 100.0, 900.0, 600.0), text = TextPayload(value = RichTextValue.Plain(text))),
                ) + (0 until 20).map { i ->
                    if (i % 2 == 0) {
                        NodeSpec(id = "t$i", frame = FrameSpec(1100.0, 40.0 + i * 50.0, 600.0, 40.0), text = TextPayload(value = RichTextValue.Plain("Sibling $i")))
                    } else {
                        NodeSpec(id = "s$i", frame = FrameSpec(1100.0, 40.0 + i * 50.0, 200.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")))
                    }
                },
            ),
        ),
    )

    /** Renders [first], swaps in [second], and returns the scopes that recomposed for the swap. */
    private fun recomposedBySwap(first: DeckDocument, second: DeckDocument): Map<String, Int> = onComposeUiThread {
        var current by mutableStateOf(first)
        val counts = LinkedHashMap<String, Int>()
        val session = RenderSession.forPresent(documentProvider = { current })
        val scene = ImageComposeScene(width = 640, height = 360, density = Density(1f / 3f), coroutineContext = Dispatchers.Unconfined) {
            CompositionLocalProvider(
                LocalStageInspectionRegistry provides StageInspectionRegistry(),
                LocalNodeRecompositionObserver provides { key -> counts[key] = (counts[key] ?: 0) + 1 },
            ) {
                val sb = rememberDocumentStoryboard(session = session, config = DocumentRenderConfig(baseDensity = 1f))
                Easel(rememberAnimatic(storyboard = { sb }), mode = SceneMode.Preview)
            }
        }
        var nanos = 0L
        repeat(4) { nanos += 16_000_000L; scene.render(nanos).close() }
        val base = counts.toMap()
        Snapshot.withMutableSnapshot { current = second }
        repeat(2) { nanos += 16_000_000L; scene.render(nanos).close() }
        scene.close()
        counts.filter { (k, v) -> v != base[k] }.mapValues { (k, v) -> v - (base[k] ?: 0) }
    }

    @Test
    fun editingOneTextRecomposesOnlyThatNode() {
        val delta = recomposedBySwap(doc("Hello"), doc("Hello!"))

        assertEquals(setOf("stack:s0:root", "node:edited"), delta.keys, "Recomposed for a one-node edit: $delta")
    }

    @Test
    fun aMarkOnASiblingStillReachesThatSibling() {
        val base = doc("Hello")
        val marked = base.copy(
            slides = base.slides.map { slide ->
                slide.copy(nodes = slide.nodes + NodeSpec(id = "m", mark = MarkPayload(anchor = "t2", start = 0, end = 4)))
            },
        )

        val delta = recomposedBySwap(base, marked)

        assertTrue("node:t2" in delta.keys, "A new mark anchor must recompose its text: $delta")
    }

    @Test
    fun aMarkOnATextInsideNestedContainersReachesThatText() {
        // The text sits in a row inside a stack, so two nested stacks hand it on.
        fun nested(base: DeckDocument): DeckDocument {
            val inner = NodeSpec(
                id = "outer",
                frame = FrameSpec(100.0, 800.0, 800.0, 200.0),
                stack = ContainerPayload(
                    children = listOf(
                        NodeSpec(id = "row", row = ContainerPayload(children = listOf(NodeSpec(id = "deep", text = TextPayload(value = RichTextValue.Plain("Deep text")))))),
                    ),
                ),
            )
            return base.copy(slides = base.slides.map { it.copy(nodes = it.nodes + inner) })
        }
        val base = nested(doc("Hello"))
        val marked = base.copy(
            slides = base.slides.map { slide ->
                slide.copy(nodes = slide.nodes + NodeSpec(id = "m", mark = MarkPayload(anchor = "deep", start = 0, end = 4)))
            },
        )

        val delta = recomposedBySwap(base, marked)

        assertTrue("node:deep" in delta.keys, "A mark added after the first render must reach a nested text: $delta")
    }

    @Test
    fun aZoomInsideARowStillRedrawsWhenTheSlideItShowsChanges() {
        fun withZoom(text: String): DeckDocument {
            val base = doc(text)
            val zoomRow = NodeSpec(
                id = "row",
                frame = FrameSpec(100.0, 800.0, 600.0, 200.0),
                row = ContainerPayload(children = listOf(NodeSpec(id = "zoom", frame = FrameSpec(0.0, 0.0, 320.0, 180.0), zoom = ZoomPayload(target = "s0")))),
            )
            return base.copy(slides = base.slides.map { it.copy(nodes = it.nodes + zoomRow) })
        }

        val delta = recomposedBySwap(withZoom("Hello"), withZoom("Hello!"))

        assertTrue("node:zoom" in delta.keys, "a zoom reads the live slide it shows: $delta")
    }

    /** The hub knows its own mark anchors. A zoom must find those of the slide it shows. */
    @Test
    fun aMarkOnTheSlideAZoomShowsIsDrawnInTheZoom() {
        fun hub(marked: Boolean): DeckDocument {
            val base = doc("Hello")
            val target = base.slides[0].let { if (marked) it.copy(nodes = it.nodes + NodeSpec(id = "m", mark = MarkPayload(anchor = "edited", start = 0, end = 5))) else it }
            val zoom = NodeSpec(id = "zoom", frame = FrameSpec(100.0, 100.0, 1600.0, 900.0), zoom = ZoomPayload(target = "s0"))
            return base.copy(slides = listOf(SlideSpec(id = "hub", nodes = listOf(zoom)), target))
        }
        fun frame(document: DeckDocument) = DocumentStageHarness(initialDocument = document).use { it.settle(4) }

        assertTrue(diffFrames(frame(hub(marked = false)), frame(hub(marked = true))).differingPixels > 0, "the zoom draws the mark")
    }

    @Test
    fun aZoomInsideContainersMakesTheWholeSubtreeReadOtherNodes() {
        val zoom = NodeSpec(id = "z", zoom = ZoomPayload(target = "s0"))
        val nested = NodeSpec(id = "outer", stack = ContainerPayload(children = listOf(NodeSpec(id = "inner", row = ContainerPayload(children = listOf(zoom))))))
        val plain = NodeSpec(id = "plain", stack = ContainerPayload(children = listOf(NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("x"))))))

        assertTrue(readsOtherNodes(nested), "a zoom deep inside containers keeps the live context")
        assertTrue(!readsOtherNodes(plain))
    }
}
