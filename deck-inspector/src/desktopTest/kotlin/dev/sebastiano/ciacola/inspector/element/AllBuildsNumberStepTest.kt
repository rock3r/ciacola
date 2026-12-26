package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PathAlignment
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * An arrow key or a label drag on a number field, on a later build with All builds: the value moves by
 * the same amount on every build, as a stage nudge moves the position, so its animation stays.
 */
@OptIn(ExperimentalTestApi::class)
class AllBuildsNumberStepTest {

    private val home = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 80.0)

    private fun change(set: String, beat: Int = 1, path: String? = null, alignToPath: Boolean = false, alignOffset: Double? = null) =
        Build.Change(beat = beat, set = Json.parseToJsonElement(set).jsonObject, path = path, alignToPath = alignToPath, alignOffset = alignOffset)

    private fun box(vararg builds: Build, id: String = "box", frame: FrameSpec = home) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds.toList())

    /** Opens build [beat] with [selected] selected, by default every top-level element. */
    private fun controller(
        vararg nodes: NodeSpec,
        beat: Int = 1,
        allBuilds: Boolean = true,
        selected: List<String> = nodes.map { it.id },
    ): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "steps", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", beat)
            selectNodes(selected.toSet(), primaryId = selected.first())
            editAllBuilds = allBuilds
        }
    }

    private fun DocumentElementInspectorController.node(id: String = "box"): NodeSpec =
        assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id))

    /** What [read] gives on build 0 and on build 1. */
    private fun <T> DocumentElementInspectorController.values(id: String = "box", read: (NodeSpec) -> T): List<T> =
        (0..1).map { read(JsonMergePatch.resolveNodeAtBeat(node(id), it)) }

    private fun DocumentElementInspectorController.editor(property: GridProperty) = GridPropertyEditor(this, property, editTargets())

    private fun assertOneUndoStepBackTo(before: DeckDocument, c: DocumentElementInspectorController) {
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step: ${c.store.undoHistoryLabels()}")
        c.store.undo()
        assertEquals(before, c.store.document)
    }

    // ── X, Y, W and H ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an arrow on X moves every build`() {
        val c = controller(box(change("""{"frame":{"x":500}}""")))
        val before = c.store.document
        c.editor(LayoutXProperty).step(1.0)
        assertEquals(listOf<Double?>(101.0, 501.0), c.values { it.frame?.x })
        assertEquals(listOf<Double?>(100.0, 100.0), c.values { it.frame?.y })
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `an arrow on Y, W and H changes every build`() {
        val cases = listOf<Triple<GridProperty, String, (FrameSpec) -> Double?>>(
            Triple(LayoutYProperty, """{"frame":{"y":500}}""", { it.y }),
            Triple(LayoutWProperty, """{"frame":{"w":500}}""", { it.w }),
            Triple(LayoutHProperty, """{"frame":{"h":500}}""", { it.h }),
        )
        for ((property, set, read) in cases) {
            val c = controller(box(change(set)))
            val start = read(home)!!
            c.editor(property).step(10.0)
            assertEquals(listOf<Double?>(start + 10.0, 510.0), c.values { read(it.frame!!) }, property.label)
        }
    }

    @Test
    fun `a build that does not set the value gets no value of its own`() {
        val turn = change("""{"rotation":30}""", beat = 2)
        val c = controller(box(change("""{"frame":{"x":500}}"""), turn))
        c.editor(LayoutXProperty).step(1.0)
        assertEquals(turn, c.node().builds[1])
        assertEquals(501.0, JsonMergePatch.resolveNodeAtBeat(c.node(), 2).frame?.x)
    }

    @Test
    fun `a drag of X counts from its start, and back at the start it changes nothing`() {
        val c = controller(box(change("""{"frame":{"x":500}}""")))
        val before = c.store.document
        val editor = c.editor(LayoutXProperty)
        editor.scrubStart()
        editor.scrub(5.0)
        editor.scrub(40.0)
        assertEquals(listOf<Double?>(140.0, 540.0), c.values { it.frame?.x })
        editor.scrub(0.0)
        editor.scrubEnd()
        assertEquals(before, c.store.document)
        assertEquals(emptyList(), c.store.undoHistoryLabels())

        editor.scrubStart()
        editor.scrub(5.0)
        editor.scrub(-20.0)
        editor.scrubEnd()
        assertEquals(listOf<Double?>(80.0, 480.0), c.values { it.frame?.x })
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `a cancelled drag restores every build`() {
        for (property in listOf(LayoutXProperty, LayoutWProperty, LayoutRotationProperty, LayoutScaleProperty)) {
            val c = controller(box(change("""{"frame":{"x":500,"w":300},"rotation":30,"scale":2}""")))
            val before = c.store.document
            val editor = c.editor(property)
            editor.scrubStart()
            editor.scrub(25.0)
            assertTrue(before != c.store.document, "${property.label} shows the drag")
            assertTrue(c.cancelGesture())
            editor.scrubEnd()
            assertEquals(before, c.store.document, property.label)
            assertEquals(emptyList(), c.store.undoHistoryLabels(), property.label)
        }
    }

    @Test
    fun `a drag of W past the smallest size and back returns to the start`() {
        val c = controller(box(change("""{"frame":{"w":200}}"""), frame = home.copy(w = 20.0)))
        val before = c.store.document
        val editor = c.editor(LayoutWProperty)
        editor.scrubStart()
        editor.scrub(-100.0)
        assertEquals(listOf<Double?>(1.0, 100.0), c.values { it.frame?.w }, "each build stops at its own limit")
        editor.scrub(10.0)
        assertEquals(listOf<Double?>(30.0, 210.0), c.values { it.frame?.w })
        editor.scrub(0.0)
        editor.scrubEnd()
        assertEquals(before, c.store.document)
    }

    @Test
    fun `several elements each keep their own animation`() {
        val c = controller(
            box(change("""{"frame":{"x":500}}"""), id = "a"),
            box(change("""{"frame":{"x":900}}"""), id = "b", frame = home.copy(x = 300.0)),
        )
        val before = c.store.document
        c.editor(LayoutXProperty).step(10.0)
        assertEquals(listOf<Double?>(110.0, 510.0), c.values("a") { it.frame?.x })
        assertEquals(listOf<Double?>(310.0, 910.0), c.values("b") { it.frame?.x })
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `a container carries a selected child along`() {
        val child = box(change("""{"frame":{"x":60}}"""), id = "child", frame = home.copy(x = 10.0))
        val parent = NodeSpec(
            id = "parent",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 400.0),
            stack = ContainerPayload(children = listOf(child)),
            builds = listOf(change("""{"frame":{"x":500}}""")),
        )
        val c = controller(parent, selected = listOf("parent", "child"))
        c.editor(LayoutXProperty).step(10.0)
        assertEquals(listOf<Double?>(110.0, 510.0), c.values("parent") { it.frame?.x })
        assertEquals(child, c.node("child"))
    }

    @Test
    fun `a motion path still ends on its frame when the builds round differently`() {
        val c = controller(box(change("""{"frame":{"x":500}}""", path = "M 0 0 L 399.7 0"), frame = home.copy(x = 100.3)))
        c.editor(LayoutXProperty).step(1.0)
        val (from, to) = c.values { it.frame?.x!! }
        val path = assertNotNull(MotionPath.parse(assertNotNull((c.node().builds.single() as Build.Change).path)))
        assertEquals(to - from, path.end.x, 0.011)
        assertEquals(listOf(101.5, 501.0), listOf(from, to))
    }

    @Test
    fun `a build where the container aligns the element stays aligned`() {
        val c = controller(box(change("""{"frame":{"x":500,"y":160}}"""), frame = home.copy(x = null, y = null)).copy(align = "center"))
        c.stageBoundsProvider = { Rect(500f, 160f, 700f, 240f) }
        c.editor(LayoutXProperty).step(1.0)
        assertEquals(listOf<Double?>(null, 501.0), c.values { it.frame?.x })
        assertEquals(listOf<Double?>(null, 160.0), c.values { it.frame?.y })
    }

    @Test
    fun `an arrow on H skips the builds where the text is a text box`() {
        val text = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0),
            text = TextPayload(RichTextValue.Plain("Hello"), layout = TextLayouts.BOX),
            builds = listOf(change("""{"text":{"layout":"${TextLayouts.AREA}"},"frame":{"h":300}}""")),
        )
        val c = controller(text)
        c.stageBoundsProvider = { Rect(100f, 100f, 300f, 400f) }
        c.editor(LayoutHProperty).step(1.0)
        assertEquals(listOf(null, 301.0), c.values { it.frame?.h })
    }

    @Test
    fun `a narrower W grows the text area on the builds that need it`() {
        val text = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 40.0),
            text = TextPayload(RichTextValue.Plain("Some words"), layout = TextLayouts.AREA),
            builds = listOf(change("""{"frame":{"w":600}}""")),
        )
        val c = controller(text)
        // Two lines below 380 units.
        c.textHeightMeasurer = DocumentTextHeightMeasurer { _, width -> if (width < 380.0) 80.0 else 40.0 }
        val before = c.store.document
        val editor = c.editor(LayoutWProperty)
        editor.scrubStart()
        editor.scrub(-50.0)
        assertEquals(listOf<Double?>(350.0, 550.0), c.values { it.frame?.w })
        assertEquals(80.0, c.values { it.frame?.h }.first())
        editor.scrub(0.0)
        editor.scrubEnd()
        assertEquals(before, c.store.document)
    }

    // ── Rotation and scale ───────────────────────────────────────────────────────────────────────

    @Test
    fun `an arrow on Rotation turns every build`() {
        val c = controller(box(change("""{"rotation":90}""")).copy(rotation = 10.0))
        val before = c.store.document
        c.editor(LayoutRotationProperty).step(5.0)
        assertEquals(listOf(15.0, 95.0), c.values { it.rotation })
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `a build that aligns to its path still ends in the pose of the path`() {
        // It starts to the right and ends downwards: a quarter turn.
        val curve = "M 0 0 C 200 0 400 200 400 400"
        for ((offset, end) in listOf<Pair<Double?, Double>>(null to 90.0, 5.0 to 95.0)) {
            val move = change("""{"frame":{"x":500,"y":500},"rotation":$end}""", path = curve, alignToPath = true, alignOffset = offset)
            val c = controller(box(move))
            c.editor(LayoutRotationProperty).step(10.0)
            assertEquals(listOf(10.0, end + 10.0), c.values { it.rotation }, "offset $offset")
            val build = c.node().builds.single() as Build.Change
            val path = assertNotNull(MotionPath.parse(assertNotNull(build.path)))
            assertEquals(end + 10.0, PathAlignment.alignedEndDeg(path, 10.0, build.alignOffset), 0.011, "offset $offset")
        }
    }

    @Test
    fun `an arrow on Scale changes every build`() {
        val c = controller(box(change("""{"scale":2}""")).copy(scale = ScaleValue.Uniform(0.5)))
        val before = c.store.document
        c.editor(LayoutScaleProperty).step(10.0)
        assertEquals(listOf<ScaleValue?>(ScaleValue.Uniform(0.6), ScaleValue.Uniform(2.1)), c.values { it.scale })
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `Scale changes both axes of a build that has two`() {
        val c = controller(box(change("""{"scale":2}""")).copy(scale = ScaleValue.NonUniform(0.5, 1.0)))
        c.editor(LayoutScaleProperty).step(10.0)
        assertEquals(listOf<ScaleValue?>(ScaleValue.NonUniform(0.6, 1.1), ScaleValue.Uniform(2.1)), c.values { it.scale })
    }

    @Test
    fun `Scale X and Scale Y change one axis of every build`() {
        val cases = listOf(
            NonUniformScaleXProperty to listOf<ScaleValue?>(ScaleValue.NonUniform(1.1, 1.0), ScaleValue.NonUniform(2.1, 3.0)),
            NonUniformScaleYProperty to listOf<ScaleValue?>(ScaleValue.NonUniform(1.0, 1.1), ScaleValue.NonUniform(2.0, 3.1)),
        )
        for ((property, expected) in cases) {
            val c = controller(box(change("""{"scale":{"x":2,"y":3}}""")).copy(scale = ScaleValue.NonUniform(1.0, 1.0)))
            c.editor(property).step(10.0)
            assertEquals(expected, c.values { it.scale }, property.label)
        }
    }

    @Test
    fun `a drag of Scale past its limit and back returns to the start`() {
        val c = controller(box(change("""{"scale":1}""")).copy(scale = ScaleValue.Uniform(0.1)))
        val before = c.store.document
        val editor = c.editor(LayoutScaleProperty)
        editor.scrubStart()
        editor.scrub(-50.0)
        assertEquals(listOf<ScaleValue?>(ScaleValue.Uniform(0.05), ScaleValue.Uniform(0.5)), c.values { it.scale })
        editor.scrub(0.0)
        editor.scrubEnd()
        assertEquals(before, c.store.document)
        assertEquals(emptyList(), c.store.undoHistoryLabels())
    }

    @Test
    fun `an element that grows from nothing still does`() {
        val c = controller(box(change("""{"scale":1}""")).copy(scale = ScaleValue.Uniform(0.0)))
        c.editor(LayoutScaleProperty).step(-10.0)
        assertEquals(listOf<ScaleValue?>(ScaleValue.Uniform(0.0), ScaleValue.Uniform(0.9)), c.values { it.scale })
    }

    // ── The other number fields ──────────────────────────────────────────────────────────────────

    private fun sizeProperty() = GridProperty(
        label = "Size", tag = "size", undoLabel = "Edit Size", keyPath = listOf("text", "size"), range = 0.0..1e6,
        read = { _, t -> t.resolved.text?.size },
        write = { v -> JsonMergePatch.nestedPatch(listOf("text", "size"), JsonPrimitive(v)) },
    )

    private fun text(size: Double?, onBuild1: String) = NodeSpec(
        id = "box",
        frame = home,
        text = TextPayload(RichTextValue.Plain("Hello"), size = size),
        builds = listOf(change(onBuild1)),
    )

    @Test
    fun `a value that a field reads and writes stops at the limit of the field on each build`() {
        val c = controller(text(20.0, """{"text":{"size":60}}"""))
        val before = c.store.document
        val editor = c.editor(sizeProperty())
        editor.scrubStart()
        editor.scrub(-30.0)
        assertEquals(listOf<Double?>(0.0, 30.0), c.values { it.text?.size })
        editor.scrub(4.0)
        assertEquals(listOf<Double?>(24.0, 64.0), c.values { it.text?.size })
        editor.scrub(0.0)
        editor.scrubEnd()
        assertEquals(before, c.store.document)
    }

    @Test
    fun `a build without a value gets none`() {
        val c = controller(text(null, """{"text":{"size":60}}"""))
        c.editor(sizeProperty()).step(1.0)
        assertEquals(listOf(null, 61.0), c.values { it.text?.size })
    }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.stepUp(c: DocumentElementInspectorController, tag: String) {
        show(c)
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true).performScrollTo()
        field.performClick()
        waitForIdle()
        field.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
    }

    @Test
    fun `an arrow on the font size changes every build`() = runComposeUiTest {
        val c = controller(text(40.0, """{"text":{"size":60}}"""))
        stepUp(c, "ciacola-doc-text-size")
        assertEquals(listOf<Double?>(41.0, 61.0), c.values { it.text?.size })
    }

    @Test
    fun `an arrow on the corner radius of a shape changes every build`() = runComposeUiTest {
        val c = controller(box(change("""{"shape":{"cornerRadius":30}}""")))
        stepUp(c, "ciacola-doc-shape-corner-radius")
        assertEquals(listOf<Double?>(1.0, 31.0), c.values { it.shape?.cornerRadius })
    }

    @Test
    fun `an arrow on the radius of a surface changes every build`() = runComposeUiTest {
        val node = text(40.0, """{"text":{"surface":{"cornerRadius":30}}}""").let {
            it.copy(text = it.text?.copy(surface = SurfaceSpec(cornerRadius = 10.0)))
        }
        val c = controller(node)
        stepUp(c, "ciacola-doc-surface-radius")
        assertEquals(listOf<Double?>(11.0, 31.0), c.values { it.text?.surface?.cornerRadius })
    }

    @Test
    fun `an arrow on the stroke width of a shape changes every build`() = runComposeUiTest {
        val red = StrokeSpec(color = "#FF0000", width = 6.0)
        val node = box(change("""{"shape":{"stroke":{"width":9}}}""")).copy(shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = red))
        val c = controller(node)
        stepUp(c, "ciacola-doc-shape-stroke-width")
        assertEquals(listOf<StrokeSpec?>(red.copy(width = 6.5), red.copy(width = 9.5)), c.values { it.shape?.stroke })
    }

    private fun connected(onBuild1: String): DocumentElementInspectorController {
        val line = NodeSpec(
            id = "line",
            connector = ConnectorPayload(from = "a", to = "b", stroke = StrokeSpec(color = "#FF0000", width = 6.0), gap = 4.0),
            builds = listOf(change(onBuild1)),
        )
        return controller(box(id = "a"), box(id = "b", frame = home.copy(x = 900.0)), line, selected = listOf("line"))
    }

    @Test
    fun `an arrow on the gap of a connector changes every build`() = runComposeUiTest {
        val c = connected("""{"connector":{"gap":10}}""")
        stepUp(c, "ciacola-doc-connector-gap")
        assertEquals(listOf<Double?>(5.0, 11.0), c.values("line") { it.connector?.gap })
    }

    @Test
    fun `an arrow on the width of a connector changes every build`() = runComposeUiTest {
        val c = connected("""{"connector":{"stroke":{"width":9}}}""")
        stepUp(c, "ciacola-doc-connector-width")
        assertEquals(listOf<Double?>(6.5, 9.5), c.values("line") { it.connector?.stroke?.width })
    }

    @Test
    fun `a drag of the X label moves every build, in one undo step`() = runComposeUiTest {
        val c = controller(box(change("""{"frame":{"x":500}}""")))
        val before = c.store.document
        show(c)
        onNodeWithTag("ciacola-scrub-label-ciacola-doc-frame-x", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(6) { moveBy(Offset(10f, 0f), delayMillis = 30) }
            release()
        }
        waitForIdle()
        val (first, second) = c.values { it.frame?.x!! }
        assertTrue(first > 100.0, "the drag moves the element")
        assertEquals(400.0, second - first)
        runOnIdle { assertOneUndoStepBackTo(before, c) }
    }

    // ── What stays as it was ─────────────────────────────────────────────────────────────────────

    @Test
    fun `a typed value is still the same on every build`() {
        val node = box(change("""{"frame":{"x":500,"w":500},"rotation":30,"scale":2}"""))
        val typed = controller(node)
        typed.editor(LayoutXProperty).commit(300.0)
        typed.editor(LayoutWProperty).commit(250.0)
        typed.editor(LayoutRotationProperty).commit(45.0)
        typed.editor(LayoutScaleProperty).commit(150.0)
        assertEquals(listOf<Double?>(300.0, 300.0), typed.values { it.frame?.x })
        assertEquals(listOf<Double?>(250.0, 250.0), typed.values { it.frame?.w })
        assertEquals(listOf(45.0, 45.0), typed.values { it.rotation })
        assertEquals(listOf<ScaleValue?>(ScaleValue.Uniform(1.5), ScaleValue.Uniform(1.5)), typed.values { it.scale })
    }

    @Test
    fun `This build still changes one build, and build 0 its own value`() {
        val node = box(change("""{"frame":{"x":500},"rotation":30}"""))
        val thisBuild = controller(node, allBuilds = false)
        thisBuild.editor(LayoutXProperty).step(1.0)
        thisBuild.editor(LayoutRotationProperty).step(1.0)
        assertEquals(listOf<Double?>(100.0, 501.0), thisBuild.values { it.frame?.x })
        assertEquals(listOf(0.0, 31.0), thisBuild.values { it.rotation })

        val firstBuild = controller(node, beat = 0)
        firstBuild.editor(LayoutXProperty).step(1.0)
        firstBuild.editor(LayoutRotationProperty).step(1.0)
        assertEquals(listOf<Double?>(101.0, 500.0), firstBuild.values { it.frame?.x })
        assertEquals(listOf(1.0, 30.0), firstBuild.values { it.rotation })
    }

    @Test
    fun `a step that changes nothing adds no undo step`() {
        // Positions are on half units, and 1000% is the largest scale.
        val c = controller(box(change("""{"frame":{"x":500},"scale":10}""")).copy(scale = ScaleValue.Uniform(10.0)))
        val before = c.store.document
        c.editor(LayoutXProperty).step(0.1)
        c.editor(LayoutScaleProperty).step(1.0)
        assertEquals(before, c.store.document)
        assertEquals(emptyList(), c.store.undoHistoryLabels())
    }
}
