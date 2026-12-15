package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/**
 * The text commands of the Animate inspector in a real Studio window, in the dark and the light chrome
 * (#152). Copy Animations, Paste Animations and Add property are stock Jewel outlined buttons in the
 * slim metrics, so they are as tall as the 24 dp inspector rows around them. Copy Animations still
 * copies when clicked, and Add property still opens its menu.
 *
 * A crop of the Animate pane goes to the QA evidence directory; its path is printed as
 * `COMPACT_BUTTONS_EVIDENCE`.
 */
class CompactInspectorButtonsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "compact-buttons-fixture",
        title = "Compact buttons fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Change",
                background = Fill.Solid("#0B0D12"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 760.0, y = 390.0, w = 400.0, h = 300.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF9F0A"), cornerRadius = 24.0),
                        builds = listOf(
                            Build.Enter(beat = 0, effect = "dissolve", durationMs = 400),
                            Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.4) }, durationMs = 800),
                        ),
                    ),
                ),
            ),
        ),
    )

    private suspend fun QaStudio.crop(name: String, bounds: Rectangle) {
        val image = screenshot()
        val origin = window.locationOnScreen
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val x = ((bounds.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((bounds.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (bounds.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (bounds.height * scale).toInt().coerceIn(1, image.height - y)
        evidenceDir.mkdirs()
        val file = File(evidenceDir, "$name.png")
        check(ImageIO.write(image.getSubimage(x, y, w, h), "png", file)) { "Failed to write $file" }
        println("COMPACT_BUTTONS_EVIDENCE ${file.absolutePath}")
    }

    /** The button's height in window points, read from its on-screen bounds. */
    private fun QaStudio.heightOf(tag: String): Int =
        checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "Missing $tag" }.height

    private fun runScenario(preset: DeckThemePreset, theme: String): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(preset = preset, worker = "compact-buttons-$theme", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 360f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "card" && it.buildIndex == 1 }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-builds-copy", timeout = 5.seconds)
            automator.waitForNode(tag = "ciacola-change-add", timeout = 5.seconds)
            waitForWindowVisualIdle()
            crop(
                "compact-buttons-$theme-animate-pane",
                checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen) { "Missing Animate pane" },
            )

            for (tag in listOf("ciacola-builds-copy", "ciacola-builds-paste", "ciacola-change-add")) {
                val height = heightOf(tag)
                assertTrue(height in 22..25, "$tag is a slim 24 dp button, but it is $height points tall")
            }

            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-builds-copy")))
            settle()
            assertNotNull(controller.copiedBuilds, "Copy Animations copies the card's animations")

            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-change-add")))
            settle()
            automator.waitForNode(tag = "ciacola-change-add-menu", timeout = 5.seconds)
            Unit
        }
    }

    @Test
    fun compactInspectorButtonsInTheDarkChrome(): Unit = runScenario(DeckThemePreset.StageDark, "dark")

    @Test
    fun compactInspectorButtonsInTheLightChrome(): Unit = runScenario(DeckThemePreset.KeynoteLight, "light")
}
