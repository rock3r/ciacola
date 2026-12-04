package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.DocumentSpecimenScope
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo

class SmoothBackportCH0SpecimensTest {

    @Test
    fun `prose answer never trips the emoji guard and the digits answer trips it in every bullet`() {
        val prose = AI_CHAT_PROSE_ANSWER.flatText
        assertTrue(prose.none { it in '0'..'9' || it == '#' || it == '*' }, "Prose answer must stay on the ShaderBrush path")

        val digits = AI_CHAT_DIGITS_ANSWER
        val bullets = digits.blocks.withIndex().filter { it.value.kind == ChatBlockKind.Bullet }
        assertEquals(3, bullets.size)
        for ((_, block) in bullets) {
            assertTrue(phraseTriggersDigitGuard(block.text), "Expected a guard hit in '${block.text}'")
        }
        assertEquals(AI_CHAT_PROSE_ANSWER.question, digits.question, "Both answers reply to the same question")
    }

    @Test
    fun `renderEffect failure frames move forward through the chip, the Hebrew phrase and the last bullet`() {
        val answer = AI_CHAT_HEBREW_ANSWER
        val chip = answer.runRanges { it.chip }.single()
        val rtl = answer.runRanges { it.rtl }.single()
        assertEquals("he-IL", answer.flatText.substring(chip.first, chip.last + 1))
        assertEquals("שלום עליכם", answer.flatText.substring(rtl.first, rtl.last + 1))

        val heads = aiChatFailureHeads(answer)
        assertTrue(heads[2] > chip.last && heads[3] > rtl.last && heads[4] > answer.blockStarts.last())
        assertTrue(heads[2] < heads[3] && heads[3] < heads[4], "Failure frames must only scrub forward")

        val schedule = buildPacedTailMaskSchedule(answer.flatText, buildDeterministicChunks(answer.flatText, seed = 1_234))
        val times = (2..4).map { pacedTimeForHead(schedule, heads[it]) }
        assertTrue(times[0] < times[1] && times[1] < times[2], "Freeze times must increase, got $times")
        for ((i, t) in times.withIndex()) {
            val state = schedule.stateAt(t)
            assertTrue(state.pacedLen >= heads[i + 2], "Frame ${i + 2} must have revealed its head")
            assertTrue(state.span > 1.0, "Frame ${i + 2} must still show a fading tail")
        }
    }

    @Test
    fun `loopWrapEnvelopeAlpha fades smoothly over the final 250 ms and matches streamLoopEnvelopeAlpha`() {
        for (period in listOf(8_000.0, 4_000.0, 3_600.0)) {
            assertEquals(1f, loopWrapEnvelopeAlpha(0.0, period), 0.0001f)
            assertEquals(1f, loopWrapEnvelopeAlpha(period - 250.0, period), 0.0001f)
            val mid = loopWrapEnvelopeAlpha(period - 125.0, period)
            assertEquals(0.5f, mid, 0.01f)
            val tail = loopWrapEnvelopeAlpha(period - 10.0, period)
            assertTrue(tail in 0f..0.05f, "Expected near-zero alpha 10 ms before wrap, got $tail")
            assertEquals(0f, loopWrapEnvelopeAlpha(period, period), 0.0001f)
        }
        assertEquals(1f, streamLoopEnvelopeAlpha(STREAM_FADE_OUT_START_MS), 0.0001f)
        assertEquals(0.5f, streamLoopEnvelopeAlpha((STREAM_FADE_OUT_START_MS + STREAM_PREVIEW_LOOP_MS) / 2.0), 0.01f)
        assertEquals(0f, streamLoopEnvelopeAlpha(STREAM_PREVIEW_LOOP_MS.toDouble()), 0.0001f)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderSpecimenPixels(
        ref: String,
        params: Map<String, JsonElement>,
        clockMs: Long,
        width: Int = 720,
        height: Int = 360,
        trackProgressProvider: (String) -> Float = { 1f },
        onClockRead: () -> Unit = {},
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
        val decl = assertNotNull(reg.specimens.find(ref))
        val theme = resolveDeckTheme(doc, "light")
        val session = RenderSession.forPresent(
            createLoadedTestDeckStore(doc),
            freeClockMillis = {
                onClockRead()
                clockMs
            },
        )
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
            trackProgressProvider = { track -> trackProgressProvider(track.name) },
            emittedFrameIndex = null,
            exportFps = null,
            theme = theme,
            effectiveBackground = theme.colors.background,
            reducedMotion = false,
        )
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            Box(modifier = Modifier.size(width.dp, height.dp).background(theme.colors.background)) {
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

    private fun meanRgbDelta(a: IntArray, b: IntArray): Double {
        var sum = 0L
        for (i in a.indices) {
            sum += abs(((a[i] shr 16) and 0xFF) - ((b[i] shr 16) and 0xFF))
            sum += abs(((a[i] shr 8) and 0xFF) - ((b[i] shr 8) and 0xFF))
            sum += abs((a[i] and 0xFF) - (b[i] and 0xFF))
        }
        return sum.toDouble() / (a.size * 3.0)
    }

    @Test
    fun `aiChatAnswer skips loop clock when frozen and paints digitTrap yellow marks in draw`() {
        var frozenReads = 0
        val frozenPixels = renderSpecimenPixels(
            ref = SMOOTH_AI_CHAT_ANSWER_REF,
            params = mapOf(
                "mode" to JsonPrimitive("renderEffect"),
                "sizeSp" to JsonPrimitive(22),
                "freeze" to JsonPrimitive(1.0),
                "failure" to JsonPrimitive(3.0),
                "bidiMark" to JsonPrimitive(1.0),
            ),
            clockMs = 1_500L,
            onClockRead = { frozenReads++ },
        )
        assertEquals(0, frozenReads, "Frozen aiChatAnswer must not read the loop clock")
        val redArrowPixels = frozenPixels.count { c ->
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            r > 200 && g < 100 && b < 100
        }
        assertTrue(redArrowPixels >= 30, "Expected red bidi sweep arrow pixels on frozen failure=3, found $redArrowPixels")

        var liveReads = 0
        val digitPixels = renderSpecimenPixels(
            ref = SMOOTH_AI_CHAT_ANSWER_REF,
            params = mapOf(
                "mode" to JsonPrimitive("digitTrap"),
                "sizeSp" to JsonPrimitive(22),
            ),
            clockMs = 3_600L,
            onClockRead = { liveReads++ },
        )
        assertTrue(liveReads > 0, "Unfrozen aiChatAnswer must advance from the loop clock")
        val yellowPixels = digitPixels.count { c ->
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            r > 220 && g > 210 && b < 140
        }
        assertTrue(yellowPixels >= 200, "Expected BananaCream digit-guard highlights in draw, found $yellowPixels")
    }

    @Test
    fun `chatStream and streamingPreview fade smoothly across loop wrap without 1-frame blink`() {
        // s02 chatStream (period 8000 ms, both burst and smooth modes)
        for (chatMode in listOf("smooth", "burst")) {
            val chatMid = renderSpecimenPixels(SMOOTH_CHAT_STREAM_REF, mapOf("mode" to JsonPrimitive(chatMode)), clockMs = 7_000L)
            val chatEnd = renderSpecimenPixels(SMOOTH_CHAT_STREAM_REF, mapOf("mode" to JsonPrimitive(chatMode)), clockMs = 7_980L)
            val chatStart = renderSpecimenPixels(SMOOTH_CHAT_STREAM_REF, mapOf("mode" to JsonPrimitive(chatMode)), clockMs = 10L)
            assertTrue(
                meanRgbDelta(chatMid, chatStart) > 0.2,
                "chatStream($chatMode) must remain visible during settled hold at 7000 ms",
            )
            assertTrue(
                meanRgbDelta(chatEnd, chatStart) < meanRgbDelta(chatMid, chatStart) * 0.25,
                "chatStream($chatMode) end-of-cycle frame must fade close to wrap start",
            )
        }

        // s07 streamingPreview 400w (inner 4000 ms cycle)
        val wallMid = renderSpecimenPixels(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("400w")), clockMs = 3_720L)
        val wallEnd = renderSpecimenPixels(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("400w")), clockMs = 3_985L)
        val wallStart = renderSpecimenPixels(SMOOTH_STREAMING_PREVIEW_REF, mapOf("mode" to JsonPrimitive("400w")), clockMs = 10L)
        assertTrue(
            meanRgbDelta(wallEnd, wallStart) < meanRgbDelta(wallMid, wallStart) * 0.15,
            "streamingPreview(400w) must ease back to 0.08 floor before 4000 -> 0 ms wrap",
        )
    }

    @Test
    fun `url trap drives quadScan and linearScan tracks with BananaCream highlight behind dark URL ink`() {
        val width = 720
        val height = 360
        var clockReads = 0
        val quadStart = renderSpecimenPixels(
            SMOOTH_THAI_ICU_BREAKER_REF,
            mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(0.0)),
            clockMs = 10L,
            width = width,
            height = height,
            trackProgressProvider = { name -> if (name == "quadScan") 0f else 0f },
            onClockRead = { clockReads++ },
        )
        val quadMid = renderSpecimenPixels(
            SMOOTH_THAI_ICU_BREAKER_REF,
            mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(0.0)),
            clockMs = 1_500L,
            width = width,
            height = height,
            trackProgressProvider = { name -> if (name == "quadScan") 0.5f else 0f },
            onClockRead = { clockReads++ },
        )
        val quadEnd = renderSpecimenPixels(
            SMOOTH_THAI_ICU_BREAKER_REF,
            mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(0.0)),
            clockMs = 3_585L,
            width = width,
            height = height,
            trackProgressProvider = { name -> if (name == "quadScan") 1f else 0f },
            onClockRead = { clockReads++ },
        )
        assertEquals(0, clockReads, "Track-driven URL trap must not read the loop clock")
        assertTrue(
            meanRgbDelta(quadStart, quadMid) > 0.2 && meanRgbDelta(quadMid, quadEnd) > 0.2,
            "quadScan track must advance the O(N^2) URL scan across 0 -> 0.5 -> 1",
        )

        // s43 b1 deferred linear mode mid-sweep: BananaCream highlight paints behind crisp dark URL ink
        val urlLinearMid = renderSpecimenPixels(
            SMOOTH_THAI_ICU_BREAKER_REF,
            mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(1.0)),
            clockMs = 1_500L,
            width = width,
            height = height,
            trackProgressProvider = { name -> if (name == "linearScan") 0.70f else 1f },
        )
        val textColumnMaxX = (width * 0.58).toInt()
        var yellowMinX = textColumnMaxX
        var yellowMaxX = -1
        var yellowMinY = height
        var yellowMaxY = -1
        for (y in 0 until height) {
            for (x in 0 until textColumnMaxX) {
                val c = urlLinearMid[y * width + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 220 && g > 210 && b < 140) {
                    if (x < yellowMinX) yellowMinX = x
                    if (x > yellowMaxX) yellowMaxX = x
                    if (y < yellowMinY) yellowMinY = y
                    if (y > yellowMaxY) yellowMaxY = y
                }
            }
        }
        assertTrue(yellowMaxX > yellowMinX + 20, "Expected visible BananaCream highlight sweep on s43 b1")
        var darkInkInsideHighlight = 0
        for (y in yellowMinY..yellowMaxY) {
            for (x in yellowMinX..yellowMaxX) {
                val c = urlLinearMid[y * width + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r < 70 && g < 70 && b < 70) darkInkInsideHighlight++
            }
        }
        assertTrue(
            darkInkInsideHighlight >= 40,
            "Expected crisp dark URL glyphs over BananaCream sweep (found $darkInkInsideHighlight dark pixels)",
        )

        // Settled linearScan=1f folds down to a single full BananaCream bar on the right without leaving URL highlight stuck.
        val urlLinearEnd = renderSpecimenPixels(
            SMOOTH_THAI_ICU_BREAKER_REF,
            mapOf("sample" to JsonPrimitive("url"), "urlDefer" to JsonPrimitive(1.0)),
            clockMs = 1_500L,
            width = width,
            height = height,
            trackProgressProvider = { 1f },
        )
        var rightBarYellow = 0
        var leftStuckYellow = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val c = urlLinearEnd[y * width + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 220 && g > 210 && b < 140) {
                    if (x >= textColumnMaxX) rightBarYellow++ else leftStuckYellow++
                }
            }
        }
        assertTrue(rightBarYellow >= 100, "Expected settled single BananaCream bar on the right, found $rightBarYellow px")
        assertEquals(0, leftStuckYellow, "Expected URL highlight sweep to clear once linearScan completes")
    }

    @Test
    fun `chatStream burst lands four uneven chunks and its typing dots swell one after another`() {
        assertEquals(4, CHAT_BURST_CHUNKS.size)
        assertTrue(CHAT_BURST_CHUNKS.zipWithNext().all { (a, b) -> b.first > a.first && b.second > a.second })
        assertEquals(36, CHAT_BURST_CHUNKS.last().second)
        // At any moment the brightest dot moves left to right: dot 0 peaks before dot 1, before dot 2.
        fun peakTime(dot: Int) = (0L until 1_400L step 10L).maxBy { chatTypingDotAlpha(it, dot) }
        assertTrue(peakTime(0) < peakTime(1) && peakTime(1) < peakTime(2), "dots must pulse in sequence")
        assertTrue((0L until 1_400L step 10L).all { chatTypingDotAlpha(it, 0) in 0.2f..0.91f })
    }
}
