package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The fix of an element outside the slide does not leave it in the safe margin, where the next check warns again. */
class LintFixSafeMarginTest {

    private fun text(frame: FrameSpec) =
        NodeSpec(id = "label", frame = frame, text = TextPayload(value = RichTextValue.Plain("Label"), size = 32.0, color = "#F5F5F5"))

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "fix-safe-margin",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s", background = Fill.Solid("#111111"), beats = listOf(BeatSpec()), nodes = listOf(node))),
    )

    /** The label after the fix of its place, and what a new check says about its place then. */
    private fun fixed(frame: FrameSpec): Pair<FrameSpec, List<DocumentLintIssue>> = runBlocking {
        val controller = DocumentDeckLintController(DeckDocumentStore(deck(text(frame)), initialLoad = DeckLoadState.Loaded))
        try {
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertTrue(controller.fixIssue(controller.allIssues.single { it.code == "STAGE_OUT_OF_BOUNDS" }), "$frame has a fix")
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            val left = controller.allIssues.filter { it.code == "STAGE_OUT_OF_BOUNDS" || it.code == "SAFE_AREA_BLEED" }
            assertNotNull(controller.store.document.slides.single().nodes.single().frame) to left
        } finally {
            controller.close()
        }
    }

    @Test
    fun `an element outside the slide is moved inside the safe margin in one step`() {
        val outside = listOf(
            FrameSpec(1800.0, 300.0, 400.0, 60.0),
            FrameSpec(-100.0, -50.0, 400.0, 60.0),
            // Below the slide, and in the margin at the left.
            FrameSpec(10.0, 1060.0, 400.0, 60.0),
            // Sizes and places between half units, some with almost no room between the margins.
            FrameSpec(-33.3, 1050.2, 400.3, 60.7),
            FrameSpec(-10.0, 300.0, 1863.5, 60.0),
            FrameSpec(90.0, 300.0, 1863.8, 60.0),
            FrameSpec(-10.0, 300.0, 1864.0, 60.0),
        )
        for (frame in outside) {
            val (moved, left) = fixed(frame)
            assertEquals(emptyList(), left.map { it.code }, "$frame moved to $moved")
        }
        assertEquals(FrameSpec(1491.0, 300.0, 400.0, 60.0), fixed(outside.first()).first)
    }

    @Test
    fun `a direction without room for the margin only gets the element inside the slide`() {
        // 1880 units fit on the slide, but not between the margins. The height does fit.
        val (moved, left) = fixed(FrameSpec(100.0, 1060.0, 1880.0, 60.0))
        assertEquals(FrameSpec(40.0, 991.0, 1880.0, 60.0), moved)
        val warning = left.single()
        assertEquals("SAFE_AREA_BLEED", warning.code)
        assertEquals(emptyList(), lintGroupModels(listOf(warning), deck(text(moved))).single().rows.single().fixes, "no fix can help")
    }

    @Test
    fun `an element that may lie in the margin only gets inside the slide`() {
        fun movedTo(node: NodeSpec, drawn: Rect): Double {
            val issue = DocumentLintIssue(
                id = "issue", code = "STAGE_OUT_OF_BOUNDS", severity = LintSeverity.Error, source = DocumentLintSource.Layout,
                slideIndex = 0, slideId = "s", nodeId = "label", title = "Issue", detail = "Issue", stageBounds = drawn,
            )
            return assertNotNull(lintFixPatch(issue, deck(node)))["frame"]!!.jsonObject["x"]!!.jsonPrimitive.double
        }
        // The check of the safe margin is only for text and code.
        val shape = NodeSpec(
            id = "label",
            frame = FrameSpec(1800.0, 300.0, 400.0, 60.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#336699")),
        )
        assertEquals(1520.0, movedTo(shape, Rect(1800f, 300f, 2200f, 360f)))
        // It leaves out text that covers the slide.
        assertEquals(0.0, movedTo(text(FrameSpec(-20.0, 0.0, 1860.0, 1080.0)), Rect(-20f, 0f, 1840f, 1080f)))
    }
}
