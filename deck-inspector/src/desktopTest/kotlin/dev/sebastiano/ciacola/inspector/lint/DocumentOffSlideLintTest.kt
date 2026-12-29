package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The deck check warns about a chart, table, image or shape only when nobody ever sees it. */
class DocumentOffSlideLintTest {

    /** Left of the slide, 100 units from its edge. */
    private val off = FrameSpec(-700.0, 300.0, 600.0, 400.0)
    private val on = off.copy(x = 200.0)

    private fun shape(id: String = "shape", frame: FrameSpec = off, vararg builds: Build) = NodeSpec(
        id = id,
        frame = frame,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#336699")),
        builds = builds.toList(),
    )

    private fun group(vararg children: NodeSpec, frame: FrameSpec = FrameSpec(0.0, 0.0, 1920.0, 1080.0), builds: List<Build> = emptyList()) =
        NodeSpec(id = "group", frame = frame, stack = ContainerPayload(children = children.toList()), builds = builds)

    private fun change(step: Int, path: String? = null, set: JsonObjectBuilder.() -> Unit) =
        Build.Change(beat = step, set = buildJsonObject(set), path = path)

    private fun moveTo(step: Int, x: Double) = change(step) { putJsonObject("frame") { put("x", x) } }

    private fun slide(vararg nodes: NodeSpec, id: String = "s", steps: Int = 1, transition: TransitionSpec? = null) =
        SlideSpec(id = id, beats = List(steps) { BeatSpec() }, nodes = nodes.toList(), transition = transition)

    private fun deck(vararg slides: SlideSpec, theme: DeckThemeSpec = DeckThemeSpec(preset = "stageDark")) =
        DeckDocument(id = "off-slide", defaultTheme = "dark", themes = mapOf("dark" to theme), slides = slides.toList())

    private fun check(document: DeckDocument): List<DocumentLintIssue> =
        runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(document).issues } }.filter { it.code == DocumentOffSlideLint.CODE }

    /** The slide and the element of each warning. */
    private fun warnings(vararg slides: SlideSpec): List<Pair<String, String?>> = check(deck(*slides)).map { it.slideId to it.nodeId }

    private fun assertNoWarning(vararg slides: SlideSpec) = assertEquals(emptyList(), warnings(*slides))

    @Test
    fun `a chart, a table, an image and a shape off the slide each get one warning for all steps`() {
        val chart = NodeSpec(
            id = "chart",
            frame = off,
            chart = ChartPayload(categories = listOf("A", "B"), series = listOf(ChartSeries("One", listOf(1.0, 2.0)))),
        )
        val table = NodeSpec(id = "table", frame = FrameSpec(2000.0, 100.0, 600.0, 300.0), table = TablePayload(rows = listOf(listOf("A", "B"), listOf("1", "2"))))
        val image = NodeSpec(id = "image", frame = FrameSpec(100.0, -500.0, 400.0, 300.0), image = ImagePayload(src = "picture.png"))
        val shape = shape(frame = FrameSpec(100.0, 1200.0, 400.0, 300.0))
        val document = deck(slide(chart, table, image, shape, steps = 3))
        val issues = check(document)
        assertEquals(listOf("chart", "image", "shape", "table"), issues.mapNotNull { it.nodeId }.sorted())
        assertTrue(issues.all { it.severity == LintSeverity.Warning && it.source == DocumentLintSource.Layout && it.beatIndex == 0 })
        val named = document.copy(slides = listOf(slide(shape.copy(name = "Box"))))
        assertEquals("“Box” is completely off the slide, so nobody sees it.", plainLintSentence(check(named).single(), named))
    }

    @Test
    fun `an element that is partly on the slide gets no warning`() = assertNoWarning(slide(shape(frame = off.copy(x = -599.0))))

    @Test
    fun `a change, a motion path or a build that brings the element onto the slide gives no warning`() {
        assertNoWarning(slide(shape(builds = arrayOf(moveTo(1, 200.0))), steps = 2))
        // It passes over the slide between two steps, from one side to the other or along a path.
        assertNoWarning(slide(shape(builds = arrayOf(moveTo(1, 2000.0))), steps = 2))
        val along = change(1, path = "M 0 0 L 900 0 L 0 0") { putJsonObject("frame") { put("x", -700.0) } }
        assertNoWarning(slide(shape(builds = arrayOf(along)), steps = 2))
        assertNoWarning(slide(shape(builds = arrayOf(Build.Enter(beat = 1, effect = "moveIn", direction = "left"))), steps = 2))
        assertNoWarning(slide(shape(builds = arrayOf(Build.Emphasis(beat = 1, effect = "pulse"))), steps = 2))
    }

    @Test
    fun `an element that comes onto the slide while it leaves or fades gives no warning`() {
        val leaves = arrayOf(moveTo(1, 200.0), Build.Exit(beat = 1, effect = "dissolve"))
        assertNoWarning(slide(shape(builds = leaves), steps = 2))
        val fades = change(1) {
            put("opacity", 0.0)
            putJsonObject("frame") { put("x", 200.0) }
        }
        assertNoWarning(slide(shape(builds = arrayOf(fades)), steps = 2))
    }

    @Test
    fun `builds that keep the element off the slide do not hide the warning`() {
        val builds = arrayOf(Build.Enter(beat = 1, effect = "dissolve"), change(2) { putJsonObject("frame") { put("y", 350.0) } })
        val issue = check(deck(slide(shape(builds = builds), steps = 3))).single()
        assertEquals(1, issue.beatIndex, "the first step that shows it")
    }

    @Test
    fun `a Magic Move pair gives no warning, by id or by match key`() {
        val magicMove = TransitionSpec(type = TransitionType.MagicMove)
        assertNoWarning(slide(shape(), id = "a", transition = magicMove), slide(shape(frame = on), id = "b"))
        assertNoWarning(slide(shape(frame = on), id = "a", transition = magicMove), slide(shape(), id = "b"))
        val from = shape(id = "one").copy(match = "box")
        val to = shape(id = "two", frame = on).copy(match = "box")
        assertNoWarning(slide(from, id = "a", transition = magicMove), slide(to, id = "b"))
        // Without a transition of its own, the slide uses the one of the theme.
        val theme = DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(transition = magicMove))
        assertEquals(emptyList(), check(deck(slide(shape(), id = "a"), slide(shape(frame = on), id = "b"), theme = theme)))
    }

    @Test
    fun `another transition, or no partner, does not hide the warning`() {
        val next = slide(shape(frame = on), id = "b")
        assertEquals(listOf("a" to "shape"), warnings(slide(shape(), id = "a", transition = TransitionSpec(type = TransitionType.Dissolve)), next))
        val magicMove = TransitionSpec(type = TransitionType.MagicMove)
        assertEquals(listOf("a" to "other"), warnings(slide(shape(id = "other"), id = "a", transition = magicMove), next))
        // The skipped slide does not play, so nothing moves to it.
        assertEquals(listOf("a" to "shape"), warnings(slide(shape(), id = "a", transition = magicMove), next.copy(skipped = true)))
    }

    @Test
    fun `an element that a return slide moves onto the slide gives no warning, unless that slide is skipped`() {
        val moved = buildJsonObject { putJsonObject("frame") { put("x", 200.0) } }
        val back = SlideSpec(id = "back", reprise = "a", overrides = mapOf("shape" to moved))
        assertNoWarning(slide(shape(), id = "a"), back)
        assertEquals(listOf("a" to "shape"), warnings(slide(shape(), id = "a"), back.copy(skipped = true)))
    }

    @Test
    fun `an element that a camera container shows on another step gives no warning`() {
        val beside = shape(frame = FrameSpec(2400.0, 300.0, 600.0, 400.0))
        val camera = change(1) {
            putJsonObject("offset") {
                put("x", -1920.0)
                put("y", 0.0)
            }
        }
        assertNoWarning(slide(group(beside, builds = listOf(camera)), steps = 2))
        assertEquals(listOf("s" to "shape"), warnings(slide(group(beside), steps = 2)))
    }

    @Test
    fun `an element that shows nothing gives no warning`() {
        assertNoWarning(slide(shape().copy(opacity = 0.0)))
        assertNoWarning(slide(shape().copy(shape = ShapePayload(geometry = ShapeGeometry.Rect))))
        assertNoWarning(slide(NodeSpec(id = "chart", frame = off, chart = ChartPayload())))
        assertNoWarning(slide(NodeSpec(id = "table", frame = off, table = TablePayload())))
    }

    @Test
    fun `a wide stroke that reaches the slide gives no warning`() {
        fun outlined(width: Double) = shape(frame = off.copy(x = -610.0))
            .copy(shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#336699", width = width)))
        assertNoWarning(slide(outlined(width = 40.0)))
        assertEquals(listOf("s" to "shape"), warnings(slide(outlined(width = 4.0))))
    }

    @Test
    fun `an outline that is larger than its frame counts where it is drawn`() {
        fun path(data: String) = shape().copy(shape = ShapePayload(geometry = ShapeGeometry.Path(data), fill = Fill.Solid("#336699")))
        assertNoWarning(slide(path("M 0 0 L 900 0 L 900 400 Z")))
        assertEquals(listOf("s" to "shape"), warnings(slide(path("M 0 0 L 600 0 L 600 400 Z"))))
    }

    @Test
    fun `an element that a connector or a loupe uses gives no warning`() {
        val connector = NodeSpec(id = "line", connector = ConnectorPayload(from = "shape", to = "target"))
        assertNoWarning(slide(shape(), shape(id = "target", frame = on), connector))
        val loupe = NodeSpec(id = "loupe", frame = on, loupe = LoupePayload(target = "shape"))
        assertNoWarning(slide(shape(), loupe))
    }

    @Test
    fun `a group that is off the slide gets one warning`() {
        val children = arrayOf(shape("one", FrameSpec(0.0, 0.0, 200.0, 200.0)), shape("two", FrameSpec(300.0, 0.0, 200.0, 200.0)))
        assertEquals(listOf("s" to "group"), warnings(slide(group(*children, frame = off))))
        // This group is on the slide, so each element has its own warning.
        val outside = children.map { it.copy(offset = Vec2(-800.0, 0.0)) }.toTypedArray()
        assertEquals(listOf("s" to "one", "s" to "two"), warnings(slide(group(*outside))).sortedBy { it.second })
    }

    private fun checked(document: DeckDocument): DocumentDeckLintController {
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
        return controller
    }

    private fun DocumentDeckLintController.offSlide() = allIssues.filter { it.code == DocumentOffSlideLint.CODE }

    private fun DocumentDeckLintController.editShape(change: (NodeSpec) -> NodeSpec) =
        store.edit("Edit") { DocumentThemeResolver.updateNodeInSlide(it, "s", "shape", change) }

    private fun DocumentDeckLintController.frame() = store.document.slides.first().nodes.single().frame

    @Test
    fun `the fix brings the element onto the slide`() {
        checked(deck(slide(shape(), steps = 2))).use { controller ->
            assertTrue(controller.fixIssue(controller.offSlide().single()))
            assertEquals(off.copy(x = 0.0), controller.frame())
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            assertEquals(emptyList(), controller.offSlide())
        }
    }

    @Test
    fun `the fix brings an element onto the slide that is beside the frame of its group`() {
        val beside = shape(frame = FrameSpec(-100.0, 0.0, 50.0, 50.0))
        checked(deck(slide(group(beside, frame = FrameSpec(-710.0, 300.0, 600.0, 400.0))))).use { controller ->
            val issue = controller.offSlide().single()
            assertEquals("shape", issue.nodeId)
            assertTrue(controller.fixIssue(issue))
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            assertEquals(emptyList(), controller.offSlide())
        }
    }

    @Test
    fun `there is no fix for an outline that is beside its own frame`() {
        val path = ShapePayload(geometry = ShapeGeometry.Path("M -1000 0 L -900 0 L -900 100 Z"), fill = Fill.Solid("#336699"))
        val beside = shape(frame = FrameSpec(-2000.0, 300.0, 600.0, 400.0)).copy(shape = path)
        checked(deck(slide(beside))).use { controller ->
            val issue = controller.offSlide().single()
            assertFalse(controller.fixIssue(issue), "the shape would stay off the slide")
            assertEquals(beside.frame, controller.frame())
        }
        // A group with such a shape does not get the one warning with a fix for the whole group.
        val inGroup = beside.copy(frame = FrameSpec(100.0, 0.0, 400.0, 300.0))
        assertEquals(listOf("s" to "shape"), warnings(slide(group(inGroup, frame = FrameSpec(-2000.0, 300.0, 600.0, 400.0)))))
    }

    @Test
    fun `the fix follows an edit that came after the check`() {
        checked(deck(slide(shape()))).use { controller ->
            controller.pauseForPresenting()
            controller.editShape { it.copy(frame = FrameSpec(2500.0, 300.0, 600.0, 400.0)) }
            assertTrue(controller.fixIssue(controller.offSlide().single()))
            assertEquals(FrameSpec(1320.0, 300.0, 600.0, 400.0), controller.frame())
        }
        checked(deck(slide(shape()))).use { controller ->
            controller.pauseForPresenting()
            controller.editShape { it.copy(frame = on) }
            assertFalse(controller.fixIssue(controller.offSlide().single()), "the edit solved it")
            assertEquals(on, controller.frame())
        }
    }

    @Test
    fun `the warning leaves the list when another slide brings the element onto the stage`() {
        val document = deck(slide(shape(), transition = TransitionSpec(type = TransitionType.MagicMove)), slide(shape(id = "other", frame = on), id = "next"))
        val issues = check(document)
        assertEquals(1, issues.size)
        assertEquals(issues, issues.withoutOutdated(document))
        val paired = document.copy(slides = listOf(document.slides.first(), slide(shape(frame = on), id = "next")))
        assertEquals(emptyList(), issues.withoutOutdated(paired))
    }
}
