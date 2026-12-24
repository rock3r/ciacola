package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

/** The user can open another deck while the save dialog is open. The video keeps the hold times of the deck it shows. */
class VideoHoldTimesAtRequestTest {
    private val deck = Storyboard.build(
        title = "HoldTimes",
        format = SceneFormat(IntSize(32, 18), Density(1f)),
    ) {
        scene(frames = listOf(0)) {
            Box(Modifier.size(8.dp).background(Color.Red))
        }
    }

    private class CountingSink : VideoFrameSink {
        var frames = 0

        override suspend fun writeFrame(rgbaBytes: ByteArray) {
            frames++
        }

        override suspend fun finish() = Unit

        override fun abort() = Unit
    }

    @Test
    fun aDeckOpenedDuringTheSaveDialogDoesNotChangeTheHoldTimes() = runTest {
        var holdOfOpenDeck = 200.milliseconds
        val sink = CountingSink()
        val exporter = StoryboardVideoExporter(
            fps = 10,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ -> sink },
            holdDurationForState = { holdOfOpenDeck },
            chooseTarget = {
                holdOfOpenDeck = 3.seconds
                Path.of("unused.mp4")
            },
        )

        OffscreenSceneThread.run { exporter.export(deck) }

        assertNull(exporter.status)
        assertEquals(2, sink.frames, "200 ms at 10 fps, not the 3 s of the deck opened later")
    }
}
