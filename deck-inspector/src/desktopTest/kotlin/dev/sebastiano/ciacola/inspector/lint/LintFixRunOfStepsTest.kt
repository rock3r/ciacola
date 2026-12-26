package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * An element that is wrong on several steps has a finding on each of them. The fix of any of these goes to
 * the step where the problem starts, so the earlier steps are not left wrong and nothing moves in between.
 */
class LintFixRunOfStepsTest {

    private val outside = "STAGE_OUT_OF_BOUNDS"
    private val solid = Fill.Solid("#111111")

    private fun text(frame: FrameSpec, vararg builds: Build, id: String = "label", color: String = "#F5F5F5") = NodeSpec(
        id = id,
        frame = frame,
        text = TextPayload(value = RichTextValue.Plain("Label"), size = 32.0, color = color),
        builds = builds.toList(),
    )

    private val offSlide = FrameSpec(1800.0, 300.0, 400.0, 60.0)

    private fun moveTo(beat: Int, x: Double? = null, y: Double? = null) = Build.Change(
        beat = beat,
        set = buildJsonObject {
            putJsonObject("frame") {
                if (x != null) put("x", x)
                if (y != null) put("y", y)
            }
        },
    )

    /** Checks a slide of three steps with [nodes], and runs [block] with the controller. */
    private fun checked(vararg nodes: NodeSpec, background: Fill = solid, block: suspend DocumentDeckLintController.() -> Unit) = runBlocking {
        val document = DeckDocument(
            id = "fix-run-of-steps",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111111", "foreground" to "#F5F5F5"))),
            slides = listOf(SlideSpec(id = "s", background = background, beats = List(3) { BeatSpec() }, nodes = nodes.toList())),
        )
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        try {
            controller.check()
            controller.block()
        } finally {
            controller.close()
        }
    }

    private suspend fun DocumentDeckLintController.check() {
        lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
    }

    private fun DocumentDeckLintController.stepsWith(code: String): List<Int> =
        allIssues.filter { it.code == code && it.nodeId == "label" }.map { it.beatIndex }.sorted()

    private fun DocumentDeckLintController.fix(code: String, beat: Int): Boolean =
        fixIssue(allIssues.single { it.code == code && it.nodeId == "label" && it.beatIndex == beat })

    private val DocumentDeckLintController.label: NodeSpec
        get() = assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, "label"))

    private fun DocumentDeckLintController.frameAt(beat: Int) = JsonMergePatch.resolveNodeAtBeat(label, beat).frame

    private fun DocumentDeckLintController.colorAt(beat: Int) = JsonMergePatch.resolveNodeAtBeat(label, beat).text?.color

    @Test
    fun `the fix on the last step corrects an element that is outside on all steps`() = checked(text(offSlide)) {
        val before = store.document
        assertEquals(listOf(0, 1, 2), stepsWith(outside))

        assertTrue(fix(outside, beat = 2))
        assertEquals(emptyList(), label.builds, "no step moves the element")
        assertEquals(1491.0, label.frame?.x)
        assertEquals(emptyList(), stepsWith(outside), "the rows of the other steps go too")

        check()
        assertEquals(emptyList(), stepsWith(outside))
        store.undo()
        assertEquals(before, store.document, "the fix is one undo step")
    }

    @Test
    fun `the fix on the last step corrects text that is hard to read on all steps`() =
        checked(text(FrameSpec(200.0, 300.0, 400.0, 60.0), color = "#222222")) {
            assertTrue(fix("LOW_CONTRAST", beat = 2))
            assertEquals(emptyList(), label.builds, "no step changes the color")
            assertEquals("foreground", label.text?.color)
            check()
            assertEquals(emptyList(), stepsWith("LOW_CONTRAST"))
        }

    @Test
    fun `the change that moved an element outside is corrected from a later step`() {
        val start = FrameSpec(200.0, 300.0, 400.0, 60.0)
        checked(text(start, moveTo(1, x = 1800.0))) {
            assertEquals(listOf(1, 2), stepsWith(outside))
            assertTrue(fix(outside, beat = 2))
            assertEquals(start, label.frame, "the step before the change stays")
            assertEquals(1, label.builds.size, "the change is edited, not doubled")
            assertEquals(1491.0, frameAt(1)?.x)
            assertEquals(1491.0, frameAt(2)?.x)
        }
    }

    @Test
    fun `a change of something else in between does not matter`() {
        val fades = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.8) })
        val lower = moveTo(1, y = 500.0)
        for (change in listOf(fades, lower)) {
            checked(text(offSlide, change)) {
                assertTrue(fix(outside, beat = 2))
                assertEquals(listOf<Build>(change), label.builds)
                assertEquals(1491.0, label.frame?.x)
                assertEquals(300.0, label.frame?.y)
                assertEquals(if (change === lower) 500.0 else 300.0, frameAt(2)?.y)
                check()
                assertEquals(emptyList(), stepsWith(outside))
            }
        }
    }

    @Test
    fun `the fix starts at the last change of the place and leaves the steps before it`() = checked(text(offSlide, moveTo(1, x = 1700.0))) {
        assertTrue(fix(outside, beat = 2))
        assertEquals(offSlide, label.frame)
        assertEquals(1, label.builds.size)
        assertEquals(1491.0, frameAt(1)?.x)
        assertEquals(listOf(0), stepsWith(outside), "the first step still has its own problem")
        check()
        assertEquals(listOf(0), stepsWith(outside))
    }

    @Test
    fun `a change on the first step is corrected on the first step`() = checked(text(FrameSpec(200.0, 300.0, 400.0, 60.0), moveTo(0, x = 1800.0))) {
        assertTrue(fix(outside, beat = 2))
        assertEquals(listOf(1491.0, 1491.0, 1491.0), (0..2).map { frameAt(it)?.x })
        assertTrue(label.builds.none { it.beat > 0 })
    }

    @Test
    fun `an element that leaves and comes back is corrected for that visit only`() {
        val visits = arrayOf<Build>(
            Build.Enter(beat = 0, effect = "appear"),
            Build.Exit(beat = 1, effect = "disappear"),
            Build.Enter(beat = 2, effect = "appear"),
        )
        checked(text(offSlide, *visits)) {
            assertEquals(listOf(0, 2), stepsWith(outside))
            assertTrue(fix(outside, beat = 2))
            assertEquals(1800.0, frameAt(0)?.x)
            assertEquals(1491.0, frameAt(2)?.x)
            assertEquals(listOf(0), stepsWith(outside))
        }
    }

    @Test
    fun `an element whose group moves gets the fix of its own step`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 600.0, h = 400.0),
            stack = ContainerPayload(children = listOf(text(FrameSpec(1600.0, 100.0, 400.0, 60.0)))),
            builds = listOf(moveTo(2, x = 300.0)),
        )
        checked(group) {
            assertEquals(listOf(0, 1, 2), stepsWith(outside))
            assertTrue(fix(outside, beat = 2))
            assertEquals(1600.0, frameAt(1)?.x, "the group is at another place on this step")
            assertEquals(1191.0, frameAt(2)?.x)

            assertTrue(fix(outside, beat = 1))
            assertEquals(1291.0, label.frame?.x)
            assertEquals(1191.0, frameAt(2)?.x)
            check()
            assertEquals(emptyList(), stepsWith(outside))
        }
    }

    @Test
    fun `text that gets hard to read when its background leaves keeps its color before that`() {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(x = 100.0, y = 200.0, w = 800.0, h = 300.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
            builds = listOf(Build.Exit(beat = 1, effect = "disappear")),
        )
        checked(card, text(FrameSpec(200.0, 300.0, 400.0, 60.0), color = "#222222")) {
            assertEquals(listOf(1, 2), stepsWith("LOW_CONTRAST"))
            assertTrue(fix("LOW_CONTRAST", beat = 2))
            assertEquals(listOf<String?>("#222222", "foreground", "foreground"), (0..2).map { colorAt(it) })
            check()
            assertEquals(emptyList(), stepsWith("LOW_CONTRAST"))
        }
    }

    @Test
    fun `the fix waits for a new check when an earlier step needs a new picture`() {
        // On a gradient, the check reads the colors from a picture. The other text is there on the first step only.
        val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818"))))
        val other = text(FrameSpec(200.0, 800.0, 400.0, 60.0), Build.Exit(beat = 1, effect = "disappear"), id = "other", color = "#141414")
        checked(other, text(FrameSpec(200.0, 300.0, 400.0, 60.0), color = "#222222"), background = gradient) {
            assertEquals(listOf(0, 1, 2), stepsWith("LOW_CONTRAST"))
            store.edit("Edit") { deck -> DocumentThemeResolver.updateNodeInSlide(deck, "s", "other") { it.copy(frame = it.frame?.copy(y = 300.0)) } }
            val edited = store.document
            assertFalse(fix("LOW_CONTRAST", beat = 2), "where the problem starts is not known")
            assertEquals(edited, store.document)

            check()
            assertTrue(fix("LOW_CONTRAST", beat = 2))
            assertEquals(emptyList(), label.builds)
            assertEquals("foreground", label.text?.color)
        }
    }
}
