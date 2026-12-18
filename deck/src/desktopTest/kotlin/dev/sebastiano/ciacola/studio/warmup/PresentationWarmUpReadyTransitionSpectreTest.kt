package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.SpeakerNotesPanelTags
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window checks of the warm-up notice next to Speaker Notes, at a small and a large window:
 *
 * - In its default place the notice covers neither Speaker Notes nor the rest of the inspector.
 * - The change from the full panel to the one-line "Presentation ready" row is animated: some
 *   frames show a height between the two. The notice's top-left corner stays in place.
 *
 * Set `CIACOLA_SPECTRE_CAPTURE_DIR` to keep the frames as PNG files.
 */
class PresentationWarmUpReadyTransitionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun smallWindow(): Unit = checkAt(DpSize(1100.dp, 720.dp), "small")

    @Test
    fun largeWindow(): Unit = checkAt(DpSize(1600.dp, 1000.dp), "large")

    private fun checkAt(size: DpSize, label: String) = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            windowSize = size,
            timelineDocked = true,
            worker = "warmup-ready-transition-$label",
            presentationWarmUp = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.waitUntil(description = "the warm-up starts in Studio", timeout = 15.seconds) {
                warmUpController.phase == WarmUpPhase.Warming
            }
            // One short pass, held until the frames below are ready to record. The hold is a pending
            // re-plan, not Pause: a paused notice leaves out its preview, so it has another size.
            val units = onUi {
                warmUpController.readyNoticeMillis = 600_000L
                val plan = PresentationWarmUpPlanner.plan(animatic.stateDescriptors)
                warmUpController.reset()
                plan.take(2).map { it.copy(key = "transition" to it.key) }.also {
                    warmUpController.schedule(it)
                    warmUpController.onContentChanged()
                }
            }
            automator.waitForNode(tag = "ciacola-warmup-preview", timeout = 10.seconds)
            settle()

            // The default place, next to Speaker Notes.
            val notes = automator.waitForNode(tag = SpeakerNotesPanelTags.SECTION, timeout = 10.seconds).boundsInWindow
            val inspector = assertNotNull(automator.findOneByTestTag("ciacola-studio-unified-inspector")).boundsInWindow
            val working = notice()
            frame("default-position-$label.png")

            // Let the pass finish, and record the notice as it changes to "Presentation ready".
            val samples = mutableListOf<Rect>()
            onUi { warmUpController.schedule(units) }
            var frameIndex = 0
            var readySince = 0L
            val deadline = System.currentTimeMillis() + 20_000L
            while (System.currentTimeMillis() < deadline) {
                automator.findOneByTestTag("ciacola-warmup-notice")?.boundsInWindow?.let { samples += it }
                val phaseReady = warmUpController.phase == WarmUpPhase.Ready
                if (phaseReady) {
                    if (readySince == 0L) readySince = System.currentTimeMillis()
                    frame("transition-$label-${(frameIndex++).toString().padStart(2, '0')}.png", settleMs = 0L)
                    if (System.currentTimeMillis() - readySince > 700L) break
                } else {
                    delay(5L)
                }
            }
            assertTrue(warmUpController.phase == WarmUpPhase.Ready, "[$label] the short pass finished")
            settle()
            val ready = notice()
            frame("ready-$label.png")

            assertTrue(!working.overlaps(notes), "[$label] the notice ($working) does not cover Speaker Notes ($notes)")
            assertTrue(!working.overlaps(inspector), "[$label] the notice ($working) does not cover the inspector ($inspector)")

            assertNear(working.left, ready.left, "[$label] the left edge stays in place")
            assertNear(working.top, ready.top, "[$label] the top edge stays in place")
            samples.forEach { sample ->
                assertNear(working.left, sample.left, "[$label] the left edge stays in place during the change ($sample)")
                assertNear(working.top, sample.top, "[$label] the top edge stays in place during the change ($sample)")
            }
            val between = samples.filter { it.height < working.height - 4f && it.height > ready.height + 4f }
            assertTrue(
                between.isNotEmpty(),
                "[$label] the notice animates from ${working.height} to ${ready.height} px high: " +
                    "${samples.map { it.height }.distinct()}",
            )
        }
    }

    private fun QaStudio.notice(): Rect = assertNotNull(automator.findOneByTestTag("ciacola-warmup-notice")).boundsInWindow

    private suspend fun QaStudio.frame(name: String, settleMs: Long = 60L) {
        val dir = captureDir ?: return
        dir.mkdirs()
        ImageIO.write(screenshot(settleDelayMs = settleMs), "png", File(dir, name))
    }

    private fun assertNear(expected: Float, actual: Float, message: String) {
        assertTrue(abs(expected - actual) <= 2f, "$message: expected $expected, got $actual")
    }
}
