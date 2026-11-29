package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.text.v2.AxisVariationCache
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * End-to-end verification of variable font axis animation through the document renderer:
 * pixel changes across axis sweeps, frame identity between forward play, scrubbing and video
 * frames, bounded typeface caches over long scrubs, and reduced motion settling.
 */
class VariableAxisVerificationTest {

    @BeforeTest
    fun setUp() = AxisVariationCache.clearForTests()

    @AfterTest
    fun tearDown() = AxisVariationCache.clearForTests()

    private val roboto = DeckFontDeclaration(family = "Roboto", src = "Roboto-VariableFont_wdth_wght.ttf", variable = true)
    private val googleSans = DeckFontDeclaration(
        family = "Google Sans",
        src = "GoogleSans-VariableFont_GRAD_opsz_wght.ttf",
        variable = true,
    )

    private fun axisDoc(
        font: DeckFontDeclaration,
        axes: Map<String, Double>,
        builds: List<Build>,
        beats: Int = builds.maxOf { it.beat } + 1,
    ) = DeckDocument(
        id = "axis-verification",
        stage = compactStage(420, 160),
        fonts = listOf(font),
        slides = listOf(
            SlideSpec(
                id = "s0",
                background = Fill.Solid("#0B1020"),
                beats = List(beats) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "word",
                        frame = FrameSpec(x = 20.0, y = 30.0, w = 380.0, h = 100.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("Variable"),
                            font = font.family,
                            size = 64.0,
                            color = "#F8FAFC",
                            axes = axes,
                        ),
                        builds = builds,
                    ),
                ),
            ),
        ),
    )

    private fun axisWave(beat: Int, axis: String, amplitude: Double, durationMs: Int = 1200) = Build.Emphasis(
        beat = beat,
        effect = MotionPresetDeclarations.AXIS_WAVE,
        args = mapOf(
            "axis" to JsonPrimitive(axis),
            "amplitude" to JsonPrimitive(amplitude),
            "cycles" to JsonPrimitive(1),
            "phasePerPiece" to JsonPrimitive(0.1),
        ),
        by = DeliveryBy.Character,
        durationMs = durationMs,
        curve = Curve.Linear,
    )

    private fun axisChange(beat: Int, targets: Map<String, Double>, durationMs: Int = 1200) = Build.Change(
        beat = beat,
        durationMs = durationMs,
        curve = Curve.Linear,
        set = buildJsonObject {
            putJsonObject("text") {
                putJsonObject("axes") { targets.forEach { (tag, value) -> put(tag, value) } }
            }
        },
    )

    private fun config(reducedMotion: Boolean = false) =
        DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = reducedMotion)

    private fun changedPixels(a: RenderedFrame, b: RenderedFrame): Int = diffFrames(a, b).differingPixels

    @Test
    fun `axis wave frames match across forward play, cold seek, reverse scrub and video frames`() {
        val doc = axisDoc(roboto, mapOf("wght" to 400.0), listOf(axisWave(beat = 1, axis = "wght", amplitude = 300.0)))
        // 1200 ms segment: video frame k at 60 fps lands on canonical fraction k / 72.
        val videoFractions = listOf(9, 18, 31, 45, 60).map { it / 72f }
        val presentFrames = DocumentStageHarness(doc, initialConfig = config()).use { h ->
            val beat0 = h.valueStateIndex(0, 0)
            val rest = h.jumpAndSettle(Storyboard.Index(0, 0))
            val (played, effNanos) = h.advanceAndCaptureAt(AdvanceDirection.Forward, targetCanonicalFraction = 0.25f)
            assertEquals(1_200_000_000L, effNanos, "axisWave segment duration")

            val cold = h.seekSegment(beat0, 0.25f, rebuildScene = true)
            assertFramesEqual(played, cold, "forward play != cold seek at p=0.25")
            assertTrue(changedPixels(rest, cold) > 50, "The wave must visibly change the glyphs mid-sweep")

            h.seekSegment(beat0, 0.9f, rebuildScene = false)
            val reverse = h.seekSegment(beat0, 0.25f, rebuildScene = false)
            assertFramesEqual(played, reverse, "forward play != reverse in-place scrub at p=0.25")

            // Descending then ascending scrubs land on the same frames as cold seeks.
            val descending = videoFractions.reversed().associateWith { h.seekSegment(beat0, it, rebuildScene = false) }
            videoFractions.map { f ->
                val coldAtF = h.seekSegment(beat0, f, rebuildScene = true)
                assertFramesEqual(coldAtF, descending.getValue(f), "descending scrub != cold seek at p=$f")
                assertFramesEqual(coldAtF, h.seekSegment(beat0, f, rebuildScene = false), "ascending scrub != cold seek at p=$f")
                coldAtF
            }
        }
        DocumentStageHarness(doc, initialConfig = config(), purpose = RenderPurpose.Video).use { v ->
            val beat0 = v.valueStateIndex(0, 0)
            videoFractions.zip(presentFrames).forEach { (f, expected) ->
                assertFramesEqual(expected, v.seekSegment(beat0, f, rebuildScene = true), "video frame != present frame at p=$f")
            }
        }
    }

    @Test
    fun `change sweeps on wght, wdth and GRAD change pixels and match their video frames`() {
        data class Sweep(val font: DeckFontDeclaration, val tag: String, val from: Double, val to: Double, val minChanged: Int)
        val sweeps = listOf(
            Sweep(roboto, "wght", 100.0, 900.0, minChanged = 200),
            Sweep(roboto, "wdth", 75.0, 100.0, minChanged = 200),
            Sweep(googleSans, "GRAD", -50.0, 200.0, minChanged = 1),
        )
        for (sweep in sweeps) {
            val doc = axisDoc(sweep.font, mapOf(sweep.tag to sweep.from), listOf(axisChange(beat = 1, targets = mapOf(sweep.tag to sweep.to))))
            val mid = DocumentStageHarness(doc, initialConfig = config()).use { h ->
                val start = h.jumpAndSettle(Storyboard.Index(0, 0))
                val mid = h.seekSegment(h.valueStateIndex(0, 0), 0.5f, rebuildScene = true)
                val end = h.jumpAndSettle(Storyboard.Index(0, 1))
                val startToMid = changedPixels(start, mid)
                val midToEnd = changedPixels(mid, end)
                assertTrue(startToMid >= sweep.minChanged, "${sweep.tag}: start -> mid changed only $startToMid pixels")
                assertTrue(midToEnd >= sweep.minChanged, "${sweep.tag}: mid -> end changed only $midToEnd pixels")
                mid
            }
            DocumentStageHarness(doc, initialConfig = config(), purpose = RenderPurpose.Video).use { v ->
                assertFramesEqual(mid, v.seekSegment(v.valueStateIndex(0, 0), 0.5f), "${sweep.tag}: video mid frame != present mid frame")
            }
        }
    }

    @Test
    fun `typeface caches stay bounded over more than a thousand scrubbed frames`() {
        val doc = axisDoc(
            roboto,
            mapOf("wght" to 400.0, "wdth" to 100.0),
            listOf(
                axisWave(beat = 1, axis = "wght", amplitude = 350.0),
                axisChange(beat = 2, targets = mapOf("wght" to 850.0, "wdth" to 75.0)),
            ),
        )
        val resolver = assertNotNull(createDocumentFontResolver(doc, bundledFontsDirPath()))
        val nativeBound = AxisVariationCache.CAPACITY + AxisVariationCache.RETIRED_LIMIT
        DocumentStageHarness(doc, initialConfig = config()).use { h ->
            val beat0 = h.valueStateIndex(0, 0)
            val beat1 = h.valueStateIndex(0, 1)
            val positions = 600
            var peakNative = 0
            var peakFamilies = 0
            repeat(2) { pass ->
                for (i in 0 until positions) {
                    // Alternate directions per pass so both forward and reverse scrubs are covered.
                    val f = (if (pass == 0) i else positions - 1 - i) / (positions - 1f)
                    h.seekSegment(beat0, f, rebuildScene = false)
                    h.seekSegment(beat1, f, rebuildScene = false)
                    peakNative = maxOf(peakNative, AxisVariationCache.liveCount)
                    peakFamilies = maxOf(peakFamilies, resolver.axisFamilyCacheSize)
                }
            }
            assertTrue(peakNative > 0, "The wave must draw through axis typeface clones")
            assertTrue(peakNative <= nativeBound, "Live axis clones peaked at $peakNative (bound $nativeBound)")
            assertTrue(peakFamilies > 0, "The change build must derive axis families")
            assertTrue(
                peakFamilies <= DeckFontResolver.MAX_AXIS_FAMILIES,
                "Axis families peaked at $peakFamilies (bound ${DeckFontResolver.MAX_AXIS_FAMILIES})",
            )
        }
    }

    @Test
    fun `reduced motion settles axis builds without per-frame typeface churn`() {
        // The wave runs on a node visible from the start; the entrance is a second node, so the
        // wave frames are not hidden behind it.
        val waveDoc = axisDoc(roboto, mapOf("wght" to 400.0), listOf(axisWave(beat = 1, axis = "wght", amplitude = 300.0)), beats = 3)
        val waveSlide = waveDoc.slides.single()
        val wave = waveSlide.nodes.single()
        val rise = wave.copy(
            id = "rise",
            frame = wave.frame?.copy(y = 115.0),
            text = wave.text?.copy(value = RichTextValue.Plain("Rises")),
            builds = listOf(
                Build.Enter(
                    beat = 2,
                    effect = MotionPresetDeclarations.AXIS_RISE,
                    by = DeliveryBy.Character,
                    durationMs = 900,
                    curve = Curve.Linear,
                ),
            ),
        )
        val doc = waveDoc.copy(
            stage = compactStage(420, 230),
            slides = listOf(waveSlide.copy(nodes = listOf(wave.copy(frame = wave.frame?.copy(y = 0.0)), rise))),
        )
        val fullMotionEnd = DocumentStageHarness(doc, initialConfig = config(reducedMotion = false)).use { h ->
            h.jumpAndSettle(Storyboard.Index(0, 2))
        }
        AxisVariationCache.clearForTests()
        DocumentStageHarness(doc, initialConfig = config(reducedMotion = true)).use { h ->
            val rest = h.jumpAndSettle(Storyboard.Index(0, 0))
            assertTrue(rest.countNonMatchingPixels(0x0B, 0x10, 0x20, tolerance = 8) > 200, "The waving text must be visible at rest")
            val beat0 = h.valueStateIndex(0, 0)
            for (f in listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)) {
                assertFramesEqual(rest, h.seekSegment(beat0, f, rebuildScene = true), "Reduced-motion axisWave must hold the rest frame at p=$f")
            }
            h.seekSegment(h.valueStateIndex(0, 1), 0.5f, rebuildScene = true)
            val end = h.jumpAndSettle(Storyboard.Index(0, 2))
            assertFramesEqual(fullMotionEnd, end, "Reduced motion must settle on the same final frame")
            repeat(5) { assertFramesEqual(end, h.renderStep(), "Settled frame must not change while idle") }
            assertEquals(0, AxisVariationCache.liveCount, "Reduced motion must not clone axis typefaces")
        }
    }
}
