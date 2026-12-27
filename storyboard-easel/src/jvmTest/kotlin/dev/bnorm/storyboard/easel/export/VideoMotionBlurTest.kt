package dev.bnorm.storyboard.easel.export

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

private const val WIDTH = 160
private const val HEIGHT = 90
private const val FPS = 20

/** The motion blur of a video export: the average itself, and small storyboards that are exported for real. */
class VideoMotionBlurTest {
    private val format = SceneFormat(IntSize(WIDTH, HEIGHT), Density(1f))

    private class Export(val frames: List<ByteArray>, val spans: List<BeatExportSpan>, val renderedPictures: Int) {
        fun red(frame: Int, x: Int, y: Int): Int = frames[frame][(y * WIDTH + x) * 4].toInt() and 0xFF
        fun blue(frame: Int, x: Int, y: Int): Int = frames[frame][(y * WIDTH + x) * 4 + 2].toInt() and 0xFF
    }

    private fun export(deck: Storyboard, blur: VideoMotionBlur?, holdFrames: Int = 3, backward: Boolean = false): Export {
        val frames = mutableListOf<ByteArray>()
        val spans = mutableListOf<BeatExportSpan>()
        val exporter = StoryboardVideoExporter(
            fps = FPS,
            beatHoldMillis = holdFrames * 1_000L / FPS,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ ->
                object : VideoFrameSink {
                    override suspend fun writeFrame(rgbaBytes: ByteArray) {
                        frames += rgbaBytes.copyOf()
                    }

                    override suspend fun finish() = Unit
                    override fun abort() = Unit
                }
            },
            onBeatSpan = { spans += it },
            backward = backward,
            motionBlur = blur,
        )
        runBlocking { exporter.exportAsMp4(deck, Path.of("unused.mp4")) }
        assertNull(exporter.status)
        return Export(frames, spans, exporter.renderedPictures)
    }

    /** A white box on black that moves to the right by 92 pixels in [millis]. */
    private fun movingBox(millis: Int) = Storyboard.build(title = "MovingBox", format = format) {
        scene(frames = listOf(0, 1)) {
            val x by transition.animateDp(transitionSpec = { tween(millis, easing = LinearEasing) }, label = "x") { frame ->
                if (frame is Frame.Value && frame.value == 1) 100.dp else 8.dp
            }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.offset(x = x, y = 20.dp).size(40.dp).background(Color.White))
            }
        }
    }

    @Composable
    private fun exportSeconds(): Float =
        (LocalExportEmittedFrameIndex.current ?: 0L).toFloat() / (LocalExportFps.current ?: 1)

    // The average

    @Test
    fun theWeightsAddUpToOneAndAreHighestInTheMiddle() {
        for (samples in 1..VideoMotionBlur.SAMPLES.last) {
            val weights = hannWeights(samples)
            assertEquals(samples, weights.size)
            assertEquals(WEIGHT_ONE, weights.sum(), "$samples samples")
            assertTrue(weights.all { it > 0 }, "$samples samples: ${weights.toList()}")
            if (samples > 3) assertTrue(weights[samples / 2] > 2 * weights.first(), "$samples samples: ${weights.toList()}")
        }
    }

    @Test
    fun theAverageOfEqualPicturesIsThatPicture() {
        val picture = ByteArray(256 * 4) { (it / 4 + it % 4 * 64).toByte() }
        val average = LinearLightAverage(256)
        for (samples in VideoMotionBlur.SAMPLES) {
            average.reset()
            hannWeights(samples).forEach { average.add(picture, it) }
            assertContentEquals(picture, ByteArray(picture.size).also(average::writeTo), "$samples samples")
        }
        // Also when the samples stopped early, so that the weights do not add up to one.
        average.reset()
        average.add(picture, hannWeights(8).first())
        assertContentEquals(picture, ByteArray(picture.size).also(average::writeTo))
    }

    @Test
    fun halfBlackAndHalfWhiteIsHalfOfTheLight() {
        val average = LinearLightAverage(1)
        average.add(byteArrayOf(0, 0, 0, -1), WEIGHT_ONE / 2)
        average.add(byteArrayOf(-1, -1, -1, -1), WEIGHT_ONE / 2)
        val result = ByteArray(4).also(average::writeTo).map { it.toInt() and 0xFF }
        assertEquals(listOf(188, 188, 188, 255), result)
    }

    @Test
    fun samplesStopBeforeTheEndOfTheSpan() {
        val blur = VideoMotionBlur(samples = 6) // One sample each 5 ms at 20 fps.
        assertEquals(6, blur.samplesWithin(remainingNanos = 1e9, fps = 20))
        assertEquals(3, blur.samplesWithin(remainingNanos = 12e6, fps = 20))
        assertEquals(2, blur.samplesWithin(remainingNanos = 10e6, fps = 20))
        assertEquals(1, blur.samplesWithin(remainingNanos = 0.0, fps = 20))
    }

    @Test
    fun aNumberOfSamplesOutsideTheRangeIsRefused() {
        for (samples in listOf(-1, 0, 1, 33)) assertFailsWith<IllegalArgumentException> { VideoMotionBlur(samples) }
    }

    // The export

    @Test
    fun aMovingShapeGetsSoftEdgesOnlyAlongItsPath() {
        val deck = movingBox(millis = 250)
        val sharp = export(deck, blur = null)
        val blurred = export(deck, VideoMotionBlur())
        assertEquals(sharp.frames.size, blurred.frames.size)

        // 18.4 pixels per frame, so 9.2 while the shutter is open.
        val frame = sharp.spans[1].transitionStartFrame + 2
        val row = 40
        fun softPixels(export: Export) = (0 until WIDTH).count { export.red(frame, it, row) in 1..254 }
        assertTrue(softPixels(sharp) <= 2, "sharp: ${softPixels(sharp)}")
        assertTrue(softPixels(blurred) in 12..24, "blurred: ${softPixels(blurred)}")

        // The shutter opens at the frame's own time: the blur goes ahead of the sharp shape, never behind it.
        val left = (0 until WIDTH).first { sharp.red(frame, it, row) > 0 }
        val right = (0 until WIDTH).last { sharp.red(frame, it, row) > 0 }
        assertEquals(0, blurred.red(frame, left - 1, row))
        assertTrue(blurred.red(frame, right + 4, row) > 0)
        assertEquals(0, blurred.red(frame, right + 12, row))

        // Across its path the edges stay as they are.
        val middle = (left + right) / 2
        for (y in 0 until HEIGHT) assertEquals(sharp.red(frame, middle, y), blurred.red(frame, middle, y), "row $y")
    }

    @Test
    fun heldFramesStayIdenticalAndCostNothingMore() {
        val deck = movingBox(millis = 250)
        for (backward in listOf(false, true)) {
            val sharp = export(deck, blur = null, backward = backward)
            val blurred = export(deck, VideoMotionBlur(samples = 4), backward = backward)
            assertEquals(sharp.spans, blurred.spans)
            for (span in sharp.spans) for (frame in span.holdStartFrame until span.endFrameExclusive) {
                assertContentEquals(sharp.frames[frame], blurred.frames[frame], "held frame $frame, backward: $backward")
            }
            val moving = sharp.spans[1].holdStartFrame - sharp.spans[1].transitionStartFrame
            assertTrue(moving >= 4, "$moving moving frames")
            assertEquals(sharp.frames.size, sharp.renderedPictures)
            assertTrue(blurred.renderedPictures > sharp.renderedPictures)
            assertTrue(
                blurred.renderedPictures <= sharp.renderedPictures + moving * 3,
                "${blurred.renderedPictures} pictures for $moving moving frames in ${sharp.frames.size}",
            )
        }
    }

    @Test
    fun anAnimationEndsOnTheSharpRestingPicture() {
        // The last moving frame is at 100 ms and its shutter would close at 125 ms, after the end.
        val deck = movingBox(millis = 110)
        val sharp = export(deck, blur = null)
        val blurred = export(deck, VideoMotionBlur())
        assertEquals(sharp.spans, blurred.spans)
        val end = sharp.spans[1].holdStartFrame
        assertContentEquals(sharp.frames[end], blurred.frames[end])
        assertEquals(255, blurred.red(end, 139, 40), "the box rests from 100 to 140")
        assertEquals(0, blurred.red(end - 1, 139, 40), "the frame before does not show the resting picture")
        assertFalse(sharp.frames[end - 1].contentEquals(blurred.frames[end - 1]), "the frame before is blurred")
    }

    @Test
    fun aCutNeverMixesTwoSlides() {
        // The box follows the export's clock, so the resting frames are blurred too.
        val deck = Storyboard.build(title = "Cuts", format = format) {
            for (color in listOf(Color.Red, Color.Blue, Color.Red)) scene(frames = listOf(0)) {
                Box(Modifier.fillMaxSize().background(color)) {
                    Box(Modifier.offset(x = (exportSeconds() * 200).dp).size(10.dp).background(Color.White))
                }
            }
        }
        val sharp = export(deck, blur = null)
        val blurred = export(deck, VideoMotionBlur())
        assertEquals(9, blurred.frames.size)
        for (frame in blurred.frames.indices) {
            val isBlue = frame in 3..5
            assertEquals(if (isBlue) 0 else 255, blurred.red(frame, 80, 80), "red of frame $frame")
            assertEquals(if (isBlue) 255 else 0, blurred.blue(frame, 80, 80), "blue of frame $frame")
            // The first frame after a cut can be sharp too, so it says nothing here.
            val isSharp = sharp.frames[frame].contentEquals(blurred.frames[frame])
            if (frame % 3 == 1) assertFalse(isSharp, "frame $frame is blurred")
            if (frame % 3 == 2) assertTrue(isSharp, "frame $frame, the last one before a cut or the end, is sharp")
        }
    }

    @Test
    fun aMovementThatComesBackWhileTheShutterIsOpenIsNotMissed() {
        // At home at the frame's own time and when the shutter closes, away in between.
        val deck = Storyboard.build(title = "ThereAndBack", format = format) {
            scene(frames = listOf(0)) {
                val part = exportSeconds() * FPS % 1f
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    Box(Modifier.offset(x = if (part in 0.1f..0.4f) 60.dp else 0.dp).size(40.dp).background(Color.White))
                }
            }
        }
        val sharp = export(deck, blur = null)
        val blurred = export(deck, VideoMotionBlur())
        assertEquals(0, sharp.red(0, 80, 20))
        assertTrue(blurred.red(0, 80, 20) in 1..254, "${blurred.red(0, 80, 20)}")
    }

    @Test
    fun contentSeesTimeOnlyMoveForwardAndEveryFrameAtItsOwnTime() {
        fun times(blur: VideoMotionBlur?): List<Double> {
            val seen = mutableListOf<Double>()
            val deck = Storyboard.build(title = "Clock", format = format) {
                scene(frames = listOf(0, 1)) {
                    val index = LocalExportEmittedFrameIndex.current
                    val fps = LocalExportFps.current
                    // The pass that measures the video has no clock.
                    if (index != null && fps != null) seen += index * 1000.0 / fps
                    Box(Modifier.size(10.dp).background(Color.White))
                }
            }
            export(deck, blur)
            return seen.distinct()
        }
        val sharp = times(blur = null)
        val blurred = times(VideoMotionBlur())
        assertEquals(blurred.sorted(), blurred)
        assertTrue(blurred.size > sharp.size)
        assertTrue(blurred.containsAll(sharp), "$sharp is not in $blurred")
    }
}
