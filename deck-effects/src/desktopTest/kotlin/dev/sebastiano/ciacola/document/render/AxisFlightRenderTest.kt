package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.text.v2.AxisFlightText
import dev.sebastiano.ciacola.text.v2.AxisVariationCache
import dev.sebastiano.ciacola.text.v2.SkiaTypefaceCache
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Whole-run axis interpolation (`change` builds and Magic Move) draws from typeface clones instead
 * of deriving a font family per step ([AxisFlightText]). These tests compare every frame with the
 * live-layout path it replaces, and check that no font family is derived per step and that the
 * native typeface registries stay bounded.
 *
 * Set `CIACOLA_AXIS_FLIGHT_OUT` to a folder to also write the compared frames as PNG files.
 */
class AxisFlightRenderTest {

    @BeforeTest
    fun setUp() {
        AxisFlightText.enabled = true
        AxisFlightText.resetCountersForTests()
    }

    @AfterTest
    fun tearDown() {
        AxisFlightText.enabled = true
    }

    private val roboto = DeckFontDeclaration(family = "Roboto", src = "Roboto-VariableFont_wdth_wght.ttf", variable = true)

    private val fractions = listOf(0.05f, 0.2f, 0.37f, 0.5f, 0.71f, 0.93f)

    private fun text(
        value: String,
        axes: Map<String, Double>,
        align: String? = null,
        tracking: Double? = null,
        lineHeight: Double? = null,
        italic: Boolean? = null,
        frame: FrameSpec = FrameSpec(x = 20.0, y = 20.0, w = 560.0, h = 180.0),
        builds: List<Build> = emptyList(),
    ) = NodeSpec(
        id = "word",
        frame = frame,
        text = TextPayload(
            value = RichTextValue.Plain(value),
            font = roboto.family,
            size = 56.0,
            color = "#F8FAFC",
            axes = axes,
            align = align,
            tracking = tracking,
            lineHeight = lineHeight,
            italic = italic,
        ),
        builds = builds,
    )

    private fun axisChange(targets: Map<String, Double>, beat: Int = 1) = Build.Change(
        beat = beat,
        durationMs = 1200,
        curve = Curve.Linear,
        set = buildJsonObject {
            putJsonObject("text") { putJsonObject("axes") { targets.forEach { (tag, value) -> put(tag, value) } } }
        },
    )

    private fun changeDoc(node: NodeSpec, beats: Int = 2) = DeckDocument(
        id = "axis-flight-change",
        stage = compactStage(600, 220),
        fonts = listOf(roboto),
        slides = listOf(
            SlideSpec(id = "s0", background = Fill.Solid("#0B1020"), beats = List(beats) { BeatSpec() }, nodes = listOf(node)),
        ),
    )

    private fun magicMoveDoc(from: NodeSpec, to: NodeSpec) = DeckDocument(
        id = "axis-flight-move",
        stage = compactStage(600, 220),
        fonts = listOf(roboto),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#0B1020"),
                beats = listOf(BeatSpec()),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1200, curve = Curve.Linear),
                nodes = listOf(from),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#0B1020"), beats = listOf(BeatSpec()), nodes = listOf(to)),
        ),
    )

    private val config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath())

    /** Renders [seek] at every fraction with the clone path on, then off, and returns the diffs. */
    private fun compare(name: String, doc: DeckDocument, seek: DocumentStageHarness.(Float) -> RenderedFrame): List<FrameDiff> {
        fun render(enabled: Boolean): List<RenderedFrame> {
            AxisFlightText.enabled = enabled
            return DocumentStageHarness(doc, initialConfig = config).use { h -> fractions.map { h.seek(it) } }
        }
        AxisFlightText.resetCountersForTests()
        val after = render(enabled = true)
        assertTrue(AxisFlightText.cloneFrames > 0, "$name: the clone path must draw the interpolating frames")
        assertEquals(0L, AxisFlightText.fallbackFrames, "$name: no frame may fall back to a live layout")
        val before = render(enabled = false)
        AxisFlightText.enabled = true
        System.getenv("CIACOLA_AXIS_FLIGHT_OUT")?.let { out ->
            fractions.forEachIndexed { i, f ->
                val tag = "$name-${(f * 100).toInt()}"
                writePng(before[i], File(out, "before/$tag.png"))
                writePng(after[i], File(out, "after/$tag.png"))
            }
        }
        val diffs = before.zip(after) { b, a -> diffFrames(b, a, tolerance = 0) }
        println("axis flight parity [$name]: " + fractions.zip(diffs).joinToString { (f, d) -> "p=$f maxDelta=${d.maxChannelDelta} pixels=${d.differingPixels}" })
        return diffs
    }

    private fun assertIdentical(name: String, diffs: List<FrameDiff>) {
        fractions.zip(diffs).forEach { (f, d) ->
            assertEquals(0, d.differingPixels, "$name at p=$f differs from the live layout (max channel delta ${d.maxChannelDelta})")
        }
    }

    @Test
    fun `change build on wght draws the same pixels as the live layout`() {
        val doc = changeDoc(text("Variable", mapOf("wght" to 200.0), builds = listOf(axisChange(mapOf("wght" to 800.0)))))
        assertIdentical("change-wght", compare("change-wght", doc) { seekSegment(valueStateIndex(0, 0), it) })
    }

    @Test
    fun `change build on wdth and wght draws the same pixels as the live layout`() {
        val doc = changeDoc(
            text("Wide to narrow", mapOf("wght" to 300.0, "wdth" to 100.0), builds = listOf(axisChange(mapOf("wght" to 750.0, "wdth" to 75.0)))),
        )
        assertIdentical("change-wdth", compare("change-wdth", doc) { seekSegment(valueStateIndex(0, 0), it) })
    }

    @Test
    fun `centred multi-line text with tracking draws the same pixels as the live layout`() {
        val doc = changeDoc(
            text(
                "Axis\nchanges",
                mapOf("wght" to 900.0),
                align = "center",
                tracking = 2.0,
                builds = listOf(axisChange(mapOf("wght" to 150.0))),
            ),
        )
        assertIdentical("change-centred", compare("change-centred", doc) { seekSegment(valueStateIndex(0, 0), it) })
    }

    @Test
    fun `text that starts or ends with an empty line draws the same pixels as the live layout`() {
        listOf("\nAxis", "Axis\n", "\n\nAxis").forEachIndexed { i, value ->
            for (align in listOf("start", "center")) {
                val doc = changeDoc(text(value, mapOf("wght" to 900.0), align = align, builds = listOf(axisChange(mapOf("wght" to 150.0)))))
                fun render(enabled: Boolean): List<RenderedFrame> {
                    AxisFlightText.enabled = enabled
                    return DocumentStageHarness(doc, initialConfig = config).use { h -> fractions.map { h.seekSegment(h.valueStateIndex(0, 0), it) } }
                }
                // The clones may leave some of these to the live layout.
                val clones = render(enabled = true)
                val live = render(enabled = false)
                AxisFlightText.enabled = true
                assertIdentical("empty-line-$i-$align", live.zip(clones) { b, a -> diffFrames(b, a, tolerance = 0) })
            }
        }
    }

    @Test
    fun `one line with a custom line height draws the same pixels as the live layout`() {
        listOf(0.9, 1.3, 1.75).forEach { lh ->
            val doc = changeDoc(
                text("Line height", mapOf("wght" to 250.0), lineHeight = lh, builds = listOf(axisChange(mapOf("wght" to 850.0)))),
            )
            assertIdentical("change-lh$lh", compare("change-lh$lh", doc) { seekSegment(valueStateIndex(0, 0), it) })
        }
    }

    @Test
    fun `several lines with a custom line height keep the live layout`() {
        val doc = changeDoc(
            text(
                "Axis\nchanges",
                mapOf("wght" to 900.0),
                align = "center",
                lineHeight = 1.3,
                builds = listOf(axisChange(mapOf("wght" to 150.0))),
            ),
        )
        AxisFlightText.resetCountersForTests()
        val frames = DocumentStageHarness(doc, initialConfig = config).use { h ->
            fractions.map { h.seekSegment(h.valueStateIndex(0, 0), it) }
        }
        assertEquals(0L, AxisFlightText.cloneFrames, "a custom line height must not use the clone path")
        assertTrue(AxisFlightText.fallbackFrames > 0, "the live layout must draw the interpolating frames")
        assertTrue(frames.isNotEmpty())
    }

    @Test
    fun `synthetic italic draws the same pixels as the live layout`() {
        val doc = changeDoc(
            text("Slanted", mapOf("wght" to 250.0), italic = true, builds = listOf(axisChange(mapOf("wght" to 850.0)))),
        )
        assertIdentical("change-fake-italic", compare("change-fake-italic", doc) { seekSegment(valueStateIndex(0, 0), it) })
    }

    @Test
    fun `a mark on interpolating text keeps the bounds of the live layout`() {
        val word = text("Variable", mapOf("wght" to 200.0), builds = listOf(axisChange(mapOf("wght" to 900.0))))
        val mark = NodeSpec(
            id = "m",
            mark = MarkPayload(anchor = word.id, start = 0, end = 8, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
        )
        val doc = changeDoc(word).let { d -> d.copy(slides = d.slides.map { it.copy(nodes = listOf(mark) + it.nodes) }) }
        fun bounds(enabled: Boolean): List<IntArray> {
            AxisFlightText.enabled = enabled
            return DocumentStageHarness(doc, initialConfig = config).use { h ->
                fractions.map { f -> redBounds(h.seekSegment(h.valueStateIndex(0, 0), f)) }
            }
        }
        AxisFlightText.resetCountersForTests()
        val clonesOn = bounds(enabled = true)
        assertEquals(0L, AxisFlightText.cloneFrames, "text a mark anchors must not draw from clones")
        assertTrue(AxisFlightText.fallbackFrames > 0, "text a mark anchors must draw its live layout")
        val live = bounds(enabled = false)
        AxisFlightText.enabled = true
        println("axis flight mark bounds: " + fractions.indices.joinToString { i -> "p=${fractions[i]} ${clonesOn[i].toList()} vs ${live[i].toList()}" })
        fractions.indices.forEach { i ->
            assertEquals(live[i].toList(), clonesOn[i].toList(), "mark bounds at p=${fractions[i]} differ from the live layout")
        }
        assertTrue(live.first()[2] - live.first()[0] < live.last()[2] - live.last()[0], "the mark must widen with the glyphs")
    }

    /** Left, top, right and bottom of the red mark pixels in [frame]. */
    private fun redBounds(frame: RenderedFrame): IntArray {
        val out = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1)
        for (y in 0 until frame.height) {
            for (x in 0 until frame.width) {
                val p = frame.pixelRgba(x, y)
                if (p[0] > 120 && p[1] < 80 && p[2] < 80) {
                    out[0] = minOf(out[0], x)
                    out[1] = minOf(out[1], y)
                    out[2] = maxOf(out[2], x)
                    out[3] = maxOf(out[3], y)
                }
            }
        }
        assertTrue(out[2] >= 0, "the mark must draw")
        return out
    }

    @Test
    fun `magic move between axes draws the same pixels as the live layout`() {
        val doc = magicMoveDoc(
            from = text("Variable", mapOf("wght" to 200.0, "wdth" to 100.0)),
            to = text("Variable", mapOf("wght" to 800.0, "wdth" to 80.0)),
        )
        assertIdentical("magic-move", compare("magic-move", doc) { seekSegment(crossFromStateIndex(0), it) })
    }

    @Test
    fun `a magic move starts or ends an axis that one slide leaves out at the font's default`() {
        val default = mapOf("wdth" to 100.0)
        val narrow = mapOf("wdth" to 75.0)
        fun render(from: Map<String, Double>, to: Map<String, Double>, wrap: (NodeSpec) -> NodeSpec): List<RenderedFrame> =
            DocumentStageHarness(magicMoveDoc(wrap(text("Variable", from)), wrap(text("Variable", to))), initialConfig = config).use { h ->
                fractions.map { h.seekSegment(h.crossFromStateIndex(0), it) }
            }
        val inStack = { node: NodeSpec ->
            NodeSpec(id = "group", frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 220.0), stack = ContainerPayload(children = listOf(node)))
        }
        for ((place, wrap) in listOf<Pair<String, (NodeSpec) -> NodeSpec>>("slide" to { it }, "stack" to inStack)) {
            val set = render(default, narrow, wrap)
            assertTrue(set[0].rgba.contentEquals(set[2].rgba).not(), "$place: the letters get narrower along the move")
            val arriving = render(emptyMap(), narrow, wrap)
            val leaving = render(narrow, emptyMap(), wrap)
            val leavingSet = render(narrow, default, wrap)
            fractions.forEachIndexed { i, f ->
                assertFramesEqual(set[i], arriving[i], "$place: only the second slide sets the width, at $f")
                assertFramesEqual(leavingSet[i], leaving[i], "$place: only the first slide sets the width, at $f")
            }
        }
    }

    @Test
    fun `an axis interpolation derives no font family per step`() {
        val doc = changeDoc(text("Variable", mapOf("wght" to 200.0), builds = listOf(axisChange(mapOf("wght" to 800.0)))))
        val resolver = assertNotNull(createDocumentFontResolver(doc, bundledFontsDirPath()))
        fun derivedWhileScrubbing(enabled: Boolean): Int {
            AxisFlightText.enabled = enabled
            return DocumentStageHarness(doc, initialConfig = config).use { h ->
                h.jumpAndSettle(Storyboard.Index(0, 0))
                val beat0 = h.valueStateIndex(0, 0)
                h.seekSegment(beat0, 0.5f)
                val before = resolver.derivedAxisFamilyCount
                // 96 positions land on 96 distinct interpolation steps.
                for (i in 1..96) h.seekSegment(beat0, i / 97f, rebuildScene = false)
                resolver.derivedAxisFamilyCount - before
            }
        }
        assertEquals(0, derivedWhileScrubbing(enabled = true), "Scrubbing an axis change must not derive font families")
        // The counter does see the per-step families of the live-layout path.
        assertTrue(derivedWhileScrubbing(enabled = false) > 0, "The live-layout path derives a family per step")
    }

    @Test
    fun `native typefaces stay bounded across many distinct axis changes`() {
        // Twelve chained changes, each to a weight no other change uses, scrubbed at 40 positions.
        val targets = (1..12).map { 120.0 + it * 61.0 }
        val node = text("Variable", mapOf("wght" to 100.0), builds = targets.mapIndexed { i, w -> axisChange(mapOf("wght" to w), beat = i + 1) })
        val doc = changeDoc(node, beats = targets.size + 1)
        val resolver = assertNotNull(createDocumentFontResolver(doc, bundledFontsDirPath()))
        val cloneBound = AxisVariationCache.CAPACITY + AxisVariationCache.RETIRED_LIMIT

        class Growth(val families: Int, val bundled: Int, val byIdentity: Int, val peakClones: Int)

        fun scrub(enabled: Boolean): Growth {
            AxisFlightText.enabled = enabled
            AxisVariationCache.clearForTests()
            return DocumentStageHarness(doc, initialConfig = config).use { h ->
                h.jumpAndSettle(Storyboard.Index(0, 0))
                val families = resolver.derivedAxisFamilyCount
                val bundled = DeckFontResolver.bundledFaceTypefaceCount
                val byIdentity = SkiaTypefaceCache.size
                var peakClones = 0
                for (beat in targets.indices) {
                    val segment = h.valueStateIndex(0, beat)
                    for (i in 1..40) {
                        h.seekSegment(segment, i / 41f, rebuildScene = false)
                        peakClones = maxOf(peakClones, AxisVariationCache.liveCount)
                    }
                }
                Growth(
                    families = resolver.derivedAxisFamilyCount - families,
                    bundled = DeckFontResolver.bundledFaceTypefaceCount - bundled,
                    byIdentity = SkiaTypefaceCache.size - byIdentity,
                    peakClones = peakClones,
                )
            }
        }

        val clones = scrub(enabled = true)
        val live = scrub(enabled = false)
        println(
            "axis flight growth over ${targets.size} changes x 40 steps: " +
                "clones families=${clones.families} bundled=${clones.bundled} byIdentity=${clones.byIdentity} peakClones=${clones.peakClones}; " +
                "live families=${live.families} bundled=${live.bundled} byIdentity=${live.byIdentity}",
        )
        assertTrue(clones.peakClones in 1..cloneBound, "Live axis clones peaked at ${clones.peakClones} (bound $cloneBound)")
        // Settled endpoints may still derive one family each; interpolation steps derive none.
        assertTrue(clones.families <= targets.size, "Derived ${clones.families} families for ${targets.size} endpoints")
        assertTrue(clones.bundled <= targets.size, "The bundled face registry grew by ${clones.bundled}")
        assertTrue(clones.byIdentity <= targets.size, "The typeface identity cache grew by ${clones.byIdentity}")
        assertTrue(live.families > targets.size * 10, "The live-layout path derives a family per step (${live.families})")
    }
}
