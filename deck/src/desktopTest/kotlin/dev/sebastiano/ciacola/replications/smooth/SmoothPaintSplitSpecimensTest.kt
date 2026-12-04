package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.DocumentSpecimenScope
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo

/** Chapter 5 (`s67`–`s79`) paint-split and meta specimens: real behaviour vs. deck copy. */
class SmoothPaintSplitSpecimensTest {

    private val doc: DeckDocument by lazy {
        val reg = AllDocumentDecks.smoothEntrance
        loadClasspathDeckDocument(DeckEntry(id = reg.id, title = reg.title, resourcePath = reg.resourcePath, specimens = reg.specimens))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun measurer(): TextMeasurer {
        // Registers the platform text implementation before measuring outside a composition.
        ImageComposeScene(width = 4, height = 4, density = Density(1f)) { }.close()
        return TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr, cacheSize = 16)
    }

    private fun slide(id: String) = doc.slides.first { it.id == id }

    private fun node(slideId: String, nodeId: String): NodeSpec {
        fun find(nodes: List<NodeSpec>): NodeSpec? {
            for (n in nodes) {
                if (n.id == nodeId) return n
                find(n.children)?.let { return it }
            }
            return null
        }
        return assertNotNull(find(slide(slideId).nodes), "Missing $slideId/$nodeId")
    }

    private fun notesOf(slideId: String): String = slide(slideId).beats.joinToString(" ") { it.notes.orEmpty() }

    @Test
    fun `chapter 5 adds s67 to s79 and ends the deck`() {
        val ids = doc.slides.map { it.id }
        // s76 was merged into s75, so chapter 5 has 12 slides.
        assertEquals((67..79).map { "s$it" } - "s76", ids.takeLast(12))
        assertEquals(76, ids.size)
    }

    private fun timeline(): PaintSplitHoverTimeline {
        val layout = measurer().measure(
            paintSplitAnnotated(null),
            paintSplitStyle(),
            // At density 1 a slide unit is half a px (specimen dp are two slide units), as on stage.
            constraints = Constraints(maxWidth = (PAINT_SPLIT_PARAGRAPH_WIDTH_UNITS / 2f).toInt()),
        )
        return PaintSplitHoverTimeline(layout, pointerScale = 1f)
    }

    @Test
    fun `the pointer really enters and leaves each of the eight links exactly once`() {
        assertEquals(8, PAINT_SPLIT_LINK_RANGES.size)
        val t = timeline()
        // Hover state comes from hit-testing the pointer path against the link glyph boxes:
        // enter, leave, enter, leave… in link order, and nothing hovered at either end.
        assertEquals(16, t.edges.size, "edges: ${t.edges}")
        assertEquals((0 until 8).flatMap { listOf(it, null) }, t.edges.map { it.second })
        assertNull(t.hovered(0f))
        assertNull(t.hovered(1f))
        // The last change lands early enough for the counter to finish rolling before the sweep ends.
        assertTrue(t.edges.last().first < 0.95f, "last edge at ${t.edges.last().first}")
    }

    @Test
    fun `stock hover relayouts 16 times and paint split never does, matching the deck copy`() {
        val t = timeline()
        assertEquals(0, t.relayouts(0f, paintSplit = false))
        val stock = t.relayouts(1f, paintSplit = false)
        val split = t.relayouts(1f, paintSplit = true)
        assertEquals(16, stock)
        assertEquals(0, split)
        assertTrue(notesOf("s69").contains("$stock relayouts"), "s69 notes must state $stock relayouts")
        assertTrue(slide("s70").title!!.contains("$stock → $split"), "s70 title must state $stock → $split")
    }

    @Test
    fun `hover changes the AnnotatedString layout input but not the geometry key`() {
        val m = measurer()
        val style = paintSplitStyle()
        val constraints = Constraints(maxWidth = 1180)
        val plain = paintSplitAnnotated(null)
        val hovered = paintSplitAnnotated(3)
        val plainLayout = m.measure(plain, style, constraints = constraints)
        val hoveredLayout = m.measure(hovered, style, constraints = constraints)
        // Stock: the layout cache is keyed on the whole AnnotatedString, so hover is a new layout.
        assertNotEquals(plainLayout.layoutInput, hoveredLayout.layoutInput)
        // ...even though not a single glyph moved.
        assertEquals(plainLayout.size, hoveredLayout.size)
        assertEquals(plainLayout.lineCount, hoveredLayout.lineCount)
        for (i in PAINT_SPLIT_TEXT.indices) assertEquals(plainLayout.getBoundingBox(i), hoveredLayout.getBoundingBox(i))
        // Paint split: the geometry key ignores colour and underline.
        assertEquals(plain.geometryKey(), hovered.geometryKey())
    }

    @Test
    fun `s70 stock counter is pinned to the finished sweep`() {
        // s69 ends its beat with the sweep finished and s70 starts that way, so the Magic Move has
        // no parameter to tween (tweening `sweepDone` would replay the sweep mid-move).
        val spec = node("s70", "s69-s70:counter").specimen!!
        assertEquals("1", spec.params["sweepDone"]?.toString())
        val s69Builds = node("s69", "s69-s70:counter").builds
        assertTrue(s69Builds.isNotEmpty(), "s69 counter must finish its beat with sweepDone = 1")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderMitosisPixels(split: Float, padY: Int = 0): Pair<IntArray, Int> {
        val reg = AllDocumentDecks.smoothEntrance
        val decl = assertNotNull(reg.specimens.find(SMOOTH_MITOSIS_SPLIT_REF))
        val theme = resolveDeckTheme(doc, "light")
        val w = 800
        val h = 80
        val sceneH = h + padY * 2
        val scope = DocumentSpecimenScope(
            slideId = "s68",
            nodeId = "s67-s68:container",
            specimenRef = SMOOTH_MITOSIS_SPLIT_REF,
            session = RenderSession.forStill(doc),
            clock = DeckClock(DocSegment.Rest("s68", 0), 0f, 0f),
            beatsCount = 3,
            fromParams = mapOf("split" to JsonPrimitive(split), "fill" to JsonPrimitive("#1C231C")),
            toParams = null,
            paramProgress = 1f,
            trackProgressProvider = { 0f },
            emittedFrameIndex = null,
            exportFps = null,
            theme = theme,
            effectiveBackground = theme.colors.background,
            reducedMotion = false,
        )
        val scene = ImageComposeScene(width = w, height = sceneH, density = Density(1f)) {
            Box(Modifier.size(w.dp, sceneH.dp).background(Color.White).padding(vertical = padY.dp)) {
                Box(Modifier.size(w.dp, h.dp)) { with(scope) { decl.content(this) } }
            }
        }
        try {
            val image = scene.render(0L)
            try {
                val bmp = Bitmap()
                bmp.allocPixels(ImageInfo.makeN32(w, sceneH, ColorAlphaType.PREMUL))
                assertTrue(image.readPixels(bmp, 0, 0))
                val bytes = assertNotNull(bmp.readPixels())
                val px = IntArray(w * sceneH) { i ->
                    val o = i * 4
                    ((bytes[o + 2].toInt() and 0xFF) shl 16) or ((bytes[o + 1].toInt() and 0xFF) shl 8) or (bytes[o].toInt() and 0xFF)
                }
                return px to w
            } finally {
                image.close()
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `mitosisSplit rest fast path matches shader silhouette at split 0 and 1 and preserves wobble bleed`() {
        val (rest0, w) = renderMitosisPixels(0f)
        val (shader0, _) = renderMitosisPixels(0.0012f)
        val diff0 = rest0.indices.count { rest0[it] != shader0[it] }
        assertTrue(diff0 * 100f / rest0.size < 1.0f, "split=0 fast path diverged from shader by $diff0 px")
        // Single solid pill spans the center x = w/2.
        assertNotEquals(0xFFFFFF, rest0[(40 * w) + (w / 2)])

        val (rest1, _) = renderMitosisPixels(1f)
        val (shader1, _) = renderMitosisPixels(0.9988f)
        val diff1 = rest1.indices.count { rest1[it] != shader1[it] }
        assertTrue(diff1 * 100f / rest1.size < 1.0f, "split=1 fast path diverged from shader by $diff1 px")
        // Divided into two daughters: center gap is white, both daughter centers are dark.
        assertEquals(0xFFFFFF, rest1[(40 * w) + (w / 2)])
        assertNotEquals(0xFFFFFF, rest1[(40 * w) + (w / 4)])
        assertNotEquals(0xFFFFFF, rest1[(40 * w) + (3 * w / 4)])

        // During peak post-snap jelly wobble, the shader still paints into the vertical bleed beyond the frame.
        val padY = 24
        val (wobble, _) = renderMitosisPixels(0.55f, padY = padY)
        val topBleedInk = (0 until padY).sumOf { y -> (0 until w).count { x -> wobble[y * w + x] != 0xFFFFFF } }
        assertTrue(topBleedInk > 50, "Expected jelly wobble to paint into vertical bleed, got $topBleedInk px")
    }
}
