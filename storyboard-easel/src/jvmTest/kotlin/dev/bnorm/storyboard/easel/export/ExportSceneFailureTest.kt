package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** A slide that crashes must fail the export. It must not become a wrong file that looks finished. */
class ExportSceneFailureTest {

    private val format = SceneFormat(IntSize(64, 36), Density(1f))

    private class Sink : VideoFrameSink {
        var finished = false
        var aborted = false

        override suspend fun writeFrame(rgbaBytes: ByteArray) = Unit

        override suspend fun finish() {
            finished = true
        }

        override fun abort() {
            aborted = true
        }
    }

    private fun withTarget(name: String, block: suspend (Path) -> Unit) = runTest {
        val dir = Files.createTempDirectory("export-scene-failure")
        try {
            block(dir.resolve(name))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun assertVideoExportFails(deck: Storyboard) = withTarget("deck.mp4") { target ->
        val sink = Sink()
        val exporter = StoryboardVideoExporter(
            fps = 30,
            beatHoldMillis = 100L,
            ffmpegChecker = { true },
            sinkFactory = { _, _, _, _ -> sink },
        )
        exporter.exportAsMp4(deck, target)
        val status = assertIs<ExportStatus.Failed>(exporter.status, "A crashed slide must fail the export")
        assertTrue("broken slide" in status.message, status.message)
        assertFalse(sink.finished, "The video must not be finished with repeated frames")
        assertTrue(sink.aborted)
    }

    @Test
    fun aBuildStepThatCrashesWhileComposingFailsTheVideo() = assertVideoExportFails(
        Storyboard.build(title = "ComposeCrash", format = format) {
            scene(frames = listOf(0, 1, 2)) {
                val target = transition.targetState
                check(target !is Frame.Value || target.value < 1) { "broken slide" }
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        },
    )

    @Test
    fun anEffectThatCrashesFailsTheVideo() = assertVideoExportFails(
        Storyboard.build(title = "EffectCrash", format = format) {
            scene(frames = listOf(0, 1, 2)) {
                val target = transition.targetState
                LaunchedEffect(target) {
                    check(target !is Frame.Value || target.value < 1) { "broken slide" }
                }
                Box(Modifier.fillMaxSize().background(Color.Red))
            }
        },
    )

    /** `TODO()` and running out of memory are errors, not exceptions. */
    @Test
    fun anErrorFailsTheExportInsteadOfEscapingWithTheProgressStillShown() = withTarget("deck.pdf") { target ->
        val deck = Storyboard.build(title = "ErrorDeck", format = format) {
            scene(frames = listOf(0)) { Box(Modifier.fillMaxSize().background(Color.Red)) }
            scene(frames = listOf(0)) { if (format.size.width > 0) throw NotImplementedError("broken slide") }
        }
        val exporter = StoryboardPdfExporter()
        exporter.exportAsPdf(deck, target)
        val status = assertIs<ExportStatus.Failed>(exporter.status)
        assertTrue("broken slide" in status.message, status.message)
        assertFalse(exporter.isExporting)
        assertFalse(target.exists())
    }
}
