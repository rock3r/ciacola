package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.autofitFrameHeight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** "Shrink text to fit" scales a text area's text down at render time, and never up. */
@OptIn(ExperimentalTestApi::class)
class TextAutofitTest {

    private val doc = DeckDocument(
        id = "autofit",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = mapOf("body" to TextStyleOverride(size = 60.0, lineHeight = 80.0)),
            ),
        ),
    )

    private val long = TextPayload(
        value = RichTextValue.Plain("A scene begins with one deterministic state and ends with another."),
        style = "body",
        autofit = true,
    )

    @Test
    fun `the fitted text fits the frame and keeps as much size as it can`() = runComposeUiTest {
        setContent {}
        val fitter = documentTextFitter(doc, fontResolverHandle = null)
        val measurer = documentTextHeightMeasurer(doc, fontResolverHandle = null)
        val natural = measurer.heightAt(long, 400.0)
        assertTrue(natural > 240.0, "the text overflows a 240-unit frame, was $natural")

        val fitted = fitter.fit(long, 400.0, 240.0)
        val fittedHeight = measurer.heightAt(fitted, 400.0)
        val size = checkNotNull(fitted.size)
        assertTrue(fittedHeight <= 240.5, "the fitted text fits, was $fittedHeight")
        assertTrue(size < 60.0, "the size shrinks, was $size")
        assertEquals(80.0 / 60.0, checkNotNull(fitted.lineHeight), 0.001, "the theme line height stays in proportion")
        val oneStepLarger = fitted.copy(size = size * 1.05)
        assertTrue(measurer.heightAt(oneStepLarger, 400.0) > 240.0, "a 5% larger size would not fit")
    }

    @Test
    fun `the baseline measurer gives the fitted text that the stage draws`() = runComposeUiTest {
        setContent {}
        val baselines = documentTextBaselineMeasurer(doc, fontResolverHandle = null)
        val fitter = documentTextFitter(doc, fontResolverHandle = null)
        assertEquals(fitter.fit(long, 400.0, 240.0), baselines.fitted(long, 400.0, 240.0))
        assertSame(long, baselines.fitted(long, 400.0, 4000.0), "text that fits keeps its size")
    }

    @Test
    fun `the fit measures with the theme the text renders with, not the default theme`() = runComposeUiTest {
        setContent {}
        val twoThemes = doc.copy(
            defaultTheme = "small",
            themes = doc.themes + ("small" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to TextStyleOverride(size = 10.0)))),
        )
        assertSame(long, documentTextFitter(twoThemes, fontResolverHandle = null).fit(long, 400.0, 240.0), "small body text fits")
        val fitted = documentTextFitter(twoThemes, fontResolverHandle = null, themeName = "dark").fit(long, 400.0, 240.0)
        assertTrue(checkNotNull(fitted.size) < 60.0, "the active theme's 60-unit body text shrinks, was ${fitted.size}")
    }

    @Test
    fun `the fit measures at the render font scale`() = runComposeUiTest {
        setContent {}
        val atScale1 = documentTextFitter(doc, fontResolverHandle = null).fit(long, 400.0, 240.0)
        val fitterAtScale2 = documentTextFitter(doc, fontResolverHandle = null, density = Density(2f, fontScale = 2f))
        assertNotSame(atScale1, fitterAtScale2.fit(atScale1, 400.0, 240.0), "text that fits at font scale 1 overflows at font scale 2")
        val atScale2 = fitterAtScale2.fit(long, 400.0, 240.0)
        assertSame(atScale2, fitterAtScale2.fit(atScale2, 400.0, 240.0), "the font scale 2 fit fits at font scale 2")
        assertTrue(checkNotNull(atScale2.size) < checkNotNull(atScale1.size), "font scale 2 needs a smaller size")
    }

    @Test
    fun `text that already fits keeps its authored size`() = runComposeUiTest {
        setContent {}
        val fitter = documentTextFitter(doc, fontResolverHandle = null)
        val short = long.copy(value = RichTextValue.Plain("Short"))
        assertSame(short, fitter.fit(short, 400.0, 240.0))
    }

    @Test
    fun `runs scale with the text`() {
        val payload = TextPayload(
            value = RichTextValue.Runs(listOf(TextRun("a", size = 40.0, tracking = 2.0), TextRun("b"))),
            size = 50.0,
            autofit = true,
        )
        val scaled = payload.scaledForFit(0.5, BaseMetrics(sizeUnits = 50.0, lineHeightUnits = null, trackingUnits = null))
        val runs = (scaled.value as RichTextValue.Runs).runs
        assertEquals(25.0, scaled.size)
        assertEquals(20.0, runs[0].size)
        assertEquals(1.0, runs[0].tracking)
        assertEquals(null, runs[1].size)
    }

    @Test
    fun `only a text area with autofit on shrinks`() {
        assertTrue(long.shrinksToFit)
        assertTrue(!long.copy(autofit = null).shrinksToFit, "autofit is off when absent")
        assertTrue(!long.copy(layout = TextLayouts.BOX).shrinksToFit, "a text box hugs its text and never shrinks")
        val node = NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 240.0), text = long)
        assertEquals(240.0, node.autofitFrameHeight)
        assertEquals(null, node.copy(text = long.copy(autofit = false)).autofitFrameHeight)
    }

    private fun RenderedFrame.inkRows(): IntRange? {
        var first = -1
        var last = -1
        for (y in 0 until height) {
            if ((0 until width).any { x -> pixelRgba(x, y)[0] > 128 }) {
                if (first < 0) first = y
                last = y
            }
        }
        return if (first < 0) null else first..last
    }

    @Test
    fun `a change build that makes the frame taller refits the text while it plays`() {
        fun during(fraction: Float): IntRange {
            val text = long.copy(style = null, size = 60.0, color = "#FFFFFF")
            val node = NodeSpec(
                id = "t",
                frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 120.0),
                text = text,
                builds = listOf(
                    Build.Change(
                        beat = 1,
                        durationMs = 400,
                        curve = Curve.Linear,
                        set = buildJsonObject { putJsonObject("frame") { put("h", 380.0) } },
                    ),
                ),
            )
            val slide = SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
            return DocumentStageHarness(
                DeckDocument(id = "autofit-change", stage = compactStage(480, 400), slides = listOf(slide)),
            ).use { h ->
                h.settle(4)
                h.seekSegment(h.valueStateIndex(0, 0), fraction)
            }.inkRows()!!
        }
        val before = during(0f)
        val late = during(0.9f)
        assertTrue(before.last <= 122, "before the build the text fits the short frame, was $before")
        assertTrue(late.last > 200, "the text grows with the frame before the step settles, was $late")
    }

    @Test
    fun `an overflowing text area with autofit renders inside its frame`() {
        fun render(autofit: Boolean?): IntRange? {
            val text = long.copy(style = null, size = 60.0, color = "#FFFFFF", autofit = autofit)
            val node = NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 120.0), text = text)
            val slide = SlideSpec(id = "a", background = Fill.Solid("#000000"), nodes = listOf(node))
            val frame = DocumentStageHarness(
                DeckDocument(id = "autofit-render", stage = compactStage(480, 400), slides = listOf(slide)),
            ).use { it.settle(4) }
            var first = -1
            var last = -1
            for (y in 0 until frame.height) {
                if ((0 until frame.width).any { x -> frame.pixelRgba(x, y)[0] > 128 }) {
                    if (first < 0) first = y
                    last = y
                }
            }
            return if (first < 0) null else first..last
        }
        val off = render(null)!!
        val on = render(true)!!
        assertTrue(off.last > 130, "without autofit the text runs past the frame, was $off")
        assertTrue(on.last <= 122, "with autofit the text fits the frame, was $on")
    }
}
