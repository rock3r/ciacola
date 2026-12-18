package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A specimen shader that compiles as SkSL but that the GPU cannot draw shows up as an error in the
 * deck check, named by its specimen, without its source.
 */
class ShaderGpuDrawIssueTest {

    private companion object {
        /** Draws on every backend. */
        const val GOOD = "half4 main(float2 p) { return half4(half(fract(p.x / 4.0)), 0.3, 0.6, 1.0); }"

        /** Outputs exactly the probe's first background color, so only the second draw tells. */
        const val FIRST_BACKGROUND_COLOR = "half4 main(float2 p) { return half4(19.0 / 255.0, 87.0 / 255.0, 155.0 / 255.0, 1.0); }"

        /**
         * A local variable named `thread`, a Metal reserved word, in a function that Skia does not
         * inline (two callers and an early return), as in the plaid starfield shader before #729.
         * The Metal compile of such a shader fails, and an offscreen Metal surface draws nothing.
         */
        const val METAL_FAILS = """
            float stripe(float x, float w) {
                float thread = fract(x * w);
                if (thread > 0.9) { return 1.0; }
                return step(0.5, thread) * thread;
            }
            half4 main(float2 p) { return half4(half(stripe(p.x, 0.25)), half(stripe(p.y, 0.5)), 0.6, 1.0); }
        """

        /** A marker that must never reach an issue message. */
        const val SOURCE_MARKER = "sourceMarkerValue"
    }

    private val specimens = deckSpecimens {
        specimen("sample.waves", label = "Waves") {
            sksl("half4 main(float2 p) { float $SOURCE_MARKER = p.x; return half4(half($SOURCE_MARKER), 0, 0, 1); }")
            content { Box(Modifier.fillMaxSize()) }
        }
        specimen("sample.reserved", label = "Reserved") {
            sksl(METAL_FAILS)
            content { Box(Modifier.fillMaxSize()) }
        }
    }

    private fun specimenNode(id: String, ref: String) =
        NodeSpec(id = id, frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 300.0), specimen = SpecimenPayload(ref = ref))

    private val deck = DeckDocument(
        id = "shader-gpu",
        title = "Shader GPU",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
        slides = listOf(
            SlideSpec(id = "s1", title = "Waves", background = Fill.Solid("#111827"), nodes = listOf(specimenNode("waves", "sample.waves"))),
            SlideSpec(id = "s2", title = "Reserved", background = Fill.Solid("#111827"), nodes = listOf(specimenNode("reserved", "sample.reserved"))),
        ),
    )

    @Test
    fun `a dropped draw is an error on the specimen node that names the specimen and not the source`() = runBlocking {
        val engine = DocumentDeckLintEngine(specimens, shaderDrawProbe = { true })
        val report = engine.lintSingleSlide(deck, slideIndex = 0, themeNames = listOf("dark"))
        val issue = report.issues.single { it.code == SKSL_GPU_DRAW_FAILED }
        assertEquals(LintSeverity.Error, issue.severity)
        assertEquals("s1", issue.slideId)
        assertTrue("s1/waves" in issue.detail, issue.detail)
        assertTrue("The shader of 'Waves' draws nothing on Metal." in issue.detail, issue.detail)
        val sentence = plainLintSentence(issue, deck)
        assertFalse(SOURCE_MARKER in sentence || SOURCE_MARKER in issue.detail, "the issue quotes shader source: $sentence")
    }

    @Test
    fun `a shader that draws, an unknown result, and a reserved word warning add no draw error`() = runBlocking {
        for (probe in listOf(SkslDrawProbe { false }, SkslDrawProbe { null })) {
            val report = DocumentDeckLintEngine(specimens, shaderDrawProbe = probe).lintFullDeck(deck, themeNames = listOf("dark"))
            assertTrue(report.issues.none { it.code == SKSL_GPU_DRAW_FAILED }, report.issues.map { it.code }.toString())
        }
        // The reserved word has its own warning, so the dropped draw on slide 2 is not reported twice.
        val report = DocumentDeckLintEngine(specimens, shaderDrawProbe = { true }).lintFullDeck(deck, themeNames = listOf("dark"))
        assertEquals(listOf("s1"), report.issues.filter { it.code == SKSL_GPU_DRAW_FAILED }.map { it.slideId })
        assertTrue(report.issues.any { it.code == "SKSL_METAL_RESERVED_NAME" && it.slideId == "s2" })
    }

    @Test
    fun `a single slide check probes only the shaders on that slide`() = runBlocking {
        val probed = ArrayList<String>()
        val engine = DocumentDeckLintEngine(specimens, shaderDrawProbe = { sksl -> probed += sksl; false })
        engine.lintSingleSlide(deck, slideIndex = 0, themeNames = listOf("dark"))
        assertEquals(1, probed.size)
        assertTrue(SOURCE_MARKER in probed.single())
    }

    /** Runs on macOS only, where the probe draws on an offscreen Metal surface. */
    @Test
    fun `the Metal probe finds a dropped draw and passes shaders that draw`() {
        if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac")) return
        MetalSkslDrawProbe.clearForTesting()
        assertEquals(false, MetalSkslDrawProbe.dropsDraw(GOOD), "a plain shader")
        assertEquals(false, MetalSkslDrawProbe.dropsDraw(FIRST_BACKGROUND_COLOR), "a shader that outputs the first background")
        assertEquals(true, MetalSkslDrawProbe.dropsDraw(METAL_FAILS), "a shader whose Metal compile fails")
        assertEquals(null, MetalSkslDrawProbe.dropsDraw("half4 main(float2 p) { return undefinedName; }"), "invalid SkSL")
    }
}
