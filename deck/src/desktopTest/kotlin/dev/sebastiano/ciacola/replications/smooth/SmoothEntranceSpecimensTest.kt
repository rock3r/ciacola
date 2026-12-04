package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.DocumentSpecimenScope
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParticleLookKinds
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SimAction
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo

class SmoothEntranceSpecimensTest {

    @Test
    fun `s05 and s20 use native glyph particle systems with sim burst and start builds`() {
        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val doc = (DeckDocumentCodec.decode(
            rawText = raw,
            specimens = reg.specimens,
            effects = BuildEffectRegistry.Standard,
        ) as DeckDecodeResult.Success).document

        assertTrue(
            doc.fonts.any { it.family == "JetBrains Mono Bold" && it.weight == 700 },
            "Expected declared 'JetBrains Mono Bold' font for native glyph particles",
        )

        val expected = listOf("s05" to 2, "s20" to 1)
        for ((slideId, beat) in expected) {
            val slide = doc.slides.first { it.id == slideId }
            val pNode = assertNotNull(
                slide.nodes.firstOrNull { it.id == "$slideId:damageParticles" },
                "Missing native particles node $slideId:damageParticles",
            )
            val particles = assertNotNull(pNode.particles)
            assertEquals(ParticleLookKinds.GLYPH, particles.look.kind)
            assertEquals("1", particles.look.glyphs)
            assertEquals("JetBrains Mono Bold", particles.look.font)
            assertTrue(particles.emitters.any { it.id == "damage" && !it.active })

            val simBuilds = pNode.builds.filterIsInstance<Build.Sim>()
            assertTrue(
                simBuilds.any { it.beat == beat && it.action == SimAction.Burst && it.target == "damage" && (it.count ?: 0) > 0 },
                "$slideId:damageParticles must burst on beat $beat",
            )
            assertTrue(
                simBuilds.any { it.beat == beat && it.action == SimAction.Start && it.target == "damage" },
                "$slideId:damageParticles must start on beat $beat",
            )
        }

        val s05 = doc.slides.first { it.id == "s05" }
        assertNotNull(s05.nodes.firstOrNull { it.id == "s05:compose-parent" })
        assertNotNull(s05.nodes.firstOrNull { it.id == "s05:compose-annotated" })
        assertNotNull(s05.nodes.firstOrNull { it.id == "s05:tree-connector" })
    }

    @Test
    fun `s25 lag behind matches 541ms bursts at 40ms word stagger and s26 adaptive caps within 250ms`() {
        assertEquals(0f, computeBurstReplayCycleProgress(0L, periodMs = 9_000L, pauseMs = 2_000L), 0.001f)
        assertEquals(0.5f, computeBurstReplayCycleProgress(3_500L, periodMs = 9_000L, pauseMs = 2_000L), 0.001f)
        assertEquals(1f, computeBurstReplayCycleProgress(7_000L, periodMs = 9_000L, pauseMs = 2_000L), 0.001f)
        assertEquals(1f, computeBurstReplayCycleProgress(8_500L, periodMs = 9_000L, pauseMs = 2_000L), 0.001f)
        assertEquals(0f, computeBurstReplayCycleProgress(9_000L, periodMs = 9_000L, pauseMs = 2_000L), 0.001f)

        assertEquals(541L, LAG_BEHIND_BURST_INTERVAL_MS)
        assertEquals(40L, LAG_BEHIND_WORD_STAGGER_MS)
        assertEquals(162, LAG_BEHIND_TOTAL_WORDS)
        assertEquals(162, LAG_BEHIND_ALL_WORDS.size)
        val lastBurstArrivalMs = (LAG_BEHIND_BURST_COUNT - 1) * LAG_BEHIND_BURST_INTERVAL_MS
        val lastWordStartMs = (LAG_BEHIND_TOTAL_WORDS - 1) * LAG_BEHIND_WORD_STAGGER_MS
        assertEquals(2_112L, lastWordStartMs - lastBurstArrivalMs)
        assertEquals(18, computeLagBehindArrivedWords(0L))
        assertEquals(36, computeLagBehindArrivedWords(541L))
        assertEquals(162, computeLagBehindArrivedWords(4_328L))

        assertEquals(0L, computeBurstFadeStartMs(0, 6, 250L))
        assertEquals(40L, computeBurstFadeStartMs(1, 6, 250L))
        assertEquals(200L, computeBurstFadeStartMs(5, 6, 250L))

        assertEquals(250L, computeBurstFadeStartMs(16, 17, 250L))
        val medStep = computeBurstFadeStartMs(2, 17, 250L) - computeBurstFadeStartMs(1, 17, 250L)
        assertTrue(medStep in 15L..16L, "Expected 17-word burst step in 15..16 ms, got $medStep")

        assertEquals(0L, computeBurstFadeStartMs(0, 18, 250L))
        assertEquals(250L, computeBurstFadeStartMs(17, 18, 250L))
        for (i in 1 until 18) {
            val step = computeBurstFadeStartMs(i, 18, 250L) - computeBurstFadeStartMs(i - 1, 18, 250L)
            assertTrue(step in 14L..15L, "Expected uniform 14..15 ms step at idx $i, got $step")
        }

        // Dynamic lag calculation: hits +2.1 s lag at burst #9 arrival, drains smoothly, never hardcodes when caught up.
        assertEquals(2_112L, computeLagBehindRemainingMs(activeMs = 4_328L, arrivedWords = 162, shownWords = 108))
        assertEquals("arrived 162 · shown 108  (+2.1 s lag)", formatLagBehindStatus(162, 108, 2_112L))
        assertEquals(1_160L, computeLagBehindRemainingMs(activeMs = 2_400L, arrivedWords = 90, shownWords = 59))
        assertEquals("arrived 90 · shown 59  (+1.2 s lag)", formatLagBehindStatus(90, 59, 1_160L))
        assertEquals(0L, computeLagBehindRemainingMs(activeMs = 7_000L, arrivedWords = 162, shownWords = 162))
        assertEquals("arrived 162 · shown 162  (caught up)", formatLagBehindStatus(162, 162, 0L))
        assertEquals("arrived 162 · shown 161  (+0.1 s lag)", formatLagBehindStatus(162, 161, 20L))
    }

    @Test
    fun `s25 erased range computes per-line bounding rects when wrapped across lines`() {
        val measurer = TextMeasurer(
            defaultFontFamilyResolver = createFontFamilyResolver(),
            defaultDensity = Density(1f),
            defaultLayoutDirection = LayoutDirection.Ltr,
            cacheSize = 8,
        )
        val style = SmoothFonts.bodyStyle(22f, color = SmoothPalette.OliveInk, lineHeightSp = 31f)
        val fullText = LAG_BEHIND_ALL_WORDS.joinToString(" ")
        val wordRanges = buildList {
            var cursor = 0
            for (w in LAG_BEHIND_ALL_WORDS) {
                add(cursor until (cursor + w.length))
                cursor += w.length + 1
            }
        }
        val erasedRanges = (9..11).map { wordRanges[it] }

        // Find a width where "the quiet ridge" (words 9..11) wraps across 2 lines.
        val wrappedLayout = (360..900 step 20).firstNotNullOfOrNull { width ->
            val candidate = measurer.measure(
                text = AnnotatedString(fullText),
                style = style,
                constraints = Constraints(maxWidth = width),
            )
            val startLine = candidate.getLineForOffset(erasedRanges.first().first)
            val endLine = candidate.getLineForOffset(erasedRanges.last().last)
            if (endLine > startLine) candidate else null
        }
        assertNotNull(wrappedLayout, "Expected a width where words 9..11 wrap across two lines")
        val wrappedRects = computeLineBoundingRects(wrappedLayout, erasedRanges)
        assertEquals(2, wrappedRects.size, "Wrapped erased range must split into one rect per visual line")
        assertTrue(wrappedRects[0].line < wrappedRects[1].line)
        for (rect in wrappedRects) {
            val width = rect.right - rect.left
            assertTrue(width > 10f && width < wrappedLayout.size.width * 0.65f, "Per-line rect must hug its segment, not span full line width (got $width / ${wrappedLayout.size.width})")
        }

        // At a wide width where words 9..11 sit on one line, they stay a single tight rect.
        val singleLineLayout = measurer.measure(
            text = AnnotatedString(fullText),
            style = style,
            constraints = Constraints(maxWidth = 1_150),
        )
        val singleRects = computeLineBoundingRects(singleLineLayout, erasedRanges)
        assertEquals(1, singleRects.size, "Unwrapped erased range should produce one tight rect")
        assertTrue((singleRects[0].right - singleRects[0].left) < singleLineLayout.size.width * 0.4f)
    }

    @Test
    fun `s30 and s31 dragSelectDemo drives from beat track starting at char 0 and rests settled on s31`() {
        assertEquals(0f, computeDragSelectFraction(dragActive = false, trackFraction = 1f, purpose = RenderPurpose.Video, reducedMotion = false), 0.001f)
        assertEquals(0f, computeDragSelectFraction(dragActive = true, trackFraction = 0f, purpose = RenderPurpose.Video, reducedMotion = false), 0.001f)
        assertEquals(0.45f, computeDragSelectFraction(dragActive = true, trackFraction = 0.45f, purpose = RenderPurpose.Present, reducedMotion = false), 0.001f)
        assertEquals(1f, computeDragSelectFraction(dragActive = true, trackFraction = 1f, purpose = RenderPurpose.Video, reducedMotion = false), 0.001f)
        assertEquals(0.78f, computeDragSelectFraction(dragActive = true, trackFraction = 0f, purpose = RenderPurpose.Still, reducedMotion = false), 0.001f)
        assertEquals(0f, computeDragSelectFraction(dragActive = true, trackFraction = 0f, purpose = RenderPurpose.Present, reducedMotion = true), 0.001f)
        assertEquals(1f, computeDragSelectFraction(dragActive = true, trackFraction = 0.2f, purpose = RenderPurpose.Present, reducedMotion = true), 0.001f)

        val reg = AllDocumentDecks.smoothEntrance
        val doc = loadClasspathDeckDocument(
            DeckEntry(id = reg.id, title = reg.title, resourcePath = reg.resourcePath, specimens = reg.specimens),
        )
        val s31 = doc.slides.first { it.id == "s31" }
        val dragNode = assertNotNull(s31.nodes.firstOrNull { it.id == "s30-s31:drag-demo" })
        val override = assertNotNull(dragNode.specimen?.tracks?.get("drag"), "s31 drag-demo must override drag track")
        assertEquals(0, override.beat)
        assertEquals(0, override.durationMs)
    }

    @Test
    fun `s28 overhang slice triggers at edge cross and settles hook onto floor`() {
        val unsliced = computeOverhangSliceState(trackFraction = 0.9f, sliced = false)
        assertFalse(unsliced.severed)
        assertEquals(0f, unsliced.strokeProgress)

        val beforeCross = computeOverhangSliceState(trackFraction = 0.20f, sliced = true)
        assertFalse(beforeCross.severed)
        assertTrue(beforeCross.strokeProgress > 0.4f)

        val midFall = computeOverhangSliceState(trackFraction = 0.64f, sliced = true)
        assertTrue(midFall.severed)
        assertTrue(midFall.hookYOffsetFraction in 0.1f..0.6f)
        assertTrue(midFall.hookRotationDeg > 0f)

        val settled = computeOverhangSliceState(trackFraction = 1.0f, sliced = true)
        assertTrue(settled.severed)
        assertEquals(1f, settled.hookYOffsetFraction, 0.001f)
        assertEquals(138f, settled.hookRotationDeg, 0.01f)

        val highlightAtBeatZero = resolveOverhangSliceState(
            highlightMix = 1f,
            sliced = 1f,
            trackFraction = 0f,
        )
        assertTrue(highlightAtBeatZero.severed)
        assertEquals(1f, highlightAtBeatZero.hookYOffsetFraction, 0.001f)
        assertEquals(138f, highlightAtBeatZero.hookRotationDeg, 0.01f)
    }

    @Test
    fun `s14 pipeline stacks BasicText first, ripples earlier pills, and holds zero-rewind across s14 to s15`() {
        for (idx in 0 until 5) {
            val firstHalf = computePipelineLayerMotion(
                index = idx,
                layerCount = 5,
                rawProgress = 0.57f,
                cacheSpotlight = 0f,
                basicTextHighlight = 0.6f,
            )
            assertEquals(1f, firstHalf.alpha, 0.001f)
            assertEquals(0, firstHalf.yShiftPx)

            val secondHalf = computePipelineLayerMotion(
                index = idx,
                layerCount = 5,
                rawProgress = 0.43f,
                cacheSpotlight = 1f,
                basicTextHighlight = 0f,
            )
            assertEquals(1f, secondHalf.alpha, 0.001f)
            assertEquals(0, secondHalf.yShiftPx)
        }

        val earlyBasic = computePipelineLayerMotion(index = 0, layerCount = 5, rawProgress = 0.08f, cacheSpotlight = 0f)
        val earlyParagraph = computePipelineLayerMotion(index = 4, layerCount = 5, rawProgress = 0.08f, cacheSpotlight = 0f)
        assertTrue(earlyBasic.alpha > 0f, "BasicText (index 0) must start entering before Paragraph")
        assertEquals(0f, earlyParagraph.alpha, 0.001f)

        val ripplesObserved = (28..88).any { pct ->
            val motion = computePipelineLayerMotion(
                index = 0,
                layerCount = 5,
                rawProgress = pct / 100f,
                cacheSpotlight = 0f,
            )
            motion.alpha >= 0.999f && motion.yShiftPx != 0
        }
        assertTrue(ripplesObserved, "Expected settled earlier pill to receive non-zero damped ripple displacement")
        for (idx in 0 until 5) {
            val settled = computePipelineLayerMotion(index = idx, layerCount = 5, rawProgress = 1f, cacheSpotlight = 0f)
            assertEquals(1f, settled.alpha, 0.001f, "Pill $idx must finish fully opaque at p=1")
            assertEquals(0, settled.yShiftPx, "Pill $idx must rest cleanly at 0 px shift at p=1")
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderRectMaskPixels(
        highlightMix: Float,
        sliced: Float,
        trackVal: Float,
        purpose: RenderPurpose = RenderPurpose.Present,
    ): IntArray {
        val reg = AllDocumentDecks.smoothEntrance
        val doc = loadClasspathDeckDocument(
            DeckEntry(
                id = reg.id,
                title = reg.title,
                resourcePath = reg.resourcePath,
                specimens = reg.specimens,
            ),
        )
        val decl = assertNotNull(reg.specimens.find(SMOOTH_RECT_MASK_OVERHANG_REF))
        val theme = resolveDeckTheme(doc, "light")
        val session = when (purpose) {
            RenderPurpose.Present -> RenderSession.forPresent(
                createLoadedTestDeckStore(doc),
                freeClockMillis = { 0L },
            )
            RenderPurpose.Still -> RenderSession.forStill(doc)
            RenderPurpose.Video -> RenderSession.forVideo(doc)
        }
        val scope = DocumentSpecimenScope(
            slideId = "s29",
            nodeId = "s28-s29:overhang",
            specimenRef = SMOOTH_RECT_MASK_OVERHANG_REF,
            session = session,
            clock = DeckClock(DocSegment.Rest("s29", 0), 0f, 0f),
            beatsCount = 2,
            fromParams = mapOf("highlightMix" to JsonPrimitive(highlightMix), "sliced" to JsonPrimitive(sliced)),
            toParams = null,
            paramProgress = 1f,
            trackProgressProvider = { trackVal },
            emittedFrameIndex = null,
            exportFps = null,
            theme = theme,
            reducedMotion = false,
        )
        val scene = ImageComposeScene(width = 960, height = 360, density = Density(1f)) {
            Box(modifier = Modifier.size(960.dp, 360.dp)) {
                with(scope) { decl.content(this) }
            }
        }
        try {
            val image = scene.render(0L)
            try {
                val bmp = Bitmap()
                bmp.allocPixels(ImageInfo.makeN32(960, 360, ColorAlphaType.PREMUL))
                assertTrue(image.readPixels(bmp, 0, 0))
                val bytes = assertNotNull(bmp.readPixels())
                return IntArray(960 * 360) { p ->
                    val i = p * 4
                    val b = bytes[i].toInt() and 0xFF
                    val g = bytes[i + 1].toInt() and 0xFF
                    val r = bytes[i + 2].toInt() and 0xFF
                    (r shl 16) or (g shl 8) or b
                }
            } finally {
                image.close()
            }
        } finally {
            scene.close()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `s32 clipTailDemo click toggle stays interactive before and after rtlMode beat change`() = runComposeUiTest {
        val reg = AllDocumentDecks.smoothEntrance
        val doc = loadClasspathDeckDocument(
            DeckEntry(
                id = reg.id,
                title = reg.title,
                resourcePath = reg.resourcePath,
                specimens = reg.specimens,
            ),
        )
        val decl = assertNotNull(reg.specimens.find(SMOOTH_CLIP_TAIL_DEMO_REF))
        val theme = resolveDeckTheme(doc, "light")
        val session = RenderSession.forPresent(
            createLoadedTestDeckStore(doc),
            freeClockMillis = { 2_800L },
        )
        var rtlParam by mutableStateOf(false)

        setContent {
            val scope = DocumentSpecimenScope(
                slideId = "s32",
                nodeId = "s32:clip-demo",
                specimenRef = SMOOTH_CLIP_TAIL_DEMO_REF,
                session = session,
                clock = DeckClock(DocSegment.Rest("s32", 0), 0f, 0f),
                beatsCount = 2,
                fromParams = mapOf("rtlMode" to JsonPrimitive(rtlParam)),
                toParams = null,
                paramProgress = 1f,
                trackProgressProvider = { 1f },
                emittedFrameIndex = null,
                exportFps = null,
                theme = theme,
                reducedMotion = false,
            )
            Box(modifier = Modifier.size(640.dp, 360.dp)) {
                with(scope) {
                    decl.content(this)
                }
            }
        }

        onNodeWithText("Evening light settles over the harbor while distant lanterns flicker along the pier.").assertExists()
        onNodeWithContentDescription("ltr-clip-active").assertExists()
        onRoot().performClick()
        waitForIdle()
        onNodeWithContentDescription("rtl-clip-active").assertExists()

        runOnIdle { rtlParam = true }
        waitForIdle()
        onNodeWithContentDescription("rtl-clip-active").assertExists()
        onRoot().performClick()
        waitForIdle()
        onNodeWithContentDescription("ltr-clip-active").assertExists()
        onNodeWithText("Evening light settles over the harbor while distant lanterns flicker along the pier.").assertExists()
    }

    @Test
    fun `s29 highlightMix renders severed floor ink and punched next gap at beat 0 Present, and s28 mid-slice matches horizontal baseline`() {
        fun countDarkInkInFloorBand(pixels: IntArray): Int {
            var count = 0
            for (y in 200 until 320) {
                for (x in 280 until 440) {
                    val c = pixels[y * 960 + x]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (r < 85 && g < 85 && b < 85) count++
                }
            }
            return count
        }

        val slicedPixels = renderRectMaskPixels(highlightMix = 1f, sliced = 1f, trackVal = 1f)
        val unslicedControl = renderRectMaskPixels(highlightMix = 1f, sliced = 0f, trackVal = 0f)

        val floorInkSliced = countDarkInkInFloorBand(slicedPixels)
        val floorInkUnsliced = countDarkInkInFloorBand(unslicedControl)
        assertTrue(floorInkSliced >= 15, "Expected severed floor sliver ink pixels at s29 B0 Present, found $floorInkSliced")
        assertEquals(0, floorInkUnsliced, "Unsliced negative control must have 0 severed floor ink pixels")

        var gapGhostWhiteCount = 0
        for (y in 60 until 160) {
            for (x in 380 until 510) {
                val c = slicedPixels[y * 960 + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 235 && g > 238 && b > 245) gapGhostWhiteCount++
            }
        }
        assertTrue(gapGhostWhiteCount >= 400, "Expected clean GhostWhite punched hole over 'next', found $gapGhostWhiteCount px")

        val sharedTopLeft = computeOverhangTextTopLeft(anchorWidthPx = 680f, canvasWidthPx = 1664f, canvasHeightPx = 540f)
        assertEquals((1664f - 680f) / 2f, sharedTopLeft.x, 0.01f)
        assertEquals(540f * 0.14f, sharedTopLeft.y, 0.01f)

        val midSlicePixels = renderRectMaskPixels(highlightMix = 0f, sliced = 1f, trackVal = 0.5f)
        var redCount = 0
        for (c in midSlicePixels) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            if (r > 210 && g < 110 && b < 110) redCount++
        }
        assertTrue(redCount >= 20, "Expected visible strawberry-red slice stroke at mid-slice trackVal=0.5f")
    }

    @Test
    fun `s28 to s29 magicMove morph stays continuous across 0_25, 0_49, and 0_51 without midpoint jumps`() {
        for (morph in listOf(0.25f, 0.49f, 0.51f)) {
            val state = resolveOverhangSliceState(
                highlightMix = morph,
                sliced = 1f,
                trackFraction = 1f - morph,
            )
            assertTrue(state.severed, "Expected severed state at morph=$morph")
            assertEquals(1f, state.fallProgress, 0.0001f, "Severed hook must stay settled on floor at morph=$morph")
            assertEquals(138f, state.hookRotationDeg, 0.001f, "Severed hook rotation must not rewind at morph=$morph")
        }

        val p25 = renderRectMaskPixels(highlightMix = 0.25f, sliced = 1f, trackVal = 0.75f)
        val p47 = renderRectMaskPixels(highlightMix = 0.47f, sliced = 1f, trackVal = 0.53f)
        val p49 = renderRectMaskPixels(highlightMix = 0.49f, sliced = 1f, trackVal = 0.51f)
        val p51 = renderRectMaskPixels(highlightMix = 0.51f, sliced = 1f, trackVal = 0.49f)

        fun meanChannelDelta(a: IntArray, b: IntArray): Double {
            var sum = 0L
            for (i in a.indices) {
                val dr = kotlin.math.abs(((a[i] shr 16) and 0xFF) - ((b[i] shr 16) and 0xFF))
                val dg = kotlin.math.abs(((a[i] shr 8) and 0xFF) - ((b[i] shr 8) and 0xFF))
                val db = kotlin.math.abs((a[i] and 0xFF) - (b[i] and 0xFF))
                sum += dr + dg + db
            }
            return sum.toDouble() / (a.size * 3.0)
        }

        val deltaPreMid = meanChannelDelta(p47, p49)
        val deltaMid = meanChannelDelta(p49, p51)
        val deltaQuarterToMid = meanChannelDelta(p25, p49)
        assertTrue(
            deltaMid <= deltaPreMid * 1.35 + 0.5,
            "Expected continuous step across 0.49 -> 0.51 matching 0.47 -> 0.49 without midpoint pop " +
                "(deltaPreMid=$deltaPreMid, deltaMid=$deltaMid)",
        )
        assertTrue(
            deltaQuarterToMid > deltaMid * 2.0,
            "Expected 0.25 -> 0.49 delta ($deltaQuarterToMid) to far exceed 0.49 -> 0.51 delta ($deltaMid)",
        )
    }

    @Test
    fun `rolling metric counter advances place-value offset deterministically`() {
        assertEquals(1f, computeRollingDigitStripOffset(fromDigit = 1, toDigit = 4, progress = 0f), 0.001f)
        assertEquals(4f, computeRollingDigitStripOffset(fromDigit = 1, toDigit = 4, progress = 1f), 0.001f)
        val mid = computeRollingDigitStripOffset(fromDigit = 0, toDigit = 8, progress = 0.5f)
        assertTrue(mid in 4f..8f, "Expected eased mid-roll in 4..8, got $mid")
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `all 22 chapter 0-3 atomic smooth specimens render cleanly across every state, purpose, and reducedMotion`() {
        val reg = AllDocumentDecks.smoothEntrance
        val doc = loadClasspathDeckDocument(
            DeckEntry(
                id = reg.id,
                title = reg.title,
                resourcePath = reg.resourcePath,
                specimens = reg.specimens,
            ),
        )
        val themes = listOf(resolveDeckTheme(doc, "light"), resolveDeckTheme(doc, "dark"))

        data class RenderVariant(
            val ref: String,
            val params: Map<String, JsonElement>,
            val trackVal: Float = 1f,
            val width: Int = 640,
            val height: Int = 360,
            val overrideBg: Color? = null,
        )

        val variants = listOf(
            // 0..1: smooth.wordFadeText
            RenderVariant(
                SMOOTH_WORD_FADE_TEXT_REF,
                mapOf("text" to JsonPrimitive("Smooth entrance"), "variant" to JsonPrimitive("display"), "textColor" to JsonPrimitive("#F2F5FF")),
                height = 120,
                overrideBg = SmoothPalette.StrawberryRed,
            ),
            RenderVariant(
                SMOOTH_WORD_FADE_TEXT_REF,
                mapOf("text" to JsonPrimitive("a new text rabbit hole"), "variant" to JsonPrimitive("editorial"), "textColor" to JsonPrimitive("#1C231C")),
                height = 96,
                overrideBg = SmoothPalette.StrawberryRed,
            ),
            // 2..3: smooth.chatStream
            RenderVariant(SMOOTH_CHAT_STREAM_REF, mapOf("mode" to JsonPrimitive("smooth"))),
            RenderVariant(SMOOTH_CHAT_STREAM_REF, mapOf("mode" to JsonPrimitive("burst"))),
            // 4: smooth.aiChatAnswer (ShaderBrush phrases)
            RenderVariant(SMOOTH_AI_CHAT_ANSWER_REF, mapOf("mode" to JsonPrimitive("shaderBrush"), "sizeSp" to JsonPrimitive(16))),
            // 5..9: smooth.streamingPreview
            RenderVariant(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("5w")), height = 220),
            RenderVariant(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("400w")), height = 220),
            RenderVariant(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("shaderBrush")), height = 220),
            RenderVariant(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("digitTrap")), height = 220),
            RenderVariant(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("renderEffect")), height = 220),
            // 10..13: smooth.aiChatAnswer (digit guard, RenderEffect tail, frozen chip and ghost-copy frames)
            RenderVariant(SMOOTH_AI_CHAT_ANSWER_REF, mapOf("mode" to JsonPrimitive("digitTrap"), "sizeSp" to JsonPrimitive(16))),
            RenderVariant(SMOOTH_AI_CHAT_ANSWER_REF, mapOf("mode" to JsonPrimitive("renderEffect"), "sizeSp" to JsonPrimitive(16))),
            RenderVariant(
                SMOOTH_AI_CHAT_ANSWER_REF,
                mapOf("mode" to JsonPrimitive("renderEffect"), "sizeSp" to JsonPrimitive(16), "freeze" to JsonPrimitive(1.0), "chipMark" to JsonPrimitive(1.0)),
            ),
            RenderVariant(
                SMOOTH_AI_CHAT_ANSWER_REF,
                mapOf(
                    "mode" to JsonPrimitive("renderEffect"),
                    "sizeSp" to JsonPrimitive(16),
                    "freeze" to JsonPrimitive(1.0),
                    "failure" to JsonPrimitive(4.0),
                    "ghostMark" to JsonPrimitive(1.0),
                ),
            ),
            // 14..15: smooth.pipelineRippleStack
            RenderVariant(SMOOTH_PIPELINE_RIPPLE_STACK_REF, mapOf("cacheSpotlight" to JsonPrimitive(0.0), "basicTextHighlight" to JsonPrimitive(1.0))),
            RenderVariant(SMOOTH_PIPELINE_RIPPLE_STACK_REF, mapOf("cacheSpotlight" to JsonPrimitive(1.0), "basicTextHighlight" to JsonPrimitive(0.0), "cacheKeyReveal" to JsonPrimitive(1.0), "keyBust" to JsonPrimitive(1.0))),
            // 16..18: smooth.flowRowShapingTrap
            RenderVariant(SMOOTH_FLOW_ROW_SHAPING_TRAP_REF, mapOf("mode" to JsonPrimitive("ascii"))),
            RenderVariant(SMOOTH_FLOW_ROW_SHAPING_TRAP_REF, mapOf("mode" to JsonPrimitive("latinDetail"))),
            RenderVariant(SMOOTH_FLOW_ROW_SHAPING_TRAP_REF, mapOf("mode" to JsonPrimitive("arabicHebrew"))),
            // 19..20: smooth.colorProducerSample
            RenderVariant(SMOOTH_COLOR_PRODUCER_SAMPLE_REF, mapOf("hasBoldSpan" to JsonPrimitive(false)), height = 140),
            RenderVariant(SMOOTH_COLOR_PRODUCER_SAMPLE_REF, mapOf("hasBoldSpan" to JsonPrimitive(true)), height = 140),
            // 21..22: smooth.rollingCounter
            RenderVariant(
                SMOOTH_ROLLING_COUNTER_REF,
                mapOf("text" to JsonPrimitive("1 layout/s"), "fromText" to JsonPrimitive("1 layout/s"), "sizeSp" to JsonPrimitive(24), "tone" to JsonPrimitive("ink")),
                width = 320,
                height = 64,
            ),
            RenderVariant(
                SMOOTH_ROLLING_COUNTER_REF,
                mapOf("text" to JsonPrimitive("120 layouts/s"), "fromText" to JsonPrimitive("1 layout/s"), "sizeSp" to JsonPrimitive(24), "tone" to JsonPrimitive("danger")),
                width = 320,
                height = 64,
            ),
            // 23..28: smooth.burstReplayStage
            RenderVariant(SMOOTH_BURST_REPLAY_STAGE_REF, mapOf("mode" to JsonPrimitive("gentle"), "boxAlpha" to JsonPrimitive(0.0))),
            RenderVariant(SMOOTH_BURST_REPLAY_STAGE_REF, mapOf("mode" to JsonPrimitive("llmBurstSnap"), "astFix" to JsonPrimitive(0.0))),
            RenderVariant(SMOOTH_BURST_REPLAY_STAGE_REF, mapOf("mode" to JsonPrimitive("llmBurstSnap"), "astFix" to JsonPrimitive(1.0))),
            RenderVariant(SMOOTH_BURST_REPLAY_STAGE_REF, mapOf("mode" to JsonPrimitive("lagBehind"), "boxAlpha" to JsonPrimitive(1.0), "coalesceBug" to JsonPrimitive(0.0))),
            RenderVariant(SMOOTH_BURST_REPLAY_STAGE_REF, mapOf("mode" to JsonPrimitive("lagBehind"), "boxAlpha" to JsonPrimitive(1.0), "coalesceBug" to JsonPrimitive(1.0))),
            RenderVariant(SMOOTH_BURST_REPLAY_STAGE_REF, mapOf("mode" to JsonPrimitive("adaptive250ms"), "boxAlpha" to JsonPrimitive(1.0), "hugProgress" to JsonPrimitive(1.0))),
            // 29..31: smooth.rectMaskOverhang
            RenderVariant(SMOOTH_RECT_MASK_OVERHANG_REF, mapOf("highlightMix" to JsonPrimitive(0.0), "sliced" to JsonPrimitive(0.0)), trackVal = 0f),
            RenderVariant(SMOOTH_RECT_MASK_OVERHANG_REF, mapOf("highlightMix" to JsonPrimitive(0.0), "sliced" to JsonPrimitive(1.0)), trackVal = 0.7f),
            RenderVariant(SMOOTH_RECT_MASK_OVERHANG_REF, mapOf("highlightMix" to JsonPrimitive(1.0), "sliced" to JsonPrimitive(1.0)), trackVal = 1f),
            // 32..33: smooth.dragSelectDemo
            RenderVariant(SMOOTH_DRAG_SELECT_DEMO_REF, mapOf("reflected" to JsonPrimitive(false), "dragActive" to JsonPrimitive(true)), height = 180),
            RenderVariant(SMOOTH_DRAG_SELECT_DEMO_REF, mapOf("reflected" to JsonPrimitive(true), "dragActive" to JsonPrimitive(true)), height = 180),
            // 34..35: smooth.clipTailDemo
            RenderVariant(SMOOTH_CLIP_TAIL_DEMO_REF, mapOf("rtlMode" to JsonPrimitive(false)), height = 240),
            RenderVariant(SMOOTH_CLIP_TAIL_DEMO_REF, mapOf("rtlMode" to JsonPrimitive(true)), height = 240),
            // 36..37: smooth.skParagraphRunBug
            RenderVariant(SMOOTH_SK_PARAGRAPH_RUN_BUG_REF, mapOf("fadeTriggered" to JsonPrimitive(false)), trackVal = 0f),
            RenderVariant(SMOOTH_SK_PARAGRAPH_RUN_BUG_REF, mapOf("fadeTriggered" to JsonPrimitive(true)), trackVal = 0.85f),
            // 38..41: smooth.scriptParityRow
            RenderVariant(SMOOTH_SCRIPT_PARITY_ROW_REF, mapOf("script" to JsonPrimitive("latin"), "diffOverlayAlpha" to JsonPrimitive(0.0)), height = 110),
            RenderVariant(SMOOTH_SCRIPT_PARITY_ROW_REF, mapOf("script" to JsonPrimitive("devanagari"), "diffOverlayAlpha" to JsonPrimitive(0.0)), height = 110),
            RenderVariant(SMOOTH_SCRIPT_PARITY_ROW_REF, mapOf("script" to JsonPrimitive("devanagari"), "diffOverlayAlpha" to JsonPrimitive(1.0)), height = 110),
            RenderVariant(SMOOTH_SCRIPT_PARITY_ROW_REF, mapOf("script" to JsonPrimitive("thaiTibetan"), "diffOverlayAlpha" to JsonPrimitive(1.0)), height = 110),
            // 42..45: smooth.thaiIcuBreaker
            RenderVariant(SMOOTH_THAI_ICU_BREAKER_REF, mapOf("sample" to JsonPrimitive("thai"), "icuMix" to JsonPrimitive(0.0)), trackVal = 0f),
            RenderVariant(SMOOTH_THAI_ICU_BREAKER_REF, mapOf("sample" to JsonPrimitive("thai"), "icuMix" to JsonPrimitive(1.0)), trackVal = 1f),
            RenderVariant(SMOOTH_THAI_ICU_BREAKER_REF, mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(0.0))),
            RenderVariant(SMOOTH_THAI_ICU_BREAKER_REF, mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(1.0))),
            // 46: smooth.pixelDiffStage
            RenderVariant(SMOOTH_PIXEL_DIFF_STAGE_REF, emptyMap(), overrideBg = SmoothPalette.Turquoise),
            // 47..48: smooth.devanagariAndAatWalls
            RenderVariant(SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF, mapOf("scriptMix" to JsonPrimitive(0.0)), height = 380),
            RenderVariant(SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF, mapOf("scriptMix" to JsonPrimitive(1.0)), height = 380),
            // 49: smooth.lieMeltShader
            RenderVariant(SMOOTH_LIE_MELT_SHADER_REF, emptyMap(), trackVal = 0.55f, overrideBg = SmoothPalette.OliveInk),
            // 50..53: smooth.fourPassExploded
            RenderVariant(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(1.0)), height = 420),
            RenderVariant(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(2.0)), height = 420),
            RenderVariant(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(3.0)), height = 420),
            RenderVariant(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(4.0)), height = 420),
            // 54: smooth.fifteenScriptWall
            RenderVariant(SMOOTH_FIFTEEN_SCRIPT_WALL_REF, emptyMap(), width = 960, height = 460),
            // 55..57: smooth.inlineCodeChipDemo
            RenderVariant(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, mapOf("fixMix" to JsonPrimitive(0.0), "polishMix" to JsonPrimitive(0.0)), width = 860, height = 260),
            RenderVariant(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, mapOf("fixMix" to JsonPrimitive(1.0), "polishMix" to JsonPrimitive(0.0)), width = 860, height = 260),
            RenderVariant(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, mapOf("fixMix" to JsonPrimitive(1.0), "polishMix" to JsonPrimitive(1.0)), width = 860, height = 260),
        )

        val purposes = listOf(RenderPurpose.Present, RenderPurpose.Still, RenderPurpose.Video)
        val lightPresentSamples = LinkedHashMap<String, IntArray>()
        for ((variantIndex, variant) in variants.withIndex()) {
            val decl = assertNotNull(reg.specimens.find(variant.ref), "Missing specimen ${variant.ref}")
            assertTrue(
                ParamResolver.validateMap(decl.params, variant.params).isEmpty(),
                "Invalid params ${variant.params} on ${variant.ref}",
            )
            val w = variant.width
            val h = variant.height
            for ((themeIndex, theme) in themes.withIndex()) {
                val bg = variant.overrideBg ?: theme.colors.background
                for (purpose in purposes) {
                    for (reducedMotion in listOf(false, true)) {
                        val session = when (purpose) {
                            RenderPurpose.Present -> RenderSession.forPresent(
                                createLoadedTestDeckStore(doc),
                                freeClockMillis = { 3_150L },
                            )
                            RenderPurpose.Still -> RenderSession.forStill(doc)
                            RenderPurpose.Video -> RenderSession.forVideo(doc)
                        }
                        val scope = DocumentSpecimenScope(
                            slideId = "test",
                            nodeId = "n1",
                            specimenRef = variant.ref,
                            session = session,
                            clock = DeckClock(DocSegment.Rest("test", 0), 0f, 0f),
                            beatsCount = 2,
                            fromParams = variant.params,
                            toParams = null,
                            paramProgress = 1f,
                            trackProgressProvider = { variant.trackVal },
                            emittedFrameIndex = if (purpose == RenderPurpose.Video) 95L else null,
                            exportFps = if (purpose == RenderPurpose.Video) 30 else null,
                            theme = theme,
                            effectiveBackground = bg,
                            reducedMotion = reducedMotion,
                        )
                        val scene = ImageComposeScene(width = w, height = h, density = Density(1f)) {
                            Box(modifier = Modifier.size(w.dp, h.dp).background(bg)) {
                                with(scope) {
                                    decl.content(this)
                                }
                            }
                        }
                        try {
                            val image = scene.render(0L)
                            try {
                                val bmp = Bitmap()
                                bmp.allocPixels(ImageInfo.makeN32(w, h, ColorAlphaType.PREMUL))
                                assertTrue(image.readPixels(bmp, 0, 0))
                                val bytes = assertNotNull(bmp.readPixels())
                                val padX = (w / 26).coerceAtLeast(8)
                                val padY = (h / 15).coerceAtLeast(6)
                                val stepX = (w / 92).coerceIn(3, 7)
                                val stepY = (h / 52).coerceIn(2, 7)
                                val xs = padX until (w - padX) step stepX
                                val ys = padY until (h - padY) step stepY
                                val interiorSamples = ArrayList<Int>(4096)
                                val colorCounts = HashMap<Int, Int>()
                                for (y in ys) {
                                    for (x in xs) {
                                        val off = (y * w + x) * 4
                                        val c = ((bytes[off + 2].toInt() and 0xFF) shl 16) or
                                            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
                                            (bytes[off].toInt() and 0xFF)
                                        interiorSamples += c
                                        colorCounts[c] = (colorCounts[c] ?: 0) + 1
                                    }
                                }
                                val dominantColor = colorCounts.maxBy { it.value }.key
                                val nonDominantCount = interiorSamples.count { it != dominantColor }
                                val nonDominantPct = nonDominantCount * 100f / interiorSamples.size
                                assertTrue(
                                    colorCounts.size >= 2 && nonDominantPct >= 1.5f,
                                    "${variant.ref} (theme=${theme.name}, $purpose, rm=$reducedMotion) produced nearly empty interior frame (nonDom=$nonDominantCount/${interiorSamples.size})",
                                )
                                if (themeIndex == 0 && purpose == RenderPurpose.Present && !reducedMotion) {
                                    lightPresentSamples["$variantIndex:${variant.ref}"] = interiorSamples.toIntArray()
                                }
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
        val stateDiffPairs = listOf(
            "2:$SMOOTH_CHAT_STREAM_REF" to "3:$SMOOTH_CHAT_STREAM_REF",
            "5:$SMOOTH_STREAMING_PREVIEW_REF" to "6:$SMOOTH_STREAMING_PREVIEW_REF",
            "7:$SMOOTH_STREAMING_PREVIEW_REF" to "8:$SMOOTH_STREAMING_PREVIEW_REF",
            "10:$SMOOTH_AI_CHAT_ANSWER_REF" to "11:$SMOOTH_AI_CHAT_ANSWER_REF",
            "12:$SMOOTH_AI_CHAT_ANSWER_REF" to "13:$SMOOTH_AI_CHAT_ANSWER_REF",
            "14:$SMOOTH_PIPELINE_RIPPLE_STACK_REF" to "15:$SMOOTH_PIPELINE_RIPPLE_STACK_REF",
            "16:$SMOOTH_FLOW_ROW_SHAPING_TRAP_REF" to "17:$SMOOTH_FLOW_ROW_SHAPING_TRAP_REF",
            "19:$SMOOTH_COLOR_PRODUCER_SAMPLE_REF" to "20:$SMOOTH_COLOR_PRODUCER_SAMPLE_REF",
            "21:$SMOOTH_ROLLING_COUNTER_REF" to "22:$SMOOTH_ROLLING_COUNTER_REF",
            "24:$SMOOTH_BURST_REPLAY_STAGE_REF" to "25:$SMOOTH_BURST_REPLAY_STAGE_REF",
            "26:$SMOOTH_BURST_REPLAY_STAGE_REF" to "27:$SMOOTH_BURST_REPLAY_STAGE_REF",
            "29:$SMOOTH_RECT_MASK_OVERHANG_REF" to "30:$SMOOTH_RECT_MASK_OVERHANG_REF",
            "32:$SMOOTH_DRAG_SELECT_DEMO_REF" to "33:$SMOOTH_DRAG_SELECT_DEMO_REF",
            "34:$SMOOTH_CLIP_TAIL_DEMO_REF" to "35:$SMOOTH_CLIP_TAIL_DEMO_REF",
            "36:$SMOOTH_SK_PARAGRAPH_RUN_BUG_REF" to "37:$SMOOTH_SK_PARAGRAPH_RUN_BUG_REF",
            "39:$SMOOTH_SCRIPT_PARITY_ROW_REF" to "40:$SMOOTH_SCRIPT_PARITY_ROW_REF",
            "42:$SMOOTH_THAI_ICU_BREAKER_REF" to "43:$SMOOTH_THAI_ICU_BREAKER_REF",
            "44:$SMOOTH_THAI_ICU_BREAKER_REF" to "45:$SMOOTH_THAI_ICU_BREAKER_REF",
            "47:$SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF" to "48:$SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF",
            "50:$SMOOTH_FOUR_PASS_EXPLODED_REF" to "51:$SMOOTH_FOUR_PASS_EXPLODED_REF",
            "52:$SMOOTH_FOUR_PASS_EXPLODED_REF" to "53:$SMOOTH_FOUR_PASS_EXPLODED_REF",
            "55:$SMOOTH_INLINE_CODE_CHIP_DEMO_REF" to "56:$SMOOTH_INLINE_CODE_CHIP_DEMO_REF",
            "56:$SMOOTH_INLINE_CODE_CHIP_DEMO_REF" to "57:$SMOOTH_INLINE_CODE_CHIP_DEMO_REF",
        )
        for ((aKey, bKey) in stateDiffPairs) {
            val a = assertNotNull(lightPresentSamples[aKey], "Missing sample $aKey")
            val b = assertNotNull(lightPresentSamples[bKey], "Missing sample $bKey")
            val diffCount = a.indices.count { a[it] != b[it] }
            assertTrue(diffCount >= 25, "Expected meaningful interior visual diff between $aKey and $bKey, got $diffCount sampled px")
        }
    }

    @Test
    fun `smooth-entrance deck has 79 slides, 187 beats, zero eyebrows or chapter tags, speaker notes on every beat, and zero lint errors or warnings`() {
        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val decoded = DeckDocumentCodec.decode(
            rawText = raw,
            specimens = reg.specimens,
            effects = BuildEffectRegistry.Standard,
        ) as DeckDecodeResult.Success
        val doc: DeckDocument = decoded.document

        assertEquals((1..79).map { String.format(Locale.US, "s%02d", it) }, doc.slides.map { it.id })
        assertEquals(187, doc.slides.sumOf { it.beats.size })
        for (slide in doc.slides) {
            for (node in slide.nodes) {
                assertFalse(node.id.endsWith(":eyebrow"), "${slide.id}/${node.id} must not contain eyebrow nodes")
                val textVal = node.text?.value?.plainText.orEmpty()
                assertFalse(
                    textVal.contains("CHAPTER", ignoreCase = true),
                    "${slide.id}/${node.id} must not contain chapter indications: $textVal",
                )
            }
            for ((idx, beat) in slide.beats.withIndex()) {
                assertTrue(
                    !beat.notes.isNullOrBlank(),
                    "${slide.id}@beat$idx must carry non-blank speaker notes",
                )
            }
        }

        runBlocking {
            DocumentDeckLintEngine(
                specimens = reg.specimens,
                effects = BuildEffectRegistry.Standard,
            ).use { engine ->
                val report = engine.lintFullDeck(
                    document = doc,
                    themeNames = listOf("light", "dark"),
                )
                val errors = report.issues.filter { it.severity == LintSeverity.Error }
                val warnings = report.issues.filter { it.severity == LintSeverity.Warning }
                assertEquals(emptyList(), errors, "Expected 0 lint errors, got: $errors")
                assertEquals(emptyList(), warnings, "Expected 0 lint warnings, got: $warnings")
            }
        }
    }

    @Test
    fun `s17 and s28 use glass loupes with emerge enter builds and clean framing`() {
        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val doc = (DeckDocumentCodec.decode(
            rawText = raw,
            specimens = reg.specimens,
            effects = BuildEffectRegistry.Standard,
        ) as DeckDecodeResult.Success).document

        val s17LoupeNode = doc.slides.first { it.id == "s17" }.nodes.first { it.loupe != null }
        val s17Loupe = assertNotNull(s17LoupeNode.loupe)
        assertTrue(s17Loupe.isGlass, "s17 loupe must use glass mode")
        assertEquals("roundedRect", s17Loupe.shape)
        assertEquals(2.0, assertNotNull(s17Loupe.maxZoom), 0.01)
        assertEquals(2.0, s17Loupe.resolvedZoom, 0.01)
        assertNotNull(s17Loupe.anchor, "s17 glass loupe must declare an explicit anchor so Beat 1 & 2 glide smoothly")
        assertTrue(
            s17LoupeNode.builds.any { it is Build.Enter && it.beat == 0 && it.effect == LoupeGlass.EMERGE },
            "s17 glass loupe must enter with emerge on beat 0",
        )
        assertTrue(
            s17LoupeNode.builds.any { it is Build.Change && it.beat == 1 && "loupe" in it.set },
            "s17 glass loupe must glide anchor to T|o on beat 1",
        )
        assertTrue(
            s17LoupeNode.builds.any { it is Build.Change && it.beat == 2 && "loupe" in it.set },
            "s17 glass loupe must glide anchor to ZWJ emoji on beat 2",
        )

        val s28LoupeNode = doc.slides.first { it.id == "s28" }.nodes.first { it.loupe != null }
        val s28Loupe = assertNotNull(s28LoupeNode.loupe)
        assertTrue(s28Loupe.isGlass, "s28 loupe must use glass mode")
        assertEquals("roundedRect", s28Loupe.shape)
        assertEquals(2.2, assertNotNull(s28Loupe.maxZoom), 0.01)
        assertNotNull(s28Loupe.anchor, "s28 glass loupe must declare an explicit anchor (it starts over the p descender cut)")
        assertTrue(
            s28LoupeNode.builds.any { it is Build.Enter && it.beat == 1 && it.effect == LoupeGlass.EMERGE },
            "s28 glass loupe must stay hidden on beat 0 and emerge on beat 1",
        )
    }

    @Test
    fun `smooth-entrance themes enforce strict 7-color Soft Olive customCodeScheme without teal`() {
        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val doc = (DeckDocumentCodec.decode(
            rawText = raw,
            specimens = reg.specimens,
            effects = BuildEffectRegistry.Standard,
        ) as DeckDecodeResult.Success).document

        // The six Soft Olive code colours plus the deck's slate secondary highlight (used for functions).
        val allowedCodeHexes = setOf("#F2F5FF", "#1C231C", "#434C44", "#727D71", "#FB3640", "#F5E960", "#5B7BA6")
        for (themeName in listOf("light", "dark")) {
            val scheme = assertNotNull(doc.themes[themeName]?.customCodeScheme, "Theme $themeName missing customCodeScheme")
            assertTrue(scheme.background.uppercase() in allowedCodeHexes)
            assertTrue(scheme.foreground.uppercase() in allowedCodeHexes)
            scheme.selectionBackground?.let { assertTrue(it.uppercase() in allowedCodeHexes) }
            scheme.lineHighlightBackground?.let { assertTrue(it.uppercase() in allowedCodeHexes) }
            scheme.lineNumberForeground?.let { assertTrue(it.uppercase() in allowedCodeHexes) }
            for ((tokenKey, tokenStyle) in scheme.tokens) {
                tokenStyle.fg?.let { fg ->
                    assertTrue(
                        fg.uppercase() in allowedCodeHexes,
                        "Token '$tokenKey' in theme $themeName uses non-Soft-Olive/teal color $fg",
                    )
                }
                tokenStyle.bg?.let { bg ->
                    assertTrue(
                        bg.uppercase() in allowedCodeHexes,
                        "Token '$tokenKey' bg in theme $themeName uses forbidden color $bg",
                    )
                }
            }
        }
    }

    @Test
    fun `atomic smooth specimens declare tracks and loops only where genuinely needed`() {
        val specimens = AllDocumentDecks.smoothEntrance.specimens

        val wordFade = assertNotNull(specimens.find(SMOOTH_WORD_FADE_TEXT_REF))
        assertTrue(wordFade.loops.isEmpty(), "smooth.wordFadeText must not loop infinitely")
        val entrance = assertNotNull(wordFade.track("entrance"), "Expected beat-1 'entrance' track on smooth.wordFadeText")
        assertEquals(1, entrance.beat)
        for (name in listOf("text", "variant", "textColor", "wordStaggerMs", "wordFadeMs")) {
            assertNotNull(wordFade.param(name), "Expected param '$name' on smooth.wordFadeText")
        }

        val rolling = assertNotNull(specimens.find(SMOOTH_ROLLING_COUNTER_REF))
        assertTrue(rolling.loops.isEmpty(), "smooth.rollingCounter must drive once via beat track, not an ambient loop")
        assertNotNull(rolling.track("roll"), "Expected 'roll' track on smooth.rollingCounter")

        val clipTail = assertNotNull(specimens.find(SMOOTH_CLIP_TAIL_DEMO_REF))
        assertTrue(clipTail.loops.isEmpty(), "smooth.clipTailDemo is tap-interactive and must declare no ambient loop")

        val dragDecl = assertNotNull(specimens.find(SMOOTH_DRAG_SELECT_DEMO_REF))
        assertTrue(dragDecl.loops.isEmpty(), "smooth.dragSelectDemo drives via one-shot 'drag' beat track")
        assertEquals(1, dragDecl.track("drag")?.beat)
        assertEquals(2_400, dragDecl.track("drag")?.durationMs)

        val parityRow = assertNotNull(specimens.find(SMOOTH_SCRIPT_PARITY_ROW_REF))
        assertTrue(parityRow.loops.isEmpty(), "smooth.scriptParityRow must declare no ambient loop")

        val chatDecl = assertNotNull(specimens.find(SMOOTH_CHAT_STREAM_REF))
        // Settled hold + 250 ms wrap fade-out live inside the active 8 s cycle (pauseMs = 0).
        assertEquals(8_000L, chatDecl.loop("time")?.periodMs)
        assertEquals(0L, chatDecl.loop("time")?.pauseMs)

        val burstDecl = assertNotNull(specimens.find(SMOOTH_BURST_REPLAY_STAGE_REF))
        assertEquals(2_000L, burstDecl.loop("time")?.pauseMs)

        val thaiDecl = assertNotNull(specimens.find(SMOOTH_THAI_ICU_BREAKER_REF))
        assertEquals(3_600L, thaiDecl.loop("time")?.periodMs)
        assertEquals(1, thaiDecl.track("icuReveal")?.beat)

        val diffStageDecl = assertNotNull(specimens.find(SMOOTH_PIXEL_DIFF_STAGE_REF))
        assertEquals(4_500L, diffStageDecl.loop("time")?.periodMs)

        val lieDecl = assertNotNull(specimens.find(SMOOTH_LIE_MELT_SHADER_REF))
        assertTrue(lieDecl.loops.isEmpty(), "smooth.lieMeltShader drives via one-shot 'melt' track")
        assertEquals(4_500, lieDecl.track("melt")?.durationMs)

        val wallDecl = assertNotNull(specimens.find(SMOOTH_FIFTEEN_SCRIPT_WALL_REF))
        assertEquals(9_000L, wallDecl.loop("time")?.periodMs)

        assertTrue(
            computeThaiWordRanges(THAI_SAMPLE_PARAGRAPH).size >= 8,
            "Thai BreakIterator / fallback must segment THAI_SAMPLE_PARAGRAPH into >= 8 words",
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderSmoothSpecimenPixels(
        ref: String,
        params: Map<String, JsonElement> = emptyMap(),
        trackVal: Float = 1f,
        width: Int = 800,
        height: Int = 420,
        purpose: RenderPurpose = RenderPurpose.Present,
        reducedMotion: Boolean = false,
        bg: Color = SmoothPalette.GhostWhite,
        freeClockMillis: () -> Long = { 2_800L },
    ): IntArray {
        val reg = AllDocumentDecks.smoothEntrance
        val doc = loadClasspathDeckDocument(
            DeckEntry(id = reg.id, title = reg.title, resourcePath = reg.resourcePath, specimens = reg.specimens),
        )
        val decl = assertNotNull(reg.specimens.find(ref))
        val theme = resolveDeckTheme(doc, "light")
        val session = when (purpose) {
            RenderPurpose.Present -> RenderSession.forPresent(createLoadedTestDeckStore(doc), freeClockMillis = freeClockMillis)
            RenderPurpose.Still -> RenderSession.forStill(doc)
            RenderPurpose.Video -> RenderSession.forVideo(doc)
        }
        val scope = DocumentSpecimenScope(
            slideId = "test",
            nodeId = "n1",
            specimenRef = ref,
            session = session,
            clock = DeckClock(DocSegment.Rest("test", 0), 0f, 0f),
            beatsCount = 2,
            fromParams = params,
            toParams = null,
            paramProgress = 1f,
            trackProgressProvider = { trackVal },
            emittedFrameIndex = null,
            exportFps = null,
            theme = theme,
            effectiveBackground = bg,
            reducedMotion = reducedMotion,
        )
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            Box(modifier = Modifier.size(width.dp, height.dp).background(bg)) {
                with(scope) { decl.content(this) }
            }
        }
        try {
            val image = scene.render(0L)
            try {
                val bmp = Bitmap()
                bmp.allocPixels(ImageInfo.makeN32(width, height, ColorAlphaType.PREMUL))
                assertTrue(image.readPixels(bmp, 0, 0))
                val bytes = assertNotNull(bmp.readPixels())
                return IntArray(width * height) { p ->
                    val i = p * 4
                    val b = bytes[i].toInt() and 0xFF
                    val g = bytes[i + 1].toInt() and 0xFF
                    val r = bytes[i + 2].toInt() and 0xFF
                    (r shl 16) or (g shl 8) or b
                }
            } finally {
                image.close()
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `s47 lieMeltShader SkSL melts deterministically at Still and stays crisp under reducedMotion`() {
        val crispZero = renderSmoothSpecimenPixels(
            ref = SMOOTH_LIE_MELT_SHADER_REF,
            trackVal = 0f,
            width = 760,
            height = 420,
            purpose = RenderPurpose.Present,
            reducedMotion = false,
            bg = SmoothPalette.OliveInk,
        )
        val reduced = renderSmoothSpecimenPixels(
            ref = SMOOTH_LIE_MELT_SHADER_REF,
            trackVal = 0.55f,
            width = 760,
            height = 420,
            purpose = RenderPurpose.Present,
            reducedMotion = true,
            bg = SmoothPalette.OliveInk,
        )
        val stillMelted = renderSmoothSpecimenPixels(
            ref = SMOOTH_LIE_MELT_SHADER_REF,
            trackVal = 0f,
            width = 760,
            height = 420,
            purpose = RenderPurpose.Still,
            reducedMotion = false,
            bg = SmoothPalette.OliveInk,
        )

        assertTrue(crispZero.contentEquals(reduced), "reducedMotion=true must render crisp static LIE identical to track=0")
        val diffFromCrisp = crispZero.indices.count { crispZero[it] != stillMelted[it] }
        assertTrue(diffFromCrisp >= 1_200, "Still melt (0.55f) must visibly displace/drip pixels relative to crisp (diff=$diffFromCrisp)")
    }

    @Test
    fun `s44 pixelDiffStage emits zero red diff pixels while s45 devanagariAndAatWalls emits red diff pixels on both beats`() {
        fun countRedPixels(pixels: IntArray): Int = pixels.count { c ->
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            r > 205 && g < 110 && b < 110
        }

        val s44Pixels = renderSmoothSpecimenPixels(
            ref = SMOOTH_PIXEL_DIFF_STAGE_REF,
            width = 960,
            height = 360,
            purpose = RenderPurpose.Still,
            bg = SmoothPalette.Turquoise,
        )
        assertEquals(0, countRedPixels(s44Pixels), "s44 Latin parity stage must emit 0 red diff pixels")

        val s45DevPixels = renderSmoothSpecimenPixels(
            ref = SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF,
            params = mapOf("scriptMix" to JsonPrimitive(0.0)),
            width = 960,
            height = 380,
            purpose = RenderPurpose.Still,
        )
        val s45AraPixels = renderSmoothSpecimenPixels(
            ref = SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF,
            params = mapOf("scriptMix" to JsonPrimitive(1.0)),
            width = 960,
            height = 380,
            purpose = RenderPurpose.Still,
        )
        assertTrue(countRedPixels(s45DevPixels) >= 250, "s45 Devanagari <34 px must emit visible SkSL red diff pixels")
        assertTrue(countRedPixels(s45AraPixels) >= 400, "s45 SF Arabic / Google Sans AAT must emit visible SkSL red diff pixels")

        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val doc = (DeckDocumentCodec.decode(raw, reg.specimens, BuildEffectRegistry.Standard) as DeckDecodeResult.Success).document
        val s45Node = doc.slides.first { it.id == "s45" }.nodes.first { it.id == "s45:devanagari-aat" }
        assertEquals("pointer", s45Node.interactive, "s45:devanagari-aat must declare interactive=\"pointer\"")
    }

    @Test
    fun `s49 to s50 and s52 to s53 magicMove morphs stay continuous across 0_47, 0_49, and 0_51 without midpoint snaps`() {
        fun meanChannelDelta(a: IntArray, b: IntArray): Double {
            var sum = 0L
            for (i in a.indices) {
                sum += kotlin.math.abs(((a[i] shr 16) and 0xFF) - ((b[i] shr 16) and 0xFF))
                sum += kotlin.math.abs(((a[i] shr 8) and 0xFF) - ((b[i] shr 8) and 0xFF))
                sum += kotlin.math.abs((a[i] and 0xFF) - (b[i] and 0xFF))
            }
            return sum.toDouble() / (a.size * 3.0)
        }

        // 1. smooth.fourPassExploded across s49 (activePass=2) -> s50 (activePass=3)
        val pass47 = renderSmoothSpecimenPixels(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(2.47)), width = 640, height = 420)
        val pass49 = renderSmoothSpecimenPixels(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(2.49)), width = 640, height = 420)
        val pass51 = renderSmoothSpecimenPixels(SMOOTH_FOUR_PASS_EXPLODED_REF, mapOf("activePass" to JsonPrimitive(2.51)), width = 640, height = 420)
        val passPreMid = meanChannelDelta(pass47, pass49)
        val passMid = meanChannelDelta(pass49, pass51)
        assertTrue(
            passMid <= passPreMid * 1.45 + 0.5,
            "fourPassExploded must not snap at 2.5 midpoint (pre=$passPreMid, mid=$passMid)",
        )

        // 2. smooth.inlineCodeChipDemo across s52 (fixMix=0) -> s53 (fixMix=1)
        val chip47 = renderSmoothSpecimenPixels(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, mapOf("fixMix" to JsonPrimitive(0.47)), width = 860, height = 260)
        val chip49 = renderSmoothSpecimenPixels(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, mapOf("fixMix" to JsonPrimitive(0.49)), width = 860, height = 260)
        val chip51 = renderSmoothSpecimenPixels(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, mapOf("fixMix" to JsonPrimitive(0.51)), width = 860, height = 260)
        val chipPreMid = meanChannelDelta(chip47, chip49)
        val chipMid = meanChannelDelta(chip49, chip51)
        assertTrue(
            chipMid <= chipPreMid * 1.45 + 0.5,
            "inlineCodeChipDemo must not snap at 0.5 midpoint (pre=$chipPreMid, mid=$chipMid)",
        )

        val chipMetrics = resolveInlineChipMetrics(
            fixMix = 0.5f,
            polishMix = 0.5f,
            crushedBandPx = 14f,
            tallestBandPx = 34f,
            twoDpPx = 2f,
            threeDpPx = 3f,
            eightDpPx = 8f,
        )
        assertEquals(25f, chipMetrics.bandHeightPx, 0.01f)
        assertEquals(0.2f, chipMetrics.neighborSpacingEm, 0.001f)

        // Verify line count and line-end offsets remain 100% identical across fixMix 0.0f..1.0f step 0.1f
        val proseFamily = SmoothFonts.bodyStyle(30f).fontFamily
        val monoFamily = SmoothFonts.monoStyle(26f).fontFamily
        val sansFamily = SmoothFonts.googleSansStyle(26f).fontFamily
        val emojiFamily = SmoothFonts.emojiStyle(26f).fontFamily
        val measurer = TextMeasurer(
            defaultFontFamilyResolver = createFontFamilyResolver(),
            defaultDensity = Density(1f),
            defaultLayoutDirection = LayoutDirection.Ltr,
            cacheSize = 16,
        )
        var expectedLineCount: Int? = null
        var expectedLineEnds: List<Int>? = null
        for (step in 0..10) {
            val fix = step / 10f
            val spec = buildInlineCodeChipSpec(
                fixMix = fix,
                polishMix = 0f,
                inkColor = SmoothPalette.OliveInk,
                proseFontFamily = proseFamily,
                monoFontFamily = monoFamily,
                sansFontFamily = sansFamily,
                emojiFontFamily = emojiFamily,
            )
            val measured = measurer.measure(
                text = spec.chipAnnotated,
                style = spec.baseStyle,
                constraints = Constraints(maxWidth = INLINE_CHIP_WRAP_WIDTH_DP),
            )
            val lineEnds = (0 until measured.lineCount).map { measured.getLineEnd(it) }
            if (expectedLineCount == null) {
                expectedLineCount = measured.lineCount
                expectedLineEnds = lineEnds
                assertEquals(2, measured.lineCount, "Expected clean 2-line chip wrap at fixMix=$fix, got lineEnds=$lineEnds")
            } else {
                assertEquals(expectedLineCount, measured.lineCount, "Line count changed at fixMix=$fix")
                assertEquals(expectedLineEnds, lineEnds, "Line-end offsets snapped at fixMix=$fix")
            }
        }
    }

    @Test
    fun `s52 and s53 use shared glass loupes with roundedRect framing and magicMove handoff`() {
        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val doc = (DeckDocumentCodec.decode(raw, reg.specimens, BuildEffectRegistry.Standard) as DeckDecodeResult.Success).document

        val s52 = doc.slides.first { it.id == "s52" }
        val s53 = doc.slides.first { it.id == "s53" }
        assertEquals(TransitionType.MagicMove, s52.transition?.type)

        for (slide in listOf(s52, s53)) {
            val loupeNode = assertNotNull(slide.nodes.firstOrNull { it.id == "s52-s53:loupe-stage" })
            val loupe = assertNotNull(loupeNode.loupe)
            assertTrue(loupe.isGlass, "${slide.id} loupe must use glass mode")
            assertEquals("roundedRect", loupe.shape)
            assertNotNull(loupe.anchor)
            val maxZoom = assertNotNull(loupe.maxZoom)
            assertTrue(maxZoom >= 1.8, "${slide.id} loupe maxZoom must pop at >= 1.8x (was $maxZoom)")
        }
    }

    @Test
    fun `s44 pixelDiffStage paragraph fits cleanly inside s44 diff-stage height without vertical overflow`() {
        val reg = AllDocumentDecks.smoothEntrance
        val raw = javaClass.classLoader.getResourceAsStream(reg.resourcePath)!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val doc = (DeckDocumentCodec.decode(raw, reg.specimens, BuildEffectRegistry.Standard) as DeckDecodeResult.Success).document
        val diffStage = doc.slides.first { it.id == "s44" }.nodes.first { it.id == "s44:diff-stage" }
        val frame = assertNotNull(diffStage.frame)
        val wPx = (assertNotNull(frame.w) - 48.0).toInt()
        val hPx = (assertNotNull(frame.h) - 36.0).toInt()

        val measurer = TextMeasurer(
            defaultFontFamilyResolver = createFontFamilyResolver(),
            defaultDensity = Density(1f),
            defaultLayoutDirection = LayoutDirection.Ltr,
            cacheSize = 4,
        )
        val layout = measureLatinParityParagraph(measurer = measurer, maxWidthPx = wPx)
        assertTrue(
            layout.size.height <= hPx,
            "s44 Latin parity paragraph must fit without vertical overflow (layout.size.height=${layout.size.height} > hPx=$hPx)",
        )
    }

    @Test
    fun `s51 fifteenScriptWall loop wraps continuously from 4499 ms to 0 ms with zero blink`() {
        for (itemIdx in FIFTEEN_SCRIPTS.indices) {
            val tokCount = FIFTEEN_SCRIPTS[itemIdx].tokens.size
            for (tokIdx in 0 until tokCount) {
                val atEnd = computeFifteenScriptWordAlpha(itemIdx, tokIdx, tokCount, cycleMs = 4_499L, reducedMotion = false)
                val atStart = computeFifteenScriptWordAlpha(itemIdx, tokIdx, tokCount, cycleMs = 0L, reducedMotion = false)
                assertEquals(
                    atStart,
                    atEnd,
                    0.002f,
                    "Word ($itemIdx,$tokIdx) must return continuously to cycleMs=0 alpha at cycleMs=4499",
                )
            }
        }

        val frameEnd = renderSmoothSpecimenPixels(
            ref = SMOOTH_FIFTEEN_SCRIPT_WALL_REF,
            width = 1280,
            height = 560,
            purpose = RenderPurpose.Present,
            reducedMotion = false,
            freeClockMillis = { 4_499L },
        )
        val frameStart = renderSmoothSpecimenPixels(
            ref = SMOOTH_FIFTEEN_SCRIPT_WALL_REF,
            width = 1280,
            height = 560,
            purpose = RenderPurpose.Present,
            reducedMotion = false,
            freeClockMillis = { 0L },
        )
        var sumDelta = 0L
        for (i in frameEnd.indices) {
            sumDelta += kotlin.math.abs(((frameEnd[i] shr 16) and 0xFF) - ((frameStart[i] shr 16) and 0xFF))
            sumDelta += kotlin.math.abs(((frameEnd[i] shr 8) and 0xFF) - ((frameStart[i] shr 8) and 0xFF))
            sumDelta += kotlin.math.abs((frameEnd[i] and 0xFF) - (frameStart[i] and 0xFF))
        }
        val meanDelta = sumDelta.toDouble() / (frameEnd.size * 3.0)
        assertTrue(
            meanDelta < 1.0,
            "s51 4499 ms -> 0 ms loop wrap must be continuous with mean RGB delta < 1.0 (was $meanDelta)",
        )
    }

    @Test
    fun `option A phrase tween engine segments phrases, applies power-law backpressure, and fades cleanly`() {
        val longRun = "a".repeat(65)
        val longPhrases = segmentPhrases(longRun, maxCodePoints = 30)
        assertEquals(3, longPhrases.size, "65 ASCII chars with max 30 must produce 3 phrases")
        assertTrue(longPhrases.all { (it.end - it.start) <= 30 })

        val cjkRun = "漢字漢字漢字漢字"
        val cjkPhrases = segmentPhrases(cjkRun, maxCodePoints = 30)
        assertTrue(cjkPhrases.size >= 2, "8 CJK chars must split once run exceeds 5")

        assertEquals(0f, fastOutSlowIn(0f), 0.001f)
        assertEquals(1f, fastOutSlowIn(1f), 0.001f)
        assertTrue(fastOutSlowIn(0.5f) > 0.5f, "FastOutSlowIn must lead linear midpoint")

        val doc = SHARED_OPTION_PREVIEW_DOC
        val stream = buildDeterministicChunks(doc.flatText, seed = 1_234)
        val schedule = buildPhraseTweenSchedule(fullText = doc.flatText, stream = stream)
        assertEquals(schedule.phrases.size, schedule.startMsByRange.size)

        val starts = schedule.phrases.mapNotNull { schedule.startMsByRange[it] }
        for (i in 1 until starts.size) {
            assertTrue(
                starts[i] >= starts[i - 1],
                "Power-law backpressure stagger must schedule phrases monotonically ($i: ${starts[i]} vs ${starts[i - 1]})",
            )
        }

        // Mid-stream still snapshot must show both settled and still-fading phrases.
        val midAlphas = schedule.phrases.map { schedule.alphaAt(it, 1_650.0) }
        assertTrue(midAlphas.any { it >= 0.99f }, "Expected settled phrases at 1650 ms")
        assertTrue(midAlphas.any { it in 0.02f..0.95f }, "Expected mid-fade phrases at 1650 ms, got $midAlphas")

        assertTrue(phraseTriggersDigitGuard("Run #1"))
        assertTrue(phraseTriggersDigitGuard("3,340"))
        assertTrue(phraseTriggersDigitGuard("*"))
        assertTrue(!phraseTriggersDigitGuard("Harbor Tides"))
    }

    @Test
    fun `option B paced tail mask controller clamps rate, eases boundary, ramps 24-char tail, and wraps smoothly`() {
        val doc = SHARED_OPTION_PREVIEW_DOC
        val stream = buildDeterministicChunks(doc.flatText, seed = 1_234)
        val schedule = buildPacedTailMaskSchedule(fullText = doc.flatText, stream = stream)

        assertTrue(schedule.pacingSteps.isNotEmpty())
        for (step in schedule.pacingSteps) {
            assertTrue(
                step.rateCps in OPTION_B_MIN_CPS..OPTION_B_MAX_CPS,
                "Pacing rate ${step.rateCps} must stay in $OPTION_B_MIN_CPS..$OPTION_B_MAX_CPS chars/s",
            )
        }

        val midState = schedule.stateAt(1_750.0)
        assertTrue(midState.pacedLen in 20 until doc.flatText.length, "Expected active pacing at 1750 ms, got ${midState.pacedLen}")
        assertTrue(midState.span > 1.0, "Expected active linear tail span at 1750 ms, got ${midState.span}")
        assertTrue(midState.span <= OPTION_B_TAIL_CHARS + 0.01, "Tail span ${midState.span} must not exceed $OPTION_B_TAIL_CHARS")

        val startIdx = midState.start.toInt().coerceIn(0, midState.pacedLen - 1)
        val endIdx = (midState.pacedLen - 1).coerceAtLeast(startIdx)
        val aHead = schedule.charAlphaAt((startIdx - 1).coerceAtLeast(0), midState)
        val aMid = schedule.charAlphaAt((startIdx + endIdx) / 2, midState)
        val aTail = schedule.charAlphaAt(endIdx, midState)
        val aBeyond = schedule.charAlphaAt(midState.pacedLen, midState)
        assertTrue(aHead >= aMid && aMid >= aTail, "Expected monotonic tail fade ($aHead >= $aMid >= $aTail)")
        assertEquals(0f, aBeyond, 0.001f)

        val endState = schedule.stateAt(5_000.0)
        assertEquals(doc.flatText.length, endState.pacedLen)
        assertTrue(!endState.isStreaming, "Expected streaming settled by 5000 ms")

        assertEquals(1f, streamLoopEnvelopeAlpha(4_000.0), 0.001f)
        assertTrue(streamLoopEnvelopeAlpha(7_999.0) < 0.01f, "Loop tail must fade continuously to 0 before wrap")
    }
}
