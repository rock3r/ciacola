package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.StageEffectPreview
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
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
 * Picking a curve preset in the Animate pane of a real Studio window plays the build once on the
 * stage with the new curve, then the stage shows the deck exactly as before. `Esc` and a click
 * elsewhere stop the preview early. Clips and screenshots print as `CURVE_PRESET_PREVIEW_EVIDENCE`.
 */
class CurvePresetPreviewSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "curve-preset-preview-fixture",
        title = "Curve Preset Preview Fixture",
        slides = listOf(
            SlideSpec(
                id = "a",
                title = "Curves",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 380.0, w = 1600.0, h = 260.0),
                        text = TextPayload(value = RichTextValue.Plain("Feel the curve"), size = 160.0, weight = 700),
                        builds = listOf(Build.Enter(beat = 1, effect = "fadeMove", direction = "up", durationMs = 1200)),
                    ),
                    // Builds on the same step: the preview must leave it as it rests.
                    NodeSpec(
                        id = "aside",
                        frame = FrameSpec(x = 160.0, y = 80.0, w = 1000.0, h = 180.0),
                        text = TextPayload(value = RichTextValue.Plain("Same step"), size = 110.0, weight = 700),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 1200)),
                    ),
                ),
            ),
        ),
    )

    private suspend fun QaStudio.selectTitleBuild() {
        onUi {
            studioWorkspace.inspectorWidthDp = 400f
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == "title" }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds)
        settle()
    }

    /** Scrolls the Animate pane until the node tagged [tag] is well inside the window. */
    private suspend fun QaStudio.scrollIntoView(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val pane = checkNotNull(automator.waitForNode(tag = "ciacola-doc-animate-panel-root", timeout = 10.seconds).boundsOnScreen)
        val content = window.contentPane.let { Rectangle(it.locationOnScreen, it.size) }
        val wheel = inputFor(window)
        repeat(40) {
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > content.y + 120 && box.y + box.height < content.y + content.height - 440) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = box == null || box.height <= 4 || box.y > content.y + content.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    /** Picks [label] in the Preset dropdown, as a hand does: open the menu, click the entry. */
    private suspend fun QaStudio.pickPreset(label: String) {
        var item: AutomatorNode? = null
        for (attempt in 1..3) {
            automator.click(scrollIntoView("ciacola-inspector-curve-preset-dropdown"))
            settle()
            item = runCatching { automator.waitForNode(text = label, timeout = 2.seconds) }.getOrNull()
            if (item != null) break
            delay(300)
        }
        automator.click(checkNotNull(item) { "the Preset menu lists $label" })
    }

    /** The stage, from the window's own surface, so nothing on top of the window leaks in. */
    private suspend fun QaStudio.captureStage(): BufferedImage {
        val stage = checkNotNull(automator.findOneByTestTag("ciacola-review-stage")?.boundsOnScreen)
        val (origin, widthPt) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        val image = screenshot(settleDelayMs = 0)
        val scale = image.width.toDouble() / widthPt
        val x = ((stage.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((stage.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (stage.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (stage.height * scale).toInt().coerceIn(1, image.height - y)
        return image.getSubimage(x, y, w, h)
    }

    /** The part of a stage image that shows the deck rectangle [x], [y], [w], [h] (1920 × 1080 deck units). */
    private fun BufferedImage.deckRegion(x: Double, y: Double, w: Double, h: Double): BufferedImage {
        val sx = width / 1920.0
        val sy = height / 1080.0
        return getSubimage((x * sx).toInt(), (y * sy).toInt(), (w * sx).toInt(), (h * sy).toInt())
    }

    /** The "aside" element on the title's step, with no margin taken from the title's path. */
    private fun BufferedImage.aside(): BufferedImage = deckRegion(160.0, 80.0, 1000.0, 180.0)

    /** Mean absolute difference per colour channel, 0 to 255, sampled on a grid. */
    private fun difference(a: BufferedImage, b: BufferedImage): Double {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        var sum = 0L
        var count = 0
        for (y in 0 until h step 3) {
            for (x in 0 until w step 3) {
                val p = a.getRGB(x, y)
                val q = b.getRGB(x, y)
                sum += abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)) +
                    abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)) +
                    abs((p and 0xFF) - (q and 0xFF))
                count += 3
            }
        }
        return sum.toDouble() / count
    }

    private suspend fun QaStudio.awaitPreviewEnd() {
        automator.waitUntil(description = "the play-once preview ends", timeout = 8.seconds) {
            controller.stagePreview == null
        }
        waitForWindowVisualIdle()
        delay(300)
    }

    private suspend fun QaStudio.awaitPreviewStart(curve: Curve): StageEffectPreview {
        automator.waitUntil(description = "the picked curve plays on stage", timeout = 5.seconds) {
            (controller.stagePreview as? StageEffectPreview)?.build?.curve == curve
        }
        return assertIs(onUi { controller.stagePreview })
    }

    private fun QaStudio.titleCurve(): Curve? =
        store.document.slides.single().nodes.single { it.id == "title" }.builds.single().curve

    @Test
    fun pickingACurvePresetPlaysTheBuildOnStageThenRests(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            worker = "curve-preset-preview",
            documentFactory = { fixture() to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            selectTitleBuild()
            scrollIntoView("ciacola-inspector-curve-preset-dropdown")
            waitForWindowVisualIdle()
            val rest = captureStage()
            val playhead = onUi { controller.playheadMs }
            val historyBefore = store.undoHistoryLabels().size
            println("CURVE_PRESET_PREVIEW_EVIDENCE ${saveScreenshot("curve-preset-preview-rest").absolutePath}")

            // Pick a preset: the build plays once on stage with the new curve, then the stage rests.
            var peak = 0.0
            var asidePeak = 0.0
            val clip = record(name = "curve-preset-preview-pick", fps = 20) {
                pickPreset("Move in: bounce")
                val preview = awaitPreviewStart(Curve.Preset("keynote.moveInBounce"))
                assertTrue(preview.once, "a picked curve plays once")
                while (onUi { controller.stagePreview } != null) {
                    val frame = captureStage()
                    peak = maxOf(peak, difference(rest, frame))
                    asidePeak = maxOf(asidePeak, difference(rest.aside(), frame.aside()))
                    delay(40)
                }
                awaitPreviewEnd()
            }
            println("CURVE_PRESET_PREVIEW asidePeak=$asidePeak")
            assertTrue(asidePeak < 1.0, "the other element on the same step never changes during the preview ($asidePeak)")
            println("CURVE_PRESET_PREVIEW_EVIDENCE ${clip.mp4.absolutePath} ${clip.gif.absolutePath}")
            assertEquals(Curve.Preset("keynote.moveInBounce"), titleCurve(), "the pick applies the preset as before")
            assertEquals(historyBefore + 1, store.undoHistoryLabels().size, "one undo step, for the pick only")
            assertEquals(playhead, onUi { controller.playheadMs }, "the preview never moves the playhead")
            val after = difference(rest, captureStage())
            println("CURVE_PRESET_PREVIEW peak=$peak after=$after")
            assertTrue(peak > 4.0, "the stage animates while the preview plays (peak difference $peak)")
            assertTrue(after < 1.0, "the stage returns to rest after the preview (difference $after)")
            println("CURVE_PRESET_PREVIEW_EVIDENCE ${saveScreenshot("curve-preset-preview-after").absolutePath}")

            // Esc stops a preview early, and the stage shows the deck again.
            pickPreset("Ease in, strong")
            awaitPreviewStart(Curve.Preset("easeInCubic"))
            delay(150)
            inputFor(window).run {
                keyPress(KeyEvent.VK_ESCAPE)
                keyRelease(KeyEvent.VK_ESCAPE)
            }
            settle()
            assertNull(onUi { controller.stagePreview }, "Esc stops the preview")
            assertTrue(onUi { controller.selectedTrackRef() } != null, "the first Esc keeps the selection")
            waitForWindowVisualIdle()
            assertTrue(difference(rest, captureStage()) < 1.0, "the stage rests after Esc")

            // A click elsewhere stops it too.
            pickPreset("Move in: glide to rest")
            awaitPreviewStart(Curve.Preset("keynote.moveIn"))
            delay(150)
            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-sticky-header")))
            settle()
            assertNull(onUi { controller.stagePreview }, "a click elsewhere stops the preview")
            waitForWindowVisualIdle()
            assertTrue(difference(rest, captureStage()) < 1.0, "the stage rests after the click")
        }
    }
}
