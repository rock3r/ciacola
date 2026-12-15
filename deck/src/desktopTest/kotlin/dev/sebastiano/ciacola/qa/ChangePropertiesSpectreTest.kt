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
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/**
 * The Changes section of a Change build in a real Studio window, in the dark and the light chrome
 * (#486). The build fades and grows a card. In the Animate pane the author types a new Scale X,
 * removes Opacity, adds Rotation from the Add property menu and types its angle. Each edit is one
 * undo step, and the card on stage then stretches and turns instead of fading. Last, the Effect
 * picker replaces the change with a Dissolve exit that keeps the build's step and duration.
 *
 * Crops of the Animate pane and a strip of stage frames across the edited build go to the QA
 * evidence directory; each path is printed as `CHANGE_PROPERTIES_EVIDENCE`.
 */
class ChangePropertiesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "change-properties-fixture",
        title = "Change properties fixture",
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
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("opacity", 0.4); put("scale", 1.3) },
                                durationMs = 800,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.build(): Build = store.document.slides.first().nodes.first { it.id == "card" }.builds.single()

    private fun QaStudio.set(): JsonObject = assertIs<Build.Change>(build()).set

    private suspend fun QaStudio.crop(name: String, bounds: Rectangle) {
        val image = screenshot()
        // Read the window's place now: the system can move a test window a moment after it shows.
        val origin = window.locationOnScreen
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val x = ((bounds.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((bounds.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (bounds.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (bounds.height * scale).toInt().coerceIn(1, image.height - y)
        evidenceDir.mkdirs()
        val file = File(evidenceDir, "$name.png")
        check(ImageIO.write(image.getSubimage(x, y, w, h), "png", file)) { "Failed to write $file" }
        println("CHANGE_PROPERTIES_EVIDENCE ${file.absolutePath}")
    }

    private suspend fun QaStudio.paneCrop(name: String) =
        crop(name, checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen) { "Missing Animate pane" })

    /** Scrolls the Animate pane until [tag] sits inside the pane, clear of its sticky header and bottom fade. */
    private suspend fun QaStudio.scrollIntoView(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val wheel = inputFor(window)
        repeat(40) {
            val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen)
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > pane.y + 90 && box.y + box.height < pane.y + pane.height - 40) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = box == null || box.height <= 4 || box.y > pane.y + pane.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    /** Opens the menu tagged [tag] and picks [label]; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.pick(tag: String, label: String) {
        var item: AutomatorNode? = null
        for (attempt in 1..3) {
            automator.click(scrollIntoView(tag))
            settle()
            item = runCatching { automator.waitForNode(text = label, timeout = 2.seconds) }.getOrNull()
            if (item != null) break
            delay(300)
        }
        automator.click(assertNotNull(item, "$tag offers $label"))
        settle()
    }

    /** Types [text] into the number field tagged `ciacola-scrub-input-[tag]`, replacing its value, and commits it with Enter. */
    private suspend fun QaStudio.typeNumber(tag: String, text: String) {
        val input = "ciacola-scrub-input-$tag"
        for (attempt in 1..3) {
            automator.click(scrollIntoView(input))
            settle()
            val focused = runCatching {
                automator.waitUntil(description = "$input holds the keyboard", timeout = 2.seconds) {
                    automator.findOneByTestTag(input)?.isFocused == true
                }
            }.isSuccess
            if (focused) break
            check(attempt < 3) { "$input never took the keyboard" }
            delay(300)
        }
        val keys = inputFor(window)
        val menu = if (System.getProperty("os.name").startsWith("Mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL
        keys.keyPress(menu)
        keys.keyPress(KeyEvent.VK_A)
        keys.keyRelease(KeyEvent.VK_A)
        keys.keyRelease(menu)
        delay(40)
        automator.typeText(text)
        delay(40)
        keys.keyPress(KeyEvent.VK_ENTER)
        keys.keyRelease(KeyEvent.VK_ENTER)
        settle()
    }

    /** Stage frames across the build: the card's rest bounds before it plays, grown so the turned card fits. */
    private suspend fun QaStudio.frameStrip(theme: String) {
        val span = controller.snapshot.snapshot.stateSpans
            .filter { it.sceneIndex == 0 && !it.isHold && !it.isBoundary && it.durationMs > 80 }
            .maxBy { it.durationMs }
        onUi { controller.seekToMs(span.startMs, isTimelineScrub = true) }
        settle()
        waitForWindowVisualIdle()
        for ((index, fraction) in listOf(0.0, 0.25, 0.5, 0.75, 1.0).withIndex()) {
            onUi { controller.seekToMs(span.startMs + (span.durationMs * fraction).toInt(), isTimelineScrub = true) }
            settle()
            waitForWindowVisualIdle()
            // The stage's place is read at each frame: the system can move the window between them.
            val stage = checkNotNull(automator.findOneByTestTag("ciacola-doc-stage-direct-edit")?.boundsOnScreen) { "Missing stage" }
            crop("change-properties-$theme-frame-$index", stage)
        }
    }

    private fun runScenario(preset: DeckThemePreset, theme: String) = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(preset = preset, worker = "change-properties-$theme", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 420f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "card" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-animate-section-track-changes", timeout = 5.seconds)
            scrollIntoView("ciacola-change-prop-scale")
            paneCrop("change-properties-$theme-1-listed")

            // A typed Scale X stretches the card; the pair is written whole.
            typeNumber("change-scale-0", "160")
            assertEquals(buildJsonObject { put("x", 1.6); put("y", 1.3) }, set()["scale"])
            assertEquals("Change Scale X", store.undoLabel)

            automator.click(scrollIntoView("ciacola-change-prop-opacity-remove"))
            settle()
            assertEquals(setOf("scale"), set().keys, "Opacity is gone from the change")
            assertEquals("Remove Opacity from animation", store.undoLabel)

            pick("ciacola-change-add", "Rotation")
            assertEquals(JsonPrimitive(0.0), set()["rotation"], "a new property starts where the card is")
            assertEquals("Add Rotation to animation", store.undoLabel)
            typeNumber("change-rotation-0", "-12")
            assertEquals(JsonPrimitive(-12.0), set()["rotation"])

            scrollIntoView("ciacola-change-add")
            paneCrop("change-properties-$theme-2-edited")
            frameStrip(theme)

            onUi { store.undo() }
            settle()
            assertEquals(JsonPrimitive(0.0), set()["rotation"], "one undo restores the angle before it was typed")

            // The Effect picker replaces the change with an effect; the build keeps its step and duration.
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            automator.click(scrollIntoView("ciacola-track-effect"))
            val browser: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds).boundsOnScreen)
            settle()
            // The kind segments merge their tags into the segmented control: find the segment by its label.
            val exitSegment = automator.findByText("Exit", exact = true)
                .lastOrNull { node -> node.boundsOnScreen?.let { browser.contains(it.centerX, it.centerY) } == true }
            automator.click(checkNotNull(exitSegment) { "the effect browser offers an Exit segment" })
            settle()
            val dissolve = automator.waitForNode(tag = "ciacola-effect-browser-exit-dissolve", timeout = 5.seconds)
            automator.click(dissolve)
            settle()
            val exit = assertIs<Build.Exit>(build())
            assertEquals("dissolve", exit.effect)
            assertEquals(1, exit.beat)
            assertEquals(800, exit.durationMs)
            assertTrue(automator.findOneByTestTag("ciacola-animate-section-track-changes") == null, "an effect has no Changes section")
            onUi { store.undo() }
            settle()
            assertTrue(build() is Build.Change, "one undo restores the change")
        }
    }

    @Test
    fun changePropertiesInTheDarkChrome() = runScenario(DeckThemePreset.StageDark, "dark")

    @Test
    fun changePropertiesInTheLightChrome() = runScenario(DeckThemePreset.KeynoteLight, "light")
}
