package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/**
 * The Colors section of an `auroraFill` build in a real Studio window: picking **Custom color** and
 * typing a hex colour in each row rewrites the build's `colors` list, and the lights on the stage
 * change to that colour. Adding a colour then gives a third row.
 *
 * Screenshots go to the QA evidence directory; each path is printed as `AURORA_COLORS_EVIDENCE`.
 */
class AuroraColorListSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "aurora-colors-fixture",
        title = "Aurora colors fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Aurora",
                background = Fill.Solid("#0B0D12"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 300.0, w = 1600.0, h = 360.0),
                        text = TextPayload(value = RichTextValue.Plain("Aurora lights"), size = 220.0, weight = 900),
                        builds = listOf(
                            Build.Emphasis(
                                beat = 1,
                                effect = TextGlyphPresetDeclarations.AURORA_FILL,
                                by = DeliveryBy.Word,
                                durationMs = 4000,
                                repeat = BuildRepeat.Loop,
                                // No fade: the lights are fully on at every moment of the loop.
                                args = mapOf("colors" to JsonPrimitive("accent, secondary"), "fade" to JsonPrimitive(0)),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.colors(): String? =
        store.document.slides.first().nodes.first { it.id == "title" }.builds.single().let { build ->
            (build as Build.Emphasis).args["colors"]?.jsonPrimitive?.content
        }

    private suspend fun QaStudio.shot(name: String): BufferedImage {
        val file = saveScreenshot(name)
        println("AURORA_COLORS_EVIDENCE ${file.absolutePath}")
        return javax.imageio.ImageIO.read(file)
    }

    /** Holds the stage on one frame of the looping build, so two screenshots compare the same moment. */
    private suspend fun QaStudio.holdMidBuild() {
        val beat = controller.snapshot.snapshot.eventBeats.first { it.sceneIndex == 0 && it.frameIndex == 1 }
        onUi { controller.seekToMs(beat.timeMs + 1500) }
        settle()
        waitForWindowVisualIdle()
    }

    /** Blue-dominant pixels inside the title's on-screen frame: neither the coral accent nor the teal secondary count. */
    private fun QaStudio.bluePixels(image: BufferedImage): Int {
        val bounds = checkNotNull(automator.findOneByTestTag("doc-node-title")?.boundsOnScreen) { "Missing doc-node-title" }
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val origin = window.locationOnScreen
        val x0 = ((bounds.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y0 = ((bounds.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val x1 = ((bounds.x + bounds.width - origin.x) * scale).toInt().coerceIn(x0, image.width)
        val y1 = ((bounds.y + bounds.height - origin.y) * scale).toInt().coerceIn(y0, image.height)
        var count = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val argb = image.getRGB(x, y)
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            if (b > 150 && b > r + 70 && b > g + 50) count++
        }
        return count
    }

    /** Opens the kind dropdown of row [index] and picks [label]; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.pickKind(index: Int, label: String) {
        var item: AutomatorNode? = null
        for (attempt in 1..3) {
            automator.click(checkNotNull(automator.waitForNode(tag = "ciacola-track-colors-$index-kind", timeout = 5.seconds)))
            settle()
            item = runCatching { automator.waitForNode(text = label, timeout = 2.seconds) }.getOrNull()
            if (item != null) break
            delay(300)
        }
        automator.click(assertNotNull(item, "the row $index dropdown offers $label"))
        settle()
    }

    /** Types [hex] into row [index]'s hex field, replacing its text, and commits it with Enter. */
    private suspend fun QaStudio.typeHex(index: Int, hex: String) {
        val tag = "ciacola-track-colors-$index-hex"
        automator.click(automator.waitForNode(tag = tag, timeout = 5.seconds))
        automator.waitUntil(description = "the hex field of row $index holds the keyboard", timeout = 5.seconds) {
            automator.findOneByTestTag(tag)?.isFocused == true
        }
        val keys = inputFor(window)
        keys.keyPress(KeyEvent.VK_META)
        keys.keyPress(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_META)
        delay(40)
        automator.typeText(hex)
        delay(40)
        keys.keyPress(KeyEvent.VK_ENTER)
        keys.keyRelease(KeyEvent.VK_ENTER)
        settle()
    }

    @Test
    fun customColorsPickedInTheColorsSectionRepaintTheAuroraOnStage(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "aurora-colors", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 420f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "title" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-animate-section-track-colors", timeout = 5.seconds)
            holdMidBuild()
            val before = bluePixels(shot("aurora-colors-1-theme-tokens"))

            pickKind(0, "Custom color")
            assertTrue(colors()!!.startsWith("#"), "row 1 turns into a custom colour: ${colors()}")
            typeHex(0, "#2050FF")
            pickKind(1, "Custom color")
            typeHex(1, "#3060FF")
            assertEquals("#2050FF, #3060FF", colors(), "both rows are custom blue")

            holdMidBuild()
            val after = bluePixels(shot("aurora-colors-2-custom-blue"))
            println("AURORA_COLORS bluePixels before=$before after=$after")
            assertTrue(after > 2_000 && after > before * 5 + 500, "the aurora on stage turns blue ($before then $after blue pixels)")

            automator.click(automator.waitForNode(tag = "ciacola-track-colors-add", timeout = 5.seconds))
            settle()
            automator.waitForNode(tag = "ciacola-track-colors-2-kind", timeout = 5.seconds)
            assertEquals("#2050FF, #3060FF, accent", colors(), "Add color appends the first theme colour not in use")
            shot("aurora-colors-3-added")
        }
    }
}
