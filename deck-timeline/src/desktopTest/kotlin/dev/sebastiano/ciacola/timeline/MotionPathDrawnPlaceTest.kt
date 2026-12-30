package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The motion path editor draws the path where the element plays, and gives the element's own frames
 * to the stage. Presses go through the real overlay: 960 x 540 px for a 1920 x 1080 stage.
 */
@OptIn(ExperimentalTestApi::class)
class MotionPathDrawnPlaceTest {

    private fun move(beat: Int, x: Int, y: Int, path: String?) = Build.Change(
        beat = beat,
        set = buildJsonObject { put("frame", buildJsonObject { put("x", x); put("y", y) }) },
        path = path,
    )

    /** An 80 x 40 shape with its centre at (140, 120). */
    private fun shape(vararg builds: Build, offset: Vec2? = null) = NodeSpec(
        id = "a",
        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
        offset = offset,
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    /** A text box: its height follows the text, so the document has none. */
    private fun textBox(x: Double, vararg builds: Build) = NodeSpec(
        id = "a",
        frame = FrameSpec(x = x, y = 100.0, w = 400.0),
        text = TextPayload(value = RichTextValue.Plain("Three lines of text"), style = "body", layout = TextLayouts.BOX),
        builds = builds.toList(),
    )

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "paths",
        title = "Paths",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = slides.toList(),
    )

    private fun oneSlide(node: NodeSpec) = deck(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node)))

    private fun registryWith(bounds: Rect) = StageInspectionRegistry().apply { recordA(bounds) }

    private fun StageInspectionRegistry.recordA(bounds: Rect) =
        record(StageNodeSnapshot(elementId = "a", kind = "node", label = "a", sceneIndex = 0, beatIndex = 0, stageBounds = bounds))

    private class Studio(val store: DeckDocumentStore, val controller: DocumentTimelineController) {
        val path: String? get() = store.document.slides.first().nodes.single().builds.filterIsInstance<Build.Change>().last().path
    }

    private fun studio(document: DeckDocument): Studio {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation(document.slides.first().id, 0, 0)
        return Studio(store, controller)
    }

    private fun ComposeUiTest.show(
        studio: Studio,
        registry: StageInspectionRegistry? = null,
        selected: Set<String> = setOf("a"),
        onStagePress: () -> Unit = {},
    ) {
        setContent {
            CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                Box(
                    Modifier.size(960.dp, 540.dp).pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                if (e.type == PointerEventType.Press && e.changes.none { it.isConsumed }) onStagePress()
                            }
                        }
                    },
                ) {
                    MotionPathStageEditor(studio.controller, selected)
                }
            }
        }
        waitForIdle()
    }

    /** Overlay pixels of the stage point ([x], [y]). */
    private fun stage(x: Double, y: Double) = Offset((x / 2).toFloat(), (y / 2).toFloat())

    /** Drags from the stage point ([x], [y]) down by [dy] stage units. */
    private fun ComposeUiTest.drag(x: Double, y: Double, dy: Float) {
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            down(stage(x, y))
            repeat(12) { moveBy(Offset(0f, dy / 2 / 12), delayMillis = 16L) }
            up()
        }
        waitForIdle()
    }

    /** Presses the first point and then the second, fast enough for a double-click. */
    private fun ComposeUiTest.pressTwice(first: Offset, second: Offset = first) {
        onNodeWithTag(MOTION_PATH_OVERLAY_TAG, useUnmergedTree = true).performTouchInput {
            advanceEventTime(2_000)
            down(first)
            up()
            advanceEventTime(80)
            down(second)
            up()
        }
        waitForIdle()
    }

    private fun assertPoint(x: Double, y: Double, actual: MotionPath.Point, message: String) =
        assertTrue(hypot(actual.x - x, actual.y - y) < 1.0, "$message: expected ($x, $y), got $actual")

    private fun parsed(path: String?) = assertNotNull(MotionPath.parse(assertNotNull(path)))

    // ── Text boxes ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the path of a text box is drawn from the centre of the measured box`() = runComposeUiTest {
        val studio = studio(oneSlide(textBox(100.0, move(1, 500, 100, "M 0 0 L 400 0"))))
        show(studio, registryWith(Rect(100f, 100f, 500f, 300f)))
        // The box is 200 high, so its centre is (300, 200) and the path ends at (700, 200).
        drag(700.0, 200.0, dy = 120f)
        assertPoint(400.0, 120.0, parsed(studio.path).end, "the drag moved the end point")
    }

    @Test
    fun `a size from the middle of an animation does not move the path`() = runComposeUiTest {
        val studio = studio(oneSlide(textBox(100.0, move(1, 500, 100, "M 0 0 L 400 0"))))
        val registry = registryWith(Rect(100f, 100f, 500f, 300f))
        show(studio, registry)
        val step = studio.controller.snapshot.snapshot.stateSpans.first { !it.isHold && it.durationMs > 1 }
        runOnUiThread {
            studio.controller.seekToMs(step.startMs + step.durationMs / 2)
            registry.recordA(Rect(300f, 100f, 700f, 900f))
        }
        waitForIdle()
        drag(700.0, 200.0, dy = 120f)
        assertPoint(400.0, 120.0, parsed(studio.path).end, "the end point is still where the resting box puts it")
    }

    /** A Magic Move of a text box, 800 to the right. */
    private fun textBoxMove() = deck(
        SlideSpec(
            id = "one",
            transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear),
            nodes = listOf(textBox(100.0)),
        ),
        SlideSpec(id = "two", nodes = listOf(textBox(900.0))),
    )

    /**
     * The colours on a stage at a quarter of its size, while the pointer hovers the Magic Move row of "a",
     * which the stage draws at [bounds].
     */
    private fun ComposeUiTest.stageWithHoveredMove(document: DeckDocument, bounds: Rect): PixelMap {
        val controller = studio(document).controller
        val registry = registryWith(bounds)
        setKeymapContent {
            CompositionLocalProvider(
                LocalStageInspectionRegistry provides registry,
                LocalSceneMode provides SceneMode.Story,
                LocalDeckTheme provides theme,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        Box(Modifier.size(480.dp, 270.dp)) { DocumentTimelineStageOverlay(controller = controller, enabled = true) }
                        Box(Modifier.size(900.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
                    }
                }
            }
        }
        waitForIdle()
        val row = controller.snapshot.trackRefsByTrackId.entries.single { (_, ref) -> ref.magicMoveElement()?.nodeId == "a" }.key
        onNodeWithTag("ciacola-doc-track-row-$row", useUnmergedTree = true).performMouseInput { moveTo(Offset(20f, height / 2f)) }
        waitForIdle()
        return onNodeWithTag("ciacola-stage-selection-overlay", useUnmergedTree = true).captureToImage().toPixelMap()
    }

    private val theme = DeckThemes.stageDark()

    private fun isPathColor(actual: Color): Boolean {
        val color = theme.colors.motionPathPreview
        return abs(actual.red - color.red) < 0.05f && abs(actual.green - color.green) < 0.05f && abs(actual.blue - color.blue) < 0.05f
    }

    @Test
    fun `the path shown for a hovered Magic Move row of a text box ends in the measured centre`() = runComposeUiTest {
        // The box is 200 high, so it lands with its centre at (1100, 200).
        val dot = stageWithHoveredMove(textBoxMove(), Rect(100f, 100f, 500f, 300f))[275, 50]
        assertTrue(isPathColor(dot), "the end dot is in the centre of the box: got $dot")
    }

    /** A Magic Move of a shape that a row places on both slides, and that grows from 80 x 40 to 240 x 120. */
    private fun moveBetweenRows(): DeckDocument {
        fun row(id: String, w: Double, h: Double) = NodeSpec(
            id = id,
            frame = FrameSpec(900.0, 600.0, 800.0, 300.0),
            row = ContainerPayload(children = listOf(shape().copy(frame = FrameSpec(w = w, h = h)))),
        )
        return deck(
            SlideSpec(
                id = "one",
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear),
                nodes = listOf(row("left", 80.0, 40.0)),
            ),
            SlideSpec(id = "two", nodes = listOf(row("right", 240.0, 120.0))),
        )
    }

    @Test
    fun `hovering the Magic Move row of an element in a row draws no path in the corner`() = runComposeUiTest {
        val pixels = stageWithHoveredMove(moveBetweenRows(), Rect(900f, 600f, 980f, 640f))
        // Without a position, the centres of the two sizes would be (40, 20) and (120, 60).
        assertFalse(isPathColor(pixels[10, 5]), "a start dot in the corner of the slide")
        assertFalse(isPathColor(pixels[30, 15]), "an end dot in the corner of the slide")
    }

    @Test
    fun `a drag in the corner of the slide does not bend the Magic Move of an element in a row`() = runComposeUiTest {
        val document = moveBetweenRows()
        val studio = studio(document)
        val bar = studio.controller.snapshot.trackRefsByTrackId.entries.single { (_, ref) -> ref.magicMoveElement()?.nodeId == "a" }.key
        studio.controller.selectTrack(bar)
        show(studio, selected = emptySet())
        drag(80.0, 40.0, dy = 120f)
        assertNull(studio.store.document.slides.first().transition?.elements?.get("a")?.path, "the drag wrote a path")
    }

    @Test
    fun `the Magic Move path of a text box is drawn from the measured centre and keeps its stored end`() = runComposeUiTest {
        val studio = studio(textBoxMove())
        val bar = studio.controller.snapshot.trackRefsByTrackId.entries.single { (_, ref) ->
            ref is DocumentTimelineTrackRef.TransitionTrackBar && ref.nodeId == "a" && ref.magicMoveElement() != null
        }.key
        studio.controller.selectTrack(bar)
        show(studio, registryWith(Rect(100f, 100f, 500f, 300f)), selected = emptySet())
        // The bend handle sits halfway between the centres (300, 200) and (1100, 200).
        drag(700.0, 200.0, dy = 120f)
        val bent = parsed(studio.store.document.slides.first().transition?.elements?.get("a")?.path)
        assertPoint(800.0, 0.0, bent.end, "the measured height does not reach the stored end")
        assertTrue(assertNotNull(MotionPathEditing.nearest(bent, MotionPath.Point(400.0, 120.0))).distance < 1.0, "the curve passes under the pointer")
    }

    // ── Elements with a full frame ──────────────────────────────────────────────────────────────

    @Test
    fun `an element with a full frame keeps its place and its edits, whatever the stage measured`() = runComposeUiTest {
        val studio = studio(oneSlide(shape(move(1, 500, 100, "M 0 0 L 400 0"))))
        show(studio, registryWith(Rect(100f, 100f, 400f, 700f)))
        drag(540.0, 120.0, dy = 120f)
        assertPoint(400.0, 120.0, parsed(studio.path).end, "dragging the end point")
        // Halfway along, outside both frames.
        pressTwice(stage(340.0, 180.0))
        val split = parsed(studio.path)
        assertEquals(3, split.segments.size, "a double-click outside the frames adds a point")
        assertPoint(200.0, 60.0, split.segments[1].end, "the added point")
        assertPoint(400.0, 120.0, split.end, "the end after adding a point")
    }

    @Test
    fun `bending a straight move of an element with a full frame writes the same path`() = runComposeUiTest {
        val studio = studio(oneSlide(shape(move(1, 500, 100, null))))
        show(studio, registryWith(Rect(100f, 100f, 400f, 700f)))
        drag(340.0, 120.0, dy = 120f)
        val bent = parsed(studio.path)
        assertPoint(400.0, 0.0, bent.end, "the move keeps its end")
        assertTrue(assertNotNull(MotionPathEditing.nearest(bent, MotionPath.Point(200.0, 120.0))).distance < 1.0, "the curve passes under the pointer")
    }

    // ── Double-clicks over the element ──────────────────────────────────────────────────────────

    @Test
    fun `a double-click inside the element's frame goes to the stage`() = runComposeUiTest {
        val document = oneSlide(shape(move(1, 500, 100, "M 0 0 L 400 0")))
        val studio = studio(document)
        var stagePresses = 0
        show(studio) { stagePresses++ }
        pressTwice(stage(160.0, 120.0))
        assertTrue(document === studio.store.document, "the start frame: no point was added")
        assertEquals(2, stagePresses, "the start frame: the stage gets both presses")
        // Inside the end frame, clear of the end point's 24 px target.
        pressTwice(stage(504.0, 120.0))
        assertTrue(document === studio.store.document, "the end frame: no point was added")
        assertEquals(4, stagePresses, "the end frame: the stage gets both presses")
    }

    @Test
    fun `a press outside the frame and one inside are not a double-click`() = runComposeUiTest {
        val document = oneSlide(shape(move(1, 500, 100, "M 0 0 L 400 0")))
        val studio = studio(document)
        show(studio)
        // The start frame ends at x = 180.
        val outside = stage(186.0, 120.0)
        val inside = stage(174.0, 120.0)
        pressTwice(outside, inside)
        assertTrue(document === studio.store.document, "outside, then inside")
        pressTwice(inside, outside)
        assertTrue(document === studio.store.document, "inside, then outside")
        pressTwice(outside)
        assertEquals(3, parsed(studio.path).segments.size, "two presses outside add a point")
    }

    // ── Step 0 ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a change on step 0 shows no path, and a later move of the element does`() {
        val opening = move(0, 500, 100, "M 0 0 L 400 0")
        assertNull(motionPathEditTarget(oneSlide(shape(opening)), "s0", null, setOf("a"), readOnly = false), "a path on step 0")
        assertNull(motionPathEditTarget(oneSlide(shape(move(0, 500, 100, null))), "s0", null, setOf("a"), readOnly = false), "a move on step 0")

        val later = oneSlide(shape(opening, move(1, 500, 400, "M 0 0 L 0 300")))
        val target = assertNotNull(motionPathEditTarget(later, "s0", null, setOf("a"), readOnly = false))
        assertEquals(MotionPathBuildRef("s0", "a", 1), target.ref)
        assertEquals(MotionPath.Point(540.0, 120.0), target.origin, "it starts where step 0 puts the element")
    }

    // ── Offset ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the path of an element with an offset is drawn where the element plays`() = runComposeUiTest {
        val studio = studio(oneSlide(shape(move(1, 500, 100, "M 0 0 L 400 0"), offset = Vec2(60.0, 200.0))))
        show(studio)
        drag(600.0, 320.0, dy = 120f)
        assertPoint(400.0, 120.0, parsed(studio.path).end, "the drag moved the end point")
    }

    @Test
    fun `a build that changes the offset too starts from the offset before it`() {
        val build = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put("frame", buildJsonObject { put("x", 500); put("y", 100) })
                put("offset", buildJsonObject { put("x", 0); put("y", 0) })
            },
            path = "M 0 0 L 400 0",
        )
        val document = oneSlide(shape(build, offset = Vec2(60.0, 200.0)))
        val target = assertNotNull(motionPathEditTarget(document, "s0", null, setOf("a"), readOnly = false))
        assertEquals(MotionPath.Point(200.0, 320.0), target.origin)
    }

    // ── Turned elements ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `the path of an element turned about its corner is drawn where the element plays`() = runComposeUiTest {
        val turned = shape(move(1, 500, 100, "M 0 0 L 400 0")).copy(rotation = 90.0, origin = Vec2(0.0, 0.0))
        val studio = studio(oneSlide(turned))
        show(studio)
        // A quarter turn about (100, 100) brings the centre to (80, 140).
        drag(480.0, 140.0, dy = 120f)
        assertPoint(400.0, 120.0, parsed(studio.path).end, "the drag moved the end point")
    }

    @Test
    fun `the path of an element turned about its centre starts in the middle of its frame`() = runComposeUiTest {
        val studio = studio(oneSlide(shape(move(1, 500, 100, "M 0 0 L 400 0")).copy(rotation = 90.0)))
        show(studio)
        drag(540.0, 120.0, dy = 120f)
        assertPoint(400.0, 120.0, parsed(studio.path).end, "the drag moved the end point")
    }
}
