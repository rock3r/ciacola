package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Switching a build's effect in a real Studio window keeps what the new effect can use (#486), in
 * the dark and the light chrome. A line of text enters word by word with a stagger and its own
 * delay. Picking Trace, which paints the whole line, keeps the build's step and timing and drops
 * the word unit and its stagger. After undo, picking a Dissolve exit keeps the word unit and the
 * stagger, because a dissolve can play per word.
 *
 * Crops of the Animate pane go to the QA evidence directory; each path is printed as
 * `EFFECT_SWITCH_EVIDENCE`.
 */
class EffectSwitchCarryOverSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val stagger = Stagger(ms = 80)

    private fun fixture(): DeckDocument = DeckDocument(
        id = "effect-switch-fixture",
        title = "Effect switch fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Switch",
                background = Fill.Solid("#0B0D12"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "line",
                        frame = FrameSpec(x = 360.0, y = 460.0, w = 1200.0, h = 160.0),
                        text = TextPayload(value = RichTextValue.Plain("Every word arrives on its own"), style = "body"),
                        builds = listOf(
                            Build.Enter(
                                beat = 1,
                                effect = "fadeMove",
                                by = DeliveryBy.Word,
                                stagger = stagger,
                                delayMs = 150,
                                durationMs = 600,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.build(): Build = store.document.slides.first().nodes.first { it.id == "line" }.builds.single()

    private fun QaStudio.barLabel(): String {
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "line" }
        return controller.snapshot.snapshot.tracks.flatMap { it.blocks }.single { it.trackId == ref.trackId }.label
    }

    private suspend fun QaStudio.paneCrop(name: String) {
        val bounds: Rectangle = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen) { "Missing Animate pane" }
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
        println("EFFECT_SWITCH_EVIDENCE ${file.absolutePath}")
    }

    /** Opens the effect browser; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.openBrowser(): Rectangle {
        for (attempt in 1..3) {
            automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
            settle()
            val browser = runCatching { automator.waitForNode(tag = "ciacola-effect-browser", timeout = 2.seconds) }.getOrNull()
            if (browser != null) return checkNotNull(browser.boundsOnScreen)
            delay(300)
        }
        error("the effect browser never opened")
    }

    /** Picks [kind]'s segment in the open browser [browser] by its label. */
    private suspend fun QaStudio.pickKind(browser: Rectangle, kind: String) {
        // The kind segments merge their tags into the segmented control: find the segment by its label.
        val segment: AutomatorNode? = automator.findByText(kind, exact = true)
            .lastOrNull { node -> node.boundsOnScreen?.let { browser.contains(it.centerX, it.centerY) } == true }
        automator.click(checkNotNull(segment) { "the effect browser offers a $kind segment" })
        settle()
    }

    private fun runScenario(preset: DeckThemePreset, theme: String) = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(preset = preset, worker = "effect-switch-$theme", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 420f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "line" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds)
            paneCrop("effect-switch-$theme-1-word")

            // Trace paints the whole line: the word unit and its stagger go, the step and timing stay.
            val browser = openBrowser()
            pickKind(browser, "Enter")
            // The segment took the keyboard; the search field gets it back.
            automator.click(automator.waitForNode(tag = "ciacola-effect-browser-search", timeout = 5.seconds))
            settle()
            automator.typeText("Trace")
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-effect-browser-enter-trace", timeout = 5.seconds))
            settle()
            paneCrop("effect-switch-$theme-2-trace")
            val trace = assertIs<Build.Enter>(build())
            assertEquals("trace", trace.effect)
            assertEquals(listOf<Any?>(1, 150, 600), listOf(trace.beat, trace.delayMs, trace.durationMs))
            assertEquals(DeliveryBy.Whole, trace.by)
            assertNull(trace.stagger, "a whole build has no pieces to stagger")
            assertEquals("Enter · Trace", barLabel())
            assertEquals("Set effect to Trace", store.undoLabel)

            onUi { store.undo() }
            settle()
            assertEquals("fadeMove", assertIs<Build.Enter>(build()).effect, "one undo restores the word-by-word entrance")

            // A dissolve can play per word: the unit and the stagger stay.
            pickKind(openBrowser(), "Exit")
            automator.click(automator.waitForNode(tag = "ciacola-effect-browser-exit-dissolve", timeout = 5.seconds))
            settle()
            paneCrop("effect-switch-$theme-3-dissolve")
            val exit = assertIs<Build.Exit>(build())
            assertEquals(DeliveryBy.Word, exit.by)
            assertEquals(stagger, exit.stagger)
            assertEquals(listOf<Any?>(1, 150, 600), listOf(exit.beat, exit.delayMs, exit.durationMs))
            assertEquals("Exit · Dissolve", barLabel())
        }
    }

    @Test
    fun effectSwitchInTheDarkChrome() = runScenario(DeckThemePreset.StageDark, "dark")

    @Test
    fun effectSwitchInTheLightChrome() = runScenario(DeckThemePreset.KeynoteLight, "light")
}
