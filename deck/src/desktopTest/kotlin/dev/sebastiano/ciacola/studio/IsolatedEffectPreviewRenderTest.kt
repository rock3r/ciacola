package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.timeline.StageEffectPreview
import dev.sebastiano.ciacola.timeline.StagePreviewDocuments
import dev.sebastiano.ciacola.timeline.StagePreviewScene
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An effect preview on one element of a busy slide, rendered for real: the previewed element moves,
 * and every other element looks at every preview frame exactly as the stage shows it at rest.
 */
@OptIn(ExperimentalTestApi::class)
class IsolatedEffectPreviewRenderTest {
    private val fontsDir = File("src/desktopMain/resources/fonts").takeIf { it.isDirectory }?.absolutePath
    private val fractions = listOf(0f, 0.2f, 0.45f, 0.7f, 1f)

    /** What the test box shows: the deck at rest on a step, or a preview scene at a fraction. */
    private sealed interface Shown {
        data class Rest(val document: DeckDocument, val beat: Int) : Shown
        data class Preview(val scene: StagePreviewScene, val fraction: Float) : Shown
    }

    @Test
    fun `an emphasis preview moves only its element, wherever the stage rests`() {
        for (rest in 0..1) check(Build.Emphasis(beat = 0, effect = "jiggle"), rest)
    }

    @Test
    fun `an entrance preview shows only its element, the others stay as they are`() {
        check(Build.Enter(beat = 0, effect = "dissolve"), rest = 1)
    }

    private fun check(build: Build, rest: Int) {
        val preview = StageEffectPreview(SLIDE, TARGET, buildIndex = null, build = build, sweepMs = 600, restStep = rest)
        val scene = assertNotNull(StagePreviewDocuments.scene(deck, preview))
        val shown = listOf<Shown>(Shown.Rest(deck, rest)) + fractions.map { Shown.Preview(scene, it) }
        var frames = emptyList<BufferedImage>()
        runComposeUiTest { frames = render(shown) }
        val (atRest, previewFrames) = frames.first() to frames.drop(1)
        val case = "${build::class.simpleName} resting on $rest"
        for (id in OTHERS) {
            val region = regionOf(id, atRest)
            val worst = previewFrames.maxOf { meanDistance(atRest, it, region) }
            println("  $case: $id differs from rest by at most %.2f".format(worst))
            assertTrue(worst < MAX_STILL_DIFFERENCE, "$case: $id changed during the preview (%.2f)".format(worst))
        }
        val target = regionOf(TARGET, atRest)
        val moved = previewFrames.indices.flatMap { i -> previewFrames.indices.map { j -> meanDistance(previewFrames[i], previewFrames[j], target) } }.max()
        println("  $case: $TARGET moves by %.2f".format(moved))
        assertTrue(moved > MIN_TARGET_MOTION, "$case: the previewed element did not move (%.2f)".format(moved))
    }

    private fun ComposeUiTest.render(shown: List<Shown>): List<BufferedImage> {
        var current: Shown? by mutableStateOf(null)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(WIDTH_DP.dp, (WIDTH_DP * 9 / 16).dp).testTag(TAG)) {
                    when (val s = current) {
                        is Shown.Rest -> Deck(s.document) { animatic -> animatic.jumpTo(Storyboard.Index(0, s.beat)) }
                        is Shown.Preview -> Deck(s.scene.document) { animatic ->
                            playRange(animatic, s.scene.from, s.scene.to, 600, PreviewPlay.Still(s.fraction))
                        }
                        null -> Unit
                    }
                }
            }
        }
        return shown.map {
            current = it
            waitForIdle()
            mainClock.advanceTimeBy(64)
            waitForIdle()
            onNodeWithTag(TAG).captureToImage().toAwtImage()
        }
    }

    @Composable
    private fun Deck(document: DeckDocument, seek: suspend (dev.bnorm.storyboard.easel.Animatic) -> Unit) {
        val session = remember(document) { RenderSession.forPresent(documentProvider = { document }) }
        val storyboard = rememberDocumentStoryboard(session = session, config = EffectPreviewDocuments.config(fontsDir))
        val animatic = rememberAnimatic(storyboard = { storyboard })
        Box(Modifier.size(WIDTH_DP.dp, (WIDTH_DP * 9 / 16).dp).clipToBounds()) {
            IsolatedFromStudioStage { Easel(animatic, mode = SceneMode.Preview) }
        }
        LaunchedEffect(animatic, seek) { seek(animatic) }
    }

    /** A slide with five shapes in a row; every one but the target builds on steps 0 to 2. */
    private val deck: DeckDocument = run {
        fun shape(id: String, column: Int, vararg builds: Build) = NodeSpec(
            id = id,
            frame = FrameSpec(x = COLUMN_X + column * COLUMN_STEP, y = SHAPE_Y, w = SHAPE_SIZE, h = SHAPE_SIZE),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
            builds = builds.toList(),
        )
        DeckDocument(
            id = "isolated-preview",
            stage = StageSize(),
            themes = mapOf(EffectPreviewDocuments.THEME to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = EffectPreviewDocuments.THEME,
            slides = listOf(
                SlideSpec(
                    id = SLIDE,
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        shape(TARGET, 0, Build.Enter(beat = 0, effect = "dissolve")),
                        shape("b", 1, Build.Enter(beat = 0, effect = "dissolve"), Build.Emphasis(beat = 1, effect = "jiggle")),
                        shape("c", 2, Build.Enter(beat = 1, effect = "fadeMove", direction = "up")),
                        shape("d", 3, Build.Enter(beat = 2, effect = "dissolve")),
                        shape("e", 4, Build.Emphasis(beat = 0, effect = "jiggle"), Build.Exit(beat = 2, effect = "dissolve")),
                    ),
                ),
            ),
        )
    }

    /** The image pixels of the column of node [id], with a margin for a jiggle's tilt. */
    private fun regionOf(id: String, image: BufferedImage): IntArray {
        val column = (listOf(TARGET) + OTHERS).indexOf(id)
        val scale = image.width / StageSize().width.toDouble()
        val x0 = COLUMN_X + column * COLUMN_STEP - MARGIN
        val y0 = SHAPE_Y - MARGIN - FADE_MOVE_ALLOWANCE
        return intArrayOf(
            (x0 * scale).toInt(),
            (y0 * scale).toInt(),
            ((x0 + SHAPE_SIZE + 2 * MARGIN) * scale).toInt().coerceAtMost(image.width),
            ((SHAPE_Y + SHAPE_SIZE + MARGIN + FADE_MOVE_ALLOWANCE) * scale).toInt().coerceAtMost(image.height),
        )
    }

    /** Mean colour distance of two frames inside [region] (x0, y0, x1, y1), per pixel, from 0 to 765. */
    private fun meanDistance(a: BufferedImage, b: BufferedImage, region: IntArray): Double {
        var sum = 0L
        var n = 0
        for (y in region[1] until region[3]) for (x in region[0] until region[2]) {
            sum += distance(a.getRGB(x, y), b.getRGB(x, y))
            n++
        }
        return sum.toDouble() / n
    }

    private fun distance(a: Int, b: Int): Int =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    private companion object {
        const val TAG = "isolated-preview"
        const val SLIDE = "s"
        const val TARGET = "a"
        val OTHERS = listOf("b", "c", "d", "e")
        const val WIDTH_DP = 480
        const val COLUMN_X = 80.0
        const val COLUMN_STEP = 370.0
        const val SHAPE_Y = 390.0
        const val SHAPE_SIZE = 260.0
        const val MARGIN = 50.0
        const val FADE_MOVE_ALLOWANCE = 80.0

        /** Below this a region has not changed: antialiasing noise only. */
        const val MAX_STILL_DIFFERENCE = 1.0

        /** Above this the previewed element has clearly moved. */
        const val MIN_TARGET_MOTION = 4.0
    }
}
