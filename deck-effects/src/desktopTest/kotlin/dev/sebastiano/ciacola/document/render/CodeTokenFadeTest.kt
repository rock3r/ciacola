package dev.sebastiano.ciacola.document.render

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.WarpSchedule
import dev.sebastiano.ciacola.document.warpSchedule
import dev.sebastiano.ciacola.effects.DeckWarpCodeCard
import dev.sebastiano.ciacola.theme.DeckThemeProvider
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * How visible the tokens of a code change are while they leave and arrive. The code is one token on
 * each side, so what a frame draws over the empty card, divided by what it draws at rest, is its opacity.
 */
class CodeTokenFadeTest {

    /**
     * Compares [opacityAt] a fraction of the whole change, of the old token or the new one, with the fade that
     * this schedule gives it. The old token is alone at first, and the new one after the old one is gone.
     */
    private fun WarpSchedule.assertFadesOnce(opacityAt: (fraction: Float, arriving: Boolean) -> Float) {
        for (part in listOf(0.5f, 0.75f, 0.87f)) {
            val opacity = opacityAt((leaving.startMs + part * leaving.durationMs) / totalSpanMs, false)
            assertEquals(1f - leaving.easing.transform(part), opacity, 0.04f, "leaving, $part of the fade")
        }
        for (part in listOf(0.15f, 0.3f, 0.5f)) {
            val opacity = opacityAt((arriving.startMs + part * arriving.durationMs) / totalSpanMs, true)
            assertEquals(arriving.easing.transform(part), opacity, 0.04f, "arriving, $part of the fade")
        }
    }

    private fun deck(before: String, after: String) = DeckDocument(
        id = "token-fade",
        stage = compactStage(400, 120),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = Fill.Solid("#0F172A"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 120.0),
                        code = CodePayload(value = before, language = "kotlin", fit = "fillWidth"),
                        builds = listOf(
                            Build.Change(beat = 1, durationMs = 1000, set = buildJsonObject { putJsonObject("code") { put("value", after) } }),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun <T> onStage(deck: DeckDocument, block: DocumentStageHarness.() -> T): T =
        DocumentStageHarness(deck, initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath())).use(block)

    private fun inkOver(empty: RenderedFrame, frame: RenderedFrame): Float =
        frame.rgba.indices.sumOf { abs((frame.rgba[it].toInt() and 0xFF) - (empty.rgba[it].toInt() and 0xFF)) }.toFloat()

    @Test
    fun `a token of a code block fades once`() {
        val schedule = warpSchedule(tokenDurationMs = 1000, reducedMotion = false)
        val empty = onStage(deck(" ", "alpha")) { jumpAndSettle(Storyboard.Index(0, 0)) }
        onStage(deck("alpha", "omega")) {
            val alpha = inkOver(empty, jumpAndSettle(Storyboard.Index(0, 0)))
            val omega = inkOver(empty, jumpAndSettle(Storyboard.Index(0, 1)))
            schedule.assertFadesOnce { fraction, arriving ->
                inkOver(empty, seekSegment(valueStateIndex(0, 0), fraction)) / if (arriving) omega else alpha
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a token of a code card fades once`() = runComposeUiTest {
        mainClock.autoAdvance = false
        val theme = DeckThemes.stageDark()
        val schedule = warpSchedule(theme.motion.warpTokenDurationMs, reducedMotion = false)
        val states = SeekableTransitionState(0)
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            DeckThemeProvider(theme) {
                Box(Modifier.size(400.dp, 120.dp).testTag("stage")) {
                    DeckWarpCodeCard(
                        codeStates = listOf("     ", "alpha", "omega"),
                        stateTransition = rememberTransition(states),
                        modifier = Modifier.fillMaxSize(), // So the empty card is as large as the others.
                    )
                }
            }
        }
        fun frame(): RenderedFrame {
            val image = onNodeWithTag("stage").captureToImage()
            val pixels = IntArray(image.width * image.height).also(image::readPixels)
            return RenderedFrame(image.width, image.height, ByteArray(pixels.size * 4) { (pixels[it / 4] shr (8 * (it % 4))).toByte() })
        }
        fun onUi(block: suspend () -> Unit) {
            lateinit var job: Job
            runOnUiThread { job = scope.launch { block() } }
            while (!job.isCompleted) mainClock.advanceTimeByFrame()
            repeat(3) { mainClock.advanceTimeByFrame() }
        }
        fun rest(index: Int): RenderedFrame {
            onUi { states.snapTo(index) }
            return frame()
        }
        val empty = rest(0)
        val omega = inkOver(empty, rest(2))
        val alpha = inkOver(empty, rest(1))

        // The transition has to start before a seek in it takes the animations of its tokens along.
        onUi { states.seekTo(0f, 2) }
        schedule.assertFadesOnce { fraction, arriving ->
            onUi { states.seekTo(fraction, 2) }
            inkOver(empty, frame()) / if (arriving) omega else alpha
        }
    }
}
