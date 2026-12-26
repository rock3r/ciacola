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
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Where a fix writes when the element is not on the slide from the first step on. An element that was
 * wrong from the start is corrected itself, so it does not enter wrong and then move. A change that made
 * it wrong is corrected in that change, and the steps before it keep their look.
 */
class LintFixFirstStepTest {

    private val enters = Build.Enter(beat = 1, effect = "appear")

    private fun text(frame: FrameSpec, vararg builds: Build, value: String = "Label", size: Double = 24.0, color: String = "#F5F5F5") = NodeSpec(
        id = "label",
        frame = frame,
        text = TextPayload(value = RichTextValue.Plain(value), size = size, color = color),
        builds = builds.toList(),
    )

    private fun group(child: NodeSpec, vararg builds: Build) = NodeSpec(
        id = "group",
        frame = FrameSpec(x = 200.0, y = 300.0, w = 600.0, h = 400.0),
        stack = ContainerPayload(children = listOf(child)),
        builds = builds.toList(),
    )

    private fun moveTo(beat: Int, x: Double) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("frame") { put("x", x) } })

    /** The label after a check of a slide with [node], and the fix [fixId] of its only issue with [code], found on step [beat]. */
    private fun fixed(node: NodeSpec, code: String, beat: Int = 1, fixId: String? = null): NodeSpec = runBlocking {
        val document = DeckDocument(
            id = "fix-first-step",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111111", "foreground" to "#F5F5F5"))),
            slides = listOf(
                SlideSpec(id = "s", background = Fill.Solid("#111111"), beats = List(beat + 1) { BeatSpec() }, nodes = listOf(node)),
            ),
        )
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        try {
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            val issue = controller.allIssues.single { it.code == code }
            assertEquals(beat, issue.beatIndex)
            assertTrue(controller.fixIssue(issue, fixId), "the issue has a fix")
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertEquals(emptyList(), controller.allIssues.filter { it.code == code }, "a new check finds nothing")
            assertNotNull(DocumentThemeResolver.findNode(controller.store.document.slides.single().nodes, "label"))
        } finally {
            controller.close()
        }
    }

    @Test
    fun `an element that enters outside the slide is moved without an animation`() {
        val label = fixed(text(FrameSpec(1800.0, 300.0, 400.0, 60.0), enters), "STAGE_OUT_OF_BOUNDS")
        assertEquals(listOf<Build>(enters), label.builds)
        assertEquals(FrameSpec(1491.0, 300.0, 400.0, 60.0), label.frame)
    }

    @Test
    fun `text that enters in a color that is hard to read gets another color without an animation`() {
        val label = fixed(text(FrameSpec(200.0, 300.0, 400.0, 60.0), enters, color = "#222222"), "LOW_CONTRAST")
        assertEquals(listOf<Build>(enters), label.builds)
        assertEquals("foreground", label.text?.color)
    }

    @Test
    fun `text that enters too large for its frame is fitted without an animation`() {
        val heading = "A heading that runs well past the end of its second line, onto a third and a fourth"
        val node = text(FrameSpec(100.0, 100.0, 700.0, 170.0), enters, value = heading, size = 72.0)

        val asBox = fixed(node, DocumentTextOverflowLint.CODE, fixId = TextOverflowFixes.FIT_FRAME)
        assertEquals(listOf<Build>(enters), asBox.builds)
        assertEquals(TextLayouts.BOX, asBox.text?.layout)

        val smaller = fixed(node, DocumentTextOverflowLint.CODE, fixId = TextOverflowFixes.SHRINK_TEXT)
        assertEquals(listOf<Build>(enters), smaller.builds)
        assertTrue(assertNotNull(smaller.text?.size) < 72.0)
    }

    @Test
    fun `an element in a group that enters later is moved without an animation`() {
        // The label has no builds: it shows when its group does. It draws from x 1700 to 2100.
        val label = fixed(group(text(FrameSpec(1500.0, 100.0, 400.0, 60.0)), enters), "STAGE_OUT_OF_BOUNDS")
        assertEquals(emptyList(), label.builds)
        assertEquals(1291.0, label.frame?.x)
    }

    @Test
    fun `an element that a change of its opacity shows for the first time is moved without a second change`() {
        val appears = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 1.0) })
        val label = fixed(text(FrameSpec(1800.0, 300.0, 400.0, 60.0), appears).copy(opacity = 0.0), "STAGE_OUT_OF_BOUNDS")
        assertEquals(listOf<Build>(appears), label.builds)
        assertEquals(1491.0, label.frame?.x)
    }

    @Test
    fun `a change that moves an element off the slide is corrected and the step before it stays`() {
        val start = FrameSpec(200.0, 300.0, 400.0, 60.0)
        for (builds in listOf(listOf<Build>(moveTo(1, 1800.0)), listOf<Build>(enters, moveTo(1, 1800.0)))) {
            val label = fixed(text(start, *builds.toTypedArray()), "STAGE_OUT_OF_BOUNDS")
            assertEquals(start, label.frame, "the element itself is not changed")
            assertEquals(1, label.builds.count { it is Build.Change }, "the change is edited, not doubled")
            assertEquals(1491.0, JsonMergePatch.resolveNodeAtBeat(label, 1).frame?.x)
        }
    }

    @Test
    fun `an element that was right on an earlier visit keeps its place there`() {
        // The label shows inside the slide, leaves, and comes back after its group moved to the right.
        val visits = arrayOf<Build>(
            Build.Enter(beat = 0, effect = "appear"),
            Build.Exit(beat = 1, effect = "disappear"),
            Build.Enter(beat = 2, effect = "appear"),
        )
        val start = FrameSpec(20.0, 100.0, 400.0, 60.0)
        val label = fixed(group(text(start, *visits), moveTo(2, 1700.0)), "STAGE_OUT_OF_BOUNDS", beat = 2)
        assertEquals(start, JsonMergePatch.resolveNodeAtBeat(label, 0).frame)
        assertEquals(-209.0, JsonMergePatch.resolveNodeAtBeat(label, 2).frame?.x)
    }
}
