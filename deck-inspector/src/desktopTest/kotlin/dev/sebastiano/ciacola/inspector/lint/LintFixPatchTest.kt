package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** What the `Fix` button of an issue writes, and when it is not offered because it could not help. */
class LintFixPatchTest {

    private fun text(frame: FrameSpec?, color: String? = null) =
        NodeSpec(id = "label", frame = frame, text = TextPayload(value = RichTextValue.Plain("Label"), color = color))

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "lint-fix-patch",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
        slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#F8FAFC"), beats = listOf(BeatSpec()), nodes = listOf(node))),
    )

    /** An issue about the label, which draws at [drawn] on the slide. */
    private fun issue(code: String, drawn: Rect = Rect.Zero) = DocumentLintIssue(
        id = "issue", code = code, severity = LintSeverity.Error, source = DocumentLintSource.Layout,
        slideIndex = 0, slideId = "s1", nodeId = "label", themeName = "dark", title = "Issue", detail = "Issue", stageBounds = drawn,
    )

    private fun assertPosition(x: Double, y: Double, patch: JsonObject?) {
        val frame = assertNotNull(patch)["frame"]!!.jsonObject
        assertEquals(x, frame["x"]!!.jsonPrimitive.content.toDouble(), 0.001)
        assertEquals(y, frame["y"]!!.jsonPrimitive.content.toDouble(), 0.001)
    }

    private fun group(child: NodeSpec, scale: Double? = null, rotation: Double = 0.0) = NodeSpec(
        id = "group",
        frame = FrameSpec(x = 1200.0, y = 300.0, w = 600.0, h = 400.0),
        scale = scale?.let { ScaleValue.Uniform(it) },
        rotation = rotation,
        stack = ContainerPayload(children = listOf(child)),
    )

    @Test
    fun `the fix moves an element in a scaled container by the distance it is off the slide`() {
        val child = text(FrameSpec(x = 940.0, y = 100.0, w = 400.0, h = 60.0))
        // 100 units too far right on the slide are 200 units in a container at half size.
        val patch = lintFixPatch(issue("STAGE_OUT_OF_BOUNDS", Rect(1820f, 450f, 2020f, 480f)), deck(group(child, scale = 0.5)))
        assertPosition(740.0, 100.0, patch)
    }

    @Test
    fun `the fix moves an element in a turned container back towards the slide`() {
        val child = text(FrameSpec(x = 100.0, y = -300.0, w = 200.0, h = 60.0))
        // In a container turned a quarter to the right, down in the container is left on the slide.
        val patch = lintFixPatch(issue("STAGE_OUT_OF_BOUNDS", Rect(1940f, 300f, 2000f, 500f)), deck(group(child, rotation = 90.0)))
        assertPosition(100.0, -220.0, patch)
    }

    @Test
    fun `an element in a container scaled to nothing has no fix`() {
        val child = text(FrameSpec(x = 700.0, y = 100.0, w = 400.0, h = 60.0))
        assertNull(lintFixPatch(issue("STAGE_OUT_OF_BOUNDS", Rect(1930f, 500f, 1931f, 501f)), deck(group(child, scale = 0.0))))
    }

    @Test
    fun `text as wide as the slide is not pushed off it to reach the safe margin`() {
        val document = deck(text(FrameSpec(x = 0.0, y = 500.0, w = 1920.0, h = 80.0)))
        assertNull(lintFixPatch(issue("SAFE_AREA_BLEED", Rect(0f, 500f, 1920f, 580f)), document))
    }

    @Test
    fun `text larger than the slide has no fix that moves it`() {
        val document = deck(text(FrameSpec(x = 0.0, y = 500.0, w = 2400.0, h = 80.0)))
        assertNull(lintFixPatch(issue("STAGE_OUT_OF_BOUNDS", Rect(0f, 500f, 2400f, 580f)), document))
    }

    @Test
    fun `text that just fits between the safe margins is centred between them`() {
        val document = deck(text(FrameSpec(x = 0.0, y = 500.0, w = 1864.0, h = 80.0)))
        assertPosition(28.0, 500.0, lintFixPatch(issue("SAFE_AREA_BLEED", Rect(0f, 500f, 1864f, 580f)), document))
    }

    @Test
    fun `an element with only an x moves from y 0`() {
        // Without a y it sits at 0, and its drawn top is at -170 because it is turned.
        val node = text(FrameSpec(x = 1700.0, w = 400.0, h = 60.0)).copy(rotation = -90.0)
        val patch = lintFixPatch(issue("STAGE_OUT_OF_BOUNDS", Rect(1870f, -170f, 1930f, 230f)), deck(node))
        assertPosition(1690.0, 170.0, patch)
    }

    @Test
    fun `an aligned element is fixed only when its drawn box is its position`() {
        val aligned = text(FrameSpec(w = 400.0, h = 60.0)).copy(align = "centerEnd")
        val atEdge = issue("SAFE_AREA_BLEED", Rect(1520f, 510f, 1920f, 570f))
        assertPosition(1491.0, 510.0, lintFixPatch(atEdge, deck(aligned)))
        // At twice the size, the drawn corner is not where the frame starts.
        val offSlide = issue("STAGE_OUT_OF_BOUNDS", Rect(1320f, 480f, 2120f, 600f))
        assertNull(lintFixPatch(offSlide, deck(aligned.copy(scale = ScaleValue.Uniform(2.0)))))
    }

    @Test
    fun `the contrast fix is for text that is not in the foreground color yet`() {
        val lowContrast = issue("LOW_CONTRAST")
        assertNotNull(lintFixPatch(lowContrast, deck(text(FrameSpec(100.0, 100.0), color = "#E5E7EB"))))
        assertNull(lintFixPatch(lowContrast, deck(text(FrameSpec(100.0, 100.0), color = "foreground"))))
        assertNull(lintFixPatch(lowContrast, deck(text(FrameSpec(100.0, 100.0), color = "#F8FAFC"))))
    }

    @Test
    fun `the row of an issue offers no fix that changes nothing`() {
        val drawn = Rect(1800f, 300f, 2000f, 360f)
        val inRow = NodeSpec(
            id = "row",
            frame = FrameSpec(x = 1800.0, y = 300.0),
            row = ContainerPayload(children = listOf(text(FrameSpec(w = 200.0, h = 60.0)))),
        )
        val onSlide = text(FrameSpec(x = 1800.0, y = 300.0, w = 200.0, h = 60.0))
        fun row(node: NodeSpec) = lintGroupModels(listOf(issue("STAGE_OUT_OF_BOUNDS", drawn)), deck(node)).single().rows.single()

        assertEquals(emptyList(), row(inRow).fixes)
        assertNull(row(inRow).fixDescription)
        assertEquals(listOf(DEFAULT_LINT_FIX), row(onSlide).fixes.map { it.id })
        assertNotNull(row(onSlide).fixDescription)
    }
}
