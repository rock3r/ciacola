package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.StageDragPreview
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * A mark stays on its text while the slide rests and only graphics layers move the text: a drag on
 * the Studio stage, or an emphasis that loops while the step is held. The text moves by itself or
 * with its container.
 */
class MarkFollowsTextTest {

    private val textFrame = FrameSpec(100.0, 150.0, 800.0, 100.0)

    /** The centre of [textFrame], which a pulse of the text or its container scales around. */
    private val centre = Offset(500f, 200f)

    private val loop = Build.Emphasis(
        beat = 1,
        effect = "pulse",
        // Swells to 1.4 times the size halfway through each pass.
        args = mapOf("amount" to JsonPrimitive(0.4)),
        durationMs = 400,
        repeat = BuildRepeat.Loop,
    )

    private fun text(frame: FrameSpec = textFrame, builds: List<Build> = emptyList()) = NodeSpec(
        id = "t",
        frame = frame,
        text = TextPayload(RichTextValue.Plain("Draw attention here"), size = 40.0),
        builds = builds,
    )

    /** A stack at [textFrame] that the text fills. */
    private fun group(builds: List<Build> = emptyList()) = NodeSpec(
        id = "group",
        frame = textFrame,
        stack = ContainerPayload(children = listOf(text(FrameSpec(0.0, 0.0, 800.0, 100.0)))),
        builds = builds,
    )

    /** [node] with an opaque red mark over part of its text. */
    private fun deck(node: NodeSpec) = DeckDocument(
        id = "mark-follows-text",
        stage = compactStage(1000, 400),
        slides = listOf(
            SlideSpec(
                id = "s",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    node,
                    NodeSpec(
                        id = "m",
                        mark = MarkPayload(anchor = "t", start = 5, end = 14, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
                    ),
                ),
            ),
        ),
    )

    /** The box around the mark's red ink. */
    private fun RenderedFrame.markBounds(what: String): Rect {
        var bounds: Rect? = null
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b) = pixelRgba(x, y)
                if (r < 200 || g > 80 || b > 80) continue
                val pixel = Rect(x.toFloat(), y.toFloat(), x + 1f, y + 1f)
                bounds = bounds?.let { Rect(minOf(it.left, pixel.left), minOf(it.top, pixel.top), maxOf(it.right, pixel.right), maxOf(it.bottom, pixel.bottom)) } ?: pixel
            }
        }
        return assertNotNull(bounds, "$what: the mark draws")
    }

    private fun assertNear(expected: Rect, actual: Rect, what: String) {
        val off = maxOf(
            maxOf(abs(expected.left - actual.left), abs(expected.top - actual.top)),
            maxOf(abs(expected.right - actual.right), abs(expected.bottom - actual.bottom)),
        )
        assertTrue(off <= 3f, "$what: expected $expected but was $actual")
    }

    private fun assertFollowsDrag(node: NodeSpec, draggedId: String, what: String) {
        val preview = StageDragPreview()
        val config = DocumentRenderConfig(
            baseDensity = 1f,
            fontsDir = bundledFontsDirPath(),
            stageDecorator = ContentDecorator { inner ->
                CompositionLocalProvider(LocalStageDragPreview provides preview) { inner() }
            },
        )
        DocumentStageHarness(deck(node), initialConfig = config).use { h ->
            val rest = h.settle(6).markBounds("$what at rest")
            for (offset in listOf(Offset(60f, 40f), Offset(90f, -70f))) {
                h.onUiThread {
                    preview.set(draggedId, DpOffset(offset.x.dp, offset.y.dp))
                    Snapshot.sendApplyNotifications()
                }
                assertNear(rest.translate(offset), h.settle(4).markBounds("$what at $offset"), "$what at $offset")
            }
            h.onUiThread {
                preview.clear()
                Snapshot.sendApplyNotifications()
            }
            assertNear(rest, h.settle(4).markBounds("$what after the drag"), "$what after the drag")
        }
    }

    @Test
    fun `a mark follows its text while the text is dragged`() = assertFollowsDrag(text(), "t", "text")

    @Test
    fun `a mark follows a text in a container while either one is dragged`() {
        assertFollowsDrag(group(), "t", "text in a container")
        assertFollowsDrag(group(), "group", "container")
    }

    /** Checks the mark at the start and at the top of a pass of [loop], then that no frame recomposes. */
    private fun assertFollowsLoop(node: NodeSpec, what: String) {
        val document = deck(node)
        val clockMs = mutableLongStateOf(0L)
        val composed = ArrayList<String>()
        DocumentStageHarness(
            document,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = false),
            existingSession = RenderSession.forPresent(documentProvider = { document }, freeClockMillis = { clockMs.longValue }),
            nodeRecompositionObserver = { composed += it },
        ).use { h ->
            fun frameAt(ms: Long): RenderedFrame {
                h.onUiThread {
                    clockMs.longValue = ms
                    Snapshot.sendApplyNotifications()
                }
                return h.settle(2)
            }
            val rest = h.jumpAndSettle(Storyboard.Index(0, 1), settleFrames = 6).markBounds("$what at rest")
            h.onUiThread { composed.clear() }
            val swollen = frameAt(200L).markBounds("$what swollen")
            val expected = Rect(centre + (rest.topLeft - centre) * 1.4f, centre + (rest.bottomRight - centre) * 1.4f)
            assertNear(expected, swollen, "$what swollen")
            assertNear(rest, frameAt(400L).markBounds("$what after a pass"), "$what after a pass")
            for (ms in 420L..600L step 20L) frameAt(ms)
            assertEquals(emptyList(), h.onUiThread { composed.toList() }, "$what: a held loop composes nothing")
        }
    }

    @Test
    fun `a mark follows its text through a looping emphasis`() = assertFollowsLoop(text(builds = listOf(loop)), "text")

    @Test
    fun `a mark follows its text through a looping emphasis of the container`() = assertFollowsLoop(group(listOf(loop)), "container")
}
