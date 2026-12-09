package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.StageEffectPreview
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The effect picker's stage preview in a real Studio window, on one element of a slide where every
 * element animates. While an emphasis plays on the chosen word, every other element keeps the
 * pixels it had at rest, and once the picker closes the stage is exactly as before. Clips and
 * frames print as `ISOLATED_PREVIEW_EVIDENCE`.
 */
class IsolatedEffectPreviewSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, x: Double, y: Double, w: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = w, h = TEXT_HEIGHT),
        text = TextPayload(value = RichTextValue.Plain(value), size = 120.0, weight = 700),
        builds = builds.toList(),
    )

    private fun box(id: String, x: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = BOX_Y, w = BOX_SIZE, h = BOX_SIZE),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), cornerRadius = 24.0),
        builds = builds.toList(),
    )

    /** One slide: a word, a label and three boxes, all building on steps 0 to 2. */
    private fun fixture(): DeckDocument = DeckDocument(
        id = "isolated-preview-fixture",
        title = "Isolated Preview Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Busy",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text(TARGET, "animation", 160.0, 160.0, 760.0, Build.Enter(beat = 0, effect = "dissolve")),
                    text("label", "It's free", 1140.0, 160.0, 620.0, Build.Enter(beat = 0, effect = "dissolve")),
                    box("box1", 160.0, Build.Enter(beat = 0, effect = "dissolve"), Build.Emphasis(beat = 1, effect = "jiggle")),
                    box("box2", 760.0, Build.Enter(beat = 1, effect = "fadeMove", direction = "up")),
                    box("box3", 1360.0, Build.Enter(beat = 2, effect = "dissolve")),
                ),
            ),
        ),
    )

    @Test
    fun hoveringAnEmphasisPlaysItOnTheWordAloneAndLeavesTheRestAsItWas(): Unit = runSpectreTest(timeout = 240.seconds) {
        val document = fixture()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            worker = "isolated-effect-preview",
            documentFactory = { document to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 400f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == TARGET }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds)
            settle()
            delay(500)

            suspend fun captureStage(): BufferedImage {
                val stage = checkNotNull(automator.findOneByTestTag("ciacola-doc-stage-direct-edit")).boundsOnScreen
                val (origin, widthPt) = onUi { window.contentPane.locationOnScreen to window.contentPane.width }
                val image = screenshot(settleDelayMs = 0L)
                val scale = image.width.toDouble() / widthPt
                val x = ((stage.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
                val y = ((stage.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
                return image.getSubimage(x, y, (stage.width * scale).toInt().coerceAtMost(image.width - x), (stage.height * scale).toInt().coerceAtMost(image.height - y))
            }

            val atRest = captureStage()
            save(atRest, "isolated-preview-0-at-rest")
            val before = store.document
            val frames = mutableListOf<BufferedImage>()
            val clip = record(name = "isolated-effect-preview-hover", fps = 20) {
                automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
                val browser: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds).boundsOnScreen)
                settle()
                // The kind segments merge their tags into the segmented control: find the segment by its label.
                val emphasis = automator.findByText("Emphasis", exact = true)
                    .lastOrNull { node -> node.boundsOnScreen?.let { browser.contains(it.centerX, it.centerY) } == true }
                automator.click(checkNotNull(emphasis) { "the effect browser offers an Emphasis segment" })
                settle()
                val entry: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-effect-browser-emphasis-jiggle", timeout = 5.seconds).boundsOnScreen)
                automator.moveTo(entry.x + entry.width / 2, entry.y + entry.height / 2)
                automator.waitUntil(description = "the hovered jiggle plays on stage", timeout = 5.seconds) {
                    (controller.stagePreview as? StageEffectPreview)?.build?.let { it is Build.Emphasis && it.effect == "jiggle" } == true
                }
                repeat(SAMPLES) {
                    frames += captureStage()
                    delay(SAMPLE_INTERVAL_MS)
                }
                assertIs<StageEffectPreview>(onUi { controller.stagePreview })
                assertEquals(before, store.document, "hovering never edits the document")
                inputFor(window).run {
                    keyPress(KeyEvent.VK_ESCAPE)
                    keyRelease(KeyEvent.VK_ESCAPE)
                }
                settle()
                delay(800)
            }
            println("ISOLATED_PREVIEW_EVIDENCE ${clip.mp4.absolutePath} ${clip.gif.absolutePath}")
            frames.forEachIndexed { i, frame -> if (i % 4 == 0) save(frame, "isolated-preview-${i + 1}-hover") }

            val failures = mutableListOf<String>()
            for (node in document.slides.single().nodes.filter { it.id != TARGET }) {
                val region = regionOf(node, atRest)
                val worst = frames.maxOf { meanDistance(atRest, it, region) }
                println("ISOLATED_PREVIEW ${node.id} differs from rest by at most %.2f".format(worst))
                if (worst > MAX_STILL_DIFFERENCE) failures += "${node.id} changed during the preview (%.2f)".format(worst)
            }
            val target = regionOf(document.slides.single().nodes.first { it.id == TARGET }, atRest)
            val moved = frames.maxOf { meanDistance(atRest, it, target) }
            println("ISOLATED_PREVIEW $TARGET moves by %.2f".format(moved))
            if (moved < MIN_TARGET_MOTION) failures += "the previewed word did not move (%.2f)".format(moved)

            assertNull(onUi { controller.stagePreview }, "Esc closes the picker and stops the preview")
            assertEquals(before, store.document, "the preview leaves no edit behind")
            val after = captureStage()
            save(after, "isolated-preview-9-after")
            val full = intArrayOf(0, 0, atRest.width, atRest.height)
            val restored = meanDistance(atRest, after, full)
            println("ISOLATED_PREVIEW after closing, the stage differs from before by %.2f".format(restored))
            if (restored > MAX_STILL_DIFFERENCE) failures += "the stage did not return to its state before the preview (%.2f)".format(restored)
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        }
    }

    private fun QaStudio.save(image: BufferedImage, name: String) {
        val file = File(evidenceDir, "$name.png")
        file.parentFile.mkdirs()
        ImageIO.write(image, "png", file)
        println("ISOLATED_PREVIEW_EVIDENCE ${file.absolutePath}")
    }

    /** The pixels of [node]'s frame in a stage image, with a margin for a jiggle's tilt. */
    private fun regionOf(node: NodeSpec, stage: BufferedImage): IntArray {
        val frame = checkNotNull(node.frame)
        val (x, y) = checkNotNull(frame.x) to checkNotNull(frame.y)
        val (w, h) = checkNotNull(frame.w) to checkNotNull(frame.h)
        val scale = stage.width / STAGE_WIDTH
        return intArrayOf(
            ((x - MARGIN) * scale).toInt().coerceAtLeast(0),
            ((y - MARGIN) * scale).toInt().coerceAtLeast(0),
            ((x + w + MARGIN) * scale).toInt().coerceAtMost(stage.width),
            ((y + h + MARGIN) * scale).toInt().coerceAtMost(stage.height),
        )
    }

    /** Mean colour distance of two stage images inside [region] (x0, y0, x1, y1), per pixel, from 0 to 765. */
    private fun meanDistance(a: BufferedImage, b: BufferedImage, region: IntArray): Double {
        var sum = 0L
        var n = 0
        for (y in region[1] until minOf(region[3], a.height, b.height)) for (x in region[0] until minOf(region[2], a.width, b.width)) {
            sum += distance(a.getRGB(x, y), b.getRGB(x, y))
            n++
        }
        return if (n == 0) 0.0 else sum.toDouble() / n
    }

    private fun distance(a: Int, b: Int): Int =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    private companion object {
        const val TARGET = "word"
        const val TEXT_HEIGHT = 170.0
        const val BOX_Y = 560.0
        const val BOX_SIZE = 360.0
        const val STAGE_WIDTH = 1920.0
        const val MARGIN = 40.0
        const val SAMPLES = 16
        const val SAMPLE_INTERVAL_MS = 90L

        /** Below this a region has not changed: antialiasing and scaling noise only. */
        const val MAX_STILL_DIFFERENCE = 1.5

        /** Above this the previewed word has clearly moved. */
        const val MIN_TARGET_MOTION = 3.0
    }
}
