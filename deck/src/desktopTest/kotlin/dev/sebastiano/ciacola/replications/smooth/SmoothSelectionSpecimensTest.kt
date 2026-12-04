package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.DocumentSpecimenScope
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo

/** Chapter 4 (`s54`–`s66`) selection specimens: real measurements vs. deck copy, and rendering. */
class SmoothSelectionSpecimensTest {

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

    private fun textOf(slideId: String, nodeId: String): String = node(slideId, nodeId).text!!.value.plainText

    private fun notesOf(slideId: String): String = slide(slideId).beats.joinToString(" ") { it.notes.orEmpty() }

    @Test
    fun `chapter 4 adds s54 to s66 with 24 beats and the planned transitions`() {
        val ch4 = doc.slides.filter { it.id in (54..66).map { n -> "s$n" } }
        assertEquals(13, ch4.size)
        assertEquals(24, ch4.sumOf { it.beats.size })
        val magicMoves = ch4.filter { it.transition?.type == TransitionType.MagicMove }.map { it.id }
        // Every step through the selection arc is a Magic Move (s56-s57, s58-s59 and s61-s62 carry
        // their specimens; the others are directed hand-offs); only s65 -> s66 cuts to the answer.
        assertEquals((54..66).map { "s$it" } - "s65", magicMoves)
    }

    @Test
    fun `s58 and s59 caret delta is measured live from the desktop layout and matches the deck copy`() {
        val layout = measurer().measure(AnnotatedString(SPLIT_CARET_SAMPLE), splitCaretStyle())
        val geo = computeSplitCaretGeometry(layout, SPLIT_CARET_OFFSET)
        // Offset 4 really is in two places.
        assertTrue(abs(geo.rtlTrailingX - geo.ltrLeadingX) > 20f, "Expected two distinct caret edges, got $geo")
        // Android-equivalent rule for an RTL -> LTR boundary in an LTR paragraph.
        assertEquals(geo.ltrLeadingX, geo.expectedPrimaryX, 0.01f)
        assertEquals(geo.rtlTrailingX, geo.expectedSecondaryX, 0.01f)
        // The desktop answers land on the opposite edges.
        assertEquals(geo.ltrLeadingX, geo.desktopSecondaryX, 0.01f)
        assertEquals(geo.rtlTrailingX, geo.desktopPrimaryX, 0.01f)
        assertTrue(geo.secondaryDeltaPx > 0f)

        val rounded = geo.secondaryDeltaPx.roundToInt()
        assertEquals("Δ $rounded px", textOf("s59", "s59:delta"))
        assertTrue(notesOf("s59").contains("$rounded px"), "s59 notes must state $rounded px")
    }

    @Test
    fun `s60 prefix layout shift is a real bidi reorder and matches the deck copy`() {
        val m = measurer()
        val style = prefixTeleportStyle()
        // Pure LTR text never moves when more LTR text arrives; the Hebrew + digits sample does.
        val shiftBeforeDigits = computePrefixTeleportShiftPx(m, style, PREFIX_TELEPORT_STILL_REVEALED)
        val shiftAfterFirstDigit = computePrefixTeleportShiftPx(m, style, PREFIX_TELEPORT_STILL_REVEALED + 1)
        assertTrue(shiftBeforeDigits > 0f)
        assertTrue(shiftBeforeDigits - shiftAfterFirstDigit > 10f, "The first digit must visibly move the Hebrew word")
        assertEquals(0f, computePrefixTeleportShiftPx(m, style, PREFIX_TELEPORT_SAMPLE.length), 0.01f)
        val rounded = shiftBeforeDigits.roundToInt()
        assertTrue(notesOf("s60").contains("$rounded px"), "s60 notes must state $rounded px")

        // Loop clock: nothing at the wrap, every character by the hold, faded out at the end.
        assertEquals(0, computePrefixRevealed(0L))
        assertEquals(PREFIX_TELEPORT_SAMPLE.length, computePrefixRevealed(4_500L))
        assertEquals(1f, computePrefixLoopAlpha(0L), 0.001f)
        assertTrue(computePrefixLoopAlpha(5_199L) < 0.01f)
        val decl = assertNotNull(AllDocumentDecks.smoothEntrance.specimens.find(SMOOTH_PREFIX_TELEPORT_REF))
        assertEquals(5_200L, decl.loop("time")?.periodMs)
        assertEquals(5_200L, doc.loopPeriodsMs["smooth.prefixTeleport/time"])

        // Delta label stays centred above wide brackets and moves outside narrow brackets so guides never slice it.
        val wide = prefixTeleportLabelOrigin(
            liveX = 400f, ghostX = 620f, bracketY = 200f,
            labelWidth = 80f, labelHeight = 20f, clearancePx = 8f, aboveGapPx = 8f, canvasWidth = 1000f,
        )
        assertEquals(470f, wide.x, 0.01f)
        assertEquals(172f, wide.y, 0.01f)

        val narrow = prefixTeleportLabelOrigin(
            liveX = 560f, ghostX = 620f, bracketY = 200f,
            labelWidth = 80f, labelHeight = 20f, clearancePx = 8f, aboveGapPx = 8f, canvasWidth = 1000f,
        )
        assertEquals(628f, narrow.x, 0.01f)
        assertEquals(190f, narrow.y, 0.01f)

        val clampedRight = prefixTeleportLabelOrigin(
            liveX = 910f, ghostX = 960f, bracketY = 200f,
            labelWidth = 80f, labelHeight = 20f, clearancePx = 8f, aboveGapPx = 8f, canvasWidth = 1000f,
        )
        assertEquals(822f, clampedRight.x, 0.01f)
        assertEquals(190f, clampedRight.y, 0.01f)
    }

    @Test
    fun `s61 and s62 ghost characters come from the real hit test and match the heading and clipboard`() {
        val layout = measurer().measure(AnnotatedString(GHOST_COPY_TEXT), ghostCopyStyle())
        val last = layout.lineCount - 1
        val dragEnd = Offset(layout.getLineRight(last) + 40f, (layout.getLineTop(last) + layout.getLineBottom(last)) / 2f)
        val selectionEnd = layout.getOffsetForPosition(dragEnd)
        assertEquals(GHOST_COPY_TEXT.length, selectionEnd)

        val ghosts = ghostCopyInvisibleCharCount(selectionEnd)
        assertEquals("$ghosts ghost characters", textOf("s62", "s62:heading"))
        val boundary = ghostCopyRevealedBoundary()
        assertEquals(GHOST_COPY_TEXT, textOf("s62", "s62:clip-ghost"))
        assertEquals(GHOST_COPY_TEXT.substring(0, boundary), textOf("s62", "s62:clip-clean"))
        assertEquals(GHOST_COPY_VISIBLE_WORDS, findWordRanges(GHOST_COPY_TEXT.substring(0, boundary)).size)
    }

    @Test
    fun `s57 range maps to exactly two islands on the real visual order`() {
        val layout = measurer().measure(AnnotatedString(BIDI_SELECTION_SAMPLE), bidiSelectionStyle())
        val order = computeVisualOrder(layout)
        assertEquals(2, countVisualIslands(order, BIDI_RANGE_START, BIDI_RANGE_END))
        assertEquals(1, countVisualIslands(order, 0, BIDI_SELECTION_SAMPLE.length))
    }

    @Test
    fun `s63 and s64 wipe follows AnnotatedString equals and the style-stable fix keeps the selection`() {
        val plain = buildLinkHoverAnnotated(Color.Black, hovered = false)
        val hovered = buildLinkHoverAnnotated(Color.Black, hovered = true)
        assertEquals(plain.text, hovered.text)
        assertFalse(plain == hovered, "Hover styling must change the AnnotatedString")
        assertTrue(linkHoverWipesSelection(plain, hovered, styleStable = false))
        assertFalse(linkHoverWipesSelection(plain, hovered, styleStable = true))

        assertEquals(LINK_HOVER_TEXT, textOf("s63", "s63:clip-full"))
        assertEquals(LINK_HOVER_LINK_WORD, textOf("s63", "s63-s64:clip-branch"))
        assertEquals(LINK_HOVER_TEXT, textOf("s64", "s64:clip-full"))
        assertTrue(node("s64", "s64:code").code!!.value.contains("prev.layoutInput.text !="))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `chapter 4 specimens render non-empty frames across themes, purposes and reducedMotion`() {
        val reg = AllDocumentDecks.smoothEntrance
        data class Variant(val ref: String, val params: Map<String, JsonElement>, val trackVal: Float, val w: Int, val h: Int)
        fun p(vararg pairs: Pair<String, Any>): Map<String, JsonElement> = pairs.associate { (k, v) ->
            k to when (v) {
                is String -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                else -> error("unsupported $v")
            }
        }
        val variants = listOf(
            Variant(SMOOTH_BIDI_DRAG_SELECT_REF, p("sample" to "ascii"), 0.6f, 860, 120),
            Variant(SMOOTH_BIDI_DRAG_SELECT_REF, p("sample" to "bidi"), 1f, 860, 120),
            Variant(SMOOTH_BIDI_MEMORY_VS_SCREEN_REF, p("reorder" to 0.0), 1f, 686, 310),
            Variant(SMOOTH_BIDI_MEMORY_VS_SCREEN_REF, p("reorder" to 1.0, "select" to 1.0, "islands" to 1.0), 1f, 686, 310),
            Variant(SMOOTH_SPLIT_CARET_REF, p("platform" to "reference", "reveal" to 1.0, "query" to 0.0), 1f, 640, 150),
            Variant(SMOOTH_SPLIT_CARET_REF, p("platform" to "desktop", "reveal" to 1.0, "query" to 1.0), 1f, 640, 150),
            Variant(SMOOTH_PREFIX_TELEPORT_REF, emptyMap(), 1f, 832, 230),
            Variant(SMOOTH_GHOST_COPY_SELECTION_REF, p("dragDone" to 1.0, "clamp" to 0.0), 1f, 860, 150),
            Variant(SMOOTH_GHOST_COPY_SELECTION_REF, p("dragDone" to 1.0, "clamp" to 1.0), 1f, 860, 150),
            Variant(SMOOTH_LINK_HOVER_WIPE_REF, p("dragDone" to 1.0, "hover" to 0.0), 1f, 520, 130),
            Variant(SMOOTH_LINK_HOVER_WIPE_REF, p("dragDone" to 1.0, "hover" to 1.0, "registrarFix" to 0.0), 1f, 520, 130),
            Variant(SMOOTH_LINK_HOVER_WIPE_REF, p("dragDone" to 1.0, "hover" to 1.0, "registrarFix" to 1.0), 1f, 520, 130),
        )
        val themes = listOf(resolveDeckTheme(doc, "light"), resolveDeckTheme(doc, "dark"))
        val lightPresent = HashMap<Int, IntArray>()
        for ((vi, v) in variants.withIndex()) {
            val decl = assertNotNull(reg.specimens.find(v.ref))
            assertTrue(ParamResolver.validateMap(decl.params, v.params).isEmpty(), "Invalid params ${v.params} for ${v.ref}")
            for ((ti, theme) in themes.withIndex()) {
                for (purpose in listOf(RenderPurpose.Present, RenderPurpose.Still, RenderPurpose.Video)) {
                    for (reduced in listOf(false, true)) {
                        val session = when (purpose) {
                            RenderPurpose.Present -> RenderSession.forPresent(createLoadedTestDeckStore(doc), freeClockMillis = { 3_150L })
                            RenderPurpose.Still -> RenderSession.forStill(doc)
                            RenderPurpose.Video -> RenderSession.forVideo(doc)
                        }
                        val scope = DocumentSpecimenScope(
                            slideId = "test",
                            nodeId = "n1",
                            specimenRef = v.ref,
                            session = session,
                            clock = DeckClock(DocSegment.Rest("test", 0), 0f, 0f),
                            beatsCount = 2,
                            fromParams = v.params,
                            toParams = null,
                            paramProgress = 1f,
                            trackProgressProvider = { v.trackVal },
                            emittedFrameIndex = if (purpose == RenderPurpose.Video) 95L else null,
                            exportFps = if (purpose == RenderPurpose.Video) 30 else null,
                            theme = theme,
                            effectiveBackground = theme.colors.background,
                            reducedMotion = reduced,
                        )
                        val bg = theme.colors.background
                        val scene = ImageComposeScene(width = v.w, height = v.h, density = Density(1f)) {
                            Box(Modifier.size(v.w.dp, v.h.dp).background(bg)) { with(scope) { decl.content(this) } }
                        }
                        try {
                            val image = scene.render(0L)
                            try {
                                val bmp = Bitmap()
                                bmp.allocPixels(ImageInfo.makeN32(v.w, v.h, ColorAlphaType.PREMUL))
                                assertTrue(image.readPixels(bmp, 0, 0))
                                val bytes = assertNotNull(bmp.readPixels())
                                val px = IntArray(v.w * v.h) { i ->
                                    val o = i * 4
                                    ((bytes[o + 2].toInt() and 0xFF) shl 16) or ((bytes[o + 1].toInt() and 0xFF) shl 8) or (bytes[o].toInt() and 0xFF)
                                }
                                val dominant = px.groupBy { it }.maxBy { it.value.size }.key
                                val nonDominant = px.count { it != dominant } * 100f / px.size
                                assertTrue(
                                    nonDominant >= 1.5f,
                                    "${v.ref} ${v.params} (${theme.name}, $purpose, rm=$reduced) is nearly empty ($nonDominant%)",
                                )
                                if (ti == 0 && purpose == RenderPurpose.Present && !reduced) lightPresent[vi] = px
                            } finally {
                                image.close()
                            }
                        } finally {
                            scene.close()
                        }
                    }
                }
            }
        }
        for ((a, b) in listOf(0 to 1, 2 to 3, 4 to 5, 7 to 8, 9 to 10, 10 to 11)) {
            val pa = assertNotNull(lightPresent[a])
            val pb = assertNotNull(lightPresent[b])
            val diff = pa.indices.count { pa[it] != pb[it] }
            assertTrue(diff >= 200, "Expected visible state change between variants $a and $b, got $diff px")
        }
    }

    @Test
    fun `chapter 4 specimens declare loops only where they genuinely loop`() {
        val specimens = AllDocumentDecks.smoothEntrance.specimens
        for (ref in listOf(
            SMOOTH_BIDI_DRAG_SELECT_REF,
            SMOOTH_BIDI_MEMORY_VS_SCREEN_REF,
            SMOOTH_SPLIT_CARET_REF,
            SMOOTH_GHOST_COPY_SELECTION_REF,
            SMOOTH_LINK_HOVER_WIPE_REF,
        )) {
            assertTrue(assertNotNull(specimens.find(ref)).loops.isEmpty(), "$ref must not declare an ambient loop")
        }
        assertEquals(1, assertNotNull(specimens.find(SMOOTH_PREFIX_TELEPORT_REF)).loops.size)
    }
}
