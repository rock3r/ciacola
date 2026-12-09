package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window check that the warm-up does not fight the author while they edit.
 *
 * The test sends bursts of pointer and key input, with an edit to one slide every few bursts, and
 * short idle gaps between them, as an author does while working on a slide. It samples the progress
 * all the time. Input does not hold the warm-up, and an edit only re-plans it: the work done before
 * a burst stays done, the percentage never falls back to 0, and an edit to one slide costs only that
 * slide's share.
 */
class PresentationWarmUpEditingSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private data class Sample(
        val atMs: Long,
        val label: String,
        val percent: Int,
        val completed: Int,
        val total: Int,
        val warmed: Int,
        val held: Boolean,
    )

    private fun QaStudio.sample(startedAt: Long, label: String): Sample {
        val progress = warmUpController.progress
        return Sample(
            atMs = (System.nanoTime() - startedAt) / 1_000_000L,
            label = label,
            percent = progress?.percent ?: 0,
            completed = progress?.completedUnits ?: 0,
            total = progress?.totalUnits ?: 0,
            warmed = warmUpController.warmedCount,
            held = !warmUpController.canRun,
        )
    }

    @Test
    fun inputAndEditsNeverLoseTheWarmUpProgress(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.NOT_JUST_PLAIN_TEXT_ID,
            timelineDocked = true,
            worker = "warmup-editing",
            presentationWarmUp = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.waitUntil(description = "the warm-up draws a few units", timeout = 30.seconds) {
                (warmUpController.progress?.completedUnits ?: 0) >= 3
            }
            val samples = ArrayList<Sample>()
            val startedAt = System.nanoTime()
            val shots = File(evidenceDir, "warmup-editing").apply { mkdirs() }
            val frames = ArrayList<Pair<String, BufferedImage>>()
            fun shot(caption: String) {
                val notice = automator.findOneByTestTag("ciacola-warmup-notice") ?: return
                val image = runCatching { automator.screenshot(notice) }.getOrNull() ?: return
                val at = (System.nanoTime() - startedAt) / 1_000_000L
                frames += "%5.1f s  %s".format(at / 1000.0, caption) to image
            }
            shot("before any input")
            val bounds = window.bounds
            val windowInput = inputFor(window)
            val center = java.awt.Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 3)
            val bursts = 8
            for (burst in 0 until bursts) {
                // A burst of input: the pointer moves and a modifier key goes down and up.
                repeat(10) { step ->
                    windowInput.mouseMove(center.x + (step * 7) % 40, center.y + (step * 5) % 30)
                    if (step % 4 == 0) {
                        // Key input reaches Studio only when a window has focus; the pointer alone is enough input.
                        runCatching {
                            windowInput.keyPress(KeyEvent.VK_SHIFT)
                            windowInput.keyRelease(KeyEvent.VK_SHIFT)
                        }
                    }
                    delay(60)
                    samples += sample(startedAt, "input")
                }
                if (burst % 3 == 1) {
                    // An edit to the first slide only.
                    onUi {
                        store.edit("Retitle the first slide") { doc ->
                            val slides = doc.slides.toMutableList()
                            slides[0] = slides[0].copy(title = "Warm-up edit $burst")
                            doc.copy(slides = slides)
                        }
                    }
                    samples += sample(startedAt, "edit")
                    shot("edit to slide 1")
                }
                // The author stops for a moment, then goes on.
                val gapEnd = System.nanoTime() + 3_000_000_000L
                while (System.nanoTime() < gapEnd) {
                    delay(100)
                    val previous = samples.last()
                    val now = sample(startedAt, "idle")
                    samples += now
                    if (now.total != previous.total || now.completed < previous.completed) shot("new plan")
                }
                shot("idle after burst ${burst + 1}")
            }

            val log = samples.joinToString("\n") {
                "${it.atMs}\t${it.label}\t${it.percent}%\t${it.completed}/${it.total}\twarmed=${it.warmed}\theld=${it.held}"
            }
            File(shots, "samples.tsv").writeText("ms\tphase\tpercent\tdone/total\twarmed\theld\n$log\n")
            writeContactSheet(frames, File(shots, "notice-sequence.png"))
            println("Warm-up samples (${shots.absolutePath}):\n$log")

            val first = samples.first()
            assertTrue(first.completed > 0, "the warm-up made progress before the input")
            assertTrue(samples.none { it.completed == 0 }, "the progress never falls back to 0")
            // The edit changes one slide of a long deck: it may cost that slide's units, never the work.
            val worstDrop = samples.zipWithNext().maxOf { (a, b) -> a.completed - b.completed }
            assertTrue(
                worstDrop <= first.total / 10,
                "an edit to one slide costs only that slide's share (worst drop $worstDrop of ${first.total} units)",
            )
            assertTrue(
                samples.zipWithNext().none { (a, b) -> b.percent < a.percent - 10 },
                "the percentage never falls by more than one slide's share",
            )
            assertTrue(
                samples.last().completed > samples.first().completed + 4,
                "the warm-up goes on between bursts (${samples.first().completed} -> ${samples.last().completed})",
            )
        }
    }

    /** One image of the notice at each moment, top to bottom, each with its time and what happened. */
    private fun writeContactSheet(frames: List<Pair<String, BufferedImage>>, target: File) {
        if (frames.isEmpty()) return
        val caption = 34
        val width = frames.maxOf { it.second.width }
        val height = frames.sumOf { it.second.height + caption }
        val sheet = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = sheet.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(0x1E1F22)
        g.fillRect(0, 0, width, height)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 22)
        var y = 0
        for ((label, image) in frames) {
            g.color = Color(0xDFE1E5)
            g.drawString(label, 8, y + caption - 9)
            g.drawImage(image, 0, y + caption, null)
            y += caption + image.height
        }
        g.dispose()
        ImageIO.write(sheet, "png", target)
    }
}
