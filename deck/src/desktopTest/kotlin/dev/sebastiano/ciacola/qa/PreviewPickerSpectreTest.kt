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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.StageEffectPreview
import dev.sebastiano.ciacola.timeline.StageTransitionPreview
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The effect and transition pickers in a real Studio window, in both themes: the single Effect
 * control, each browser open, and (dark theme) a clip of a hovered choice playing on stage, then
 * the chosen one playing once. Screenshots and clips print as `PREVIEW_PICKER_EVIDENCE`.
 */
class PreviewPickerSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(effect: String = "fadeMove", transition: TransitionType = TransitionType.Dissolve): DeckDocument = DeckDocument(
        id = "preview-picker-fixture",
        title = "Preview Picker Fixture",
        slides = listOf(
            SlideSpec(
                id = "a",
                title = "First",
                beats = listOf(BeatSpec(), BeatSpec()),
                transition = TransitionSpec(type = transition, durationMs = 700),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 380.0, w = 1600.0, h = 260.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello, stage"), size = 160.0, weight = 700),
                        builds = listOf(Build.Enter(beat = 1, effect = effect, direction = "up", durationMs = 500)),
                    ),
                ),
            ),
            SlideSpec(
                id = "b",
                title = "Second",
                background = Fill.Solid("accent"),
                nodes = listOf(
                    NodeSpec(
                        id = "disc",
                        frame = FrameSpec(x = 760.0, y = 240.0, w = 600.0, h = 600.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("surface")),
                    ),
                ),
            ),
        ),
    )

    private suspend fun QaStudio.shot(name: String) {
        println("PREVIEW_PICKER_EVIDENCE ${saveScreenshot(name).absolutePath}")
    }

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

    private suspend fun QaStudio.selectTransition() {
        onUi {
            studioWorkspace.inspectorWidthDp = 400f
            controller.selectTransitionHeader("a", "b")
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-transition-type-dropdown", timeout = 5.seconds)
        settle()
    }

    private suspend fun QaStudio.hover(tag: String) {
        val box: Rectangle = checkNotNull(automator.waitForNode(tag = tag, timeout = 5.seconds).boundsOnScreen)
        automator.moveTo(box.x + box.width / 2, box.y + box.height / 2)
        settle()
    }

    private suspend fun QaStudio.typeSearch(searchTag: String, text: String) {
        automator.click(automator.waitForNode(tag = searchTag, timeout = 5.seconds))
        settle()
        val keys = inputFor(window)
        for (c in text.uppercase()) {
            keys.keyPress(c.code)
            keys.keyRelease(c.code)
            delay(40)
        }
        settle()
    }

    private suspend fun QaStudio.openAndShoot(theme: String) {
        restOnBeat(sceneIndex = 0, frameIndex = 1)
        selectTitleBuild()
        shot("preview-picker-effect-control-$theme")
        automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
        automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds)
        settle()
        delay(500)
        shot("preview-picker-effect-browser-$theme")
        inputFor(window).run {
            keyPress(java.awt.event.KeyEvent.VK_ESCAPE)
            keyRelease(java.awt.event.KeyEvent.VK_ESCAPE)
        }
        settle()

        selectTransition()
        shot("preview-picker-transition-control-$theme")
        automator.click(automator.waitForNode(tag = "ciacola-transition-type-dropdown", timeout = 5.seconds))
        automator.waitForNode(tag = "ciacola-transition-browser", timeout = 5.seconds)
        settle()
        delay(500)
        shot("preview-picker-transition-browser-$theme")
        // The Zoom tile flies through the sample's thumbnail of the second slide.
        typeSearch("ciacola-transition-browser-search", "zoom")
        automator.waitForNode(tag = "ciacola-transition-browser-zoom", timeout = 5.seconds)
        settle()
        delay(500)
        shot("preview-picker-transition-browser-zoom-$theme")
        inputFor(window).run {
            keyPress(java.awt.event.KeyEvent.VK_ESCAPE)
            keyRelease(java.awt.event.KeyEvent.VK_ESCAPE)
        }
        settle()
    }

    @Test
    fun pickersInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.KeynoteLight,
            worker = "preview-picker-light",
            documentFactory = { fixture() to deckSpecimens { } },
        )
        studio.openAndShoot("light")
    }

    @Test
    fun pickersInDarkThemeWithStagePreviewAndPlayOnChoose(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            worker = "preview-picker-dark",
            documentFactory = { fixture() to deckSpecimens { } },
        )
        with(studio) {
            openAndShoot("dark")

            // Effect: hover a choice (it plays on the stage), then choose it (it plays once).
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            selectTitleBuild()
            val before = store.document
            val effectClip = record(name = "preview-picker-effect-hover-and-choose", fps = 20) {
                automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
                automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds)
                settle()
                typeSearch("ciacola-effect-browser-search", "zoom")
                hover("ciacola-effect-browser-enter-zoom")
                delay(2_500)
                val hovered = assertIs<StageEffectPreview>(onUi { controller.stagePreview })
                assertEquals(before, store.document, "hovering never edits the document")
                assertTrue(!hovered.once)
                automator.click(automator.waitForNode(tag = "ciacola-effect-browser-enter-zoom", timeout = 5.seconds))
                settle()
                delay(2_500)
            }
            println("PREVIEW_PICKER_EVIDENCE ${effectClip.mp4EvidencePath} ${effectClip.gifEvidencePath}")
            assertEquals("zoom", (store.document.slides.first().nodes.single().builds.single() as Build.Enter).effect)
            assertNull(onUi { controller.stagePreview }, "play-on-choose ends and the stage shows the deck again")
            shot("preview-picker-effect-after-choose-dark")

            // Transition: hover a type (it plays between the real slides), then choose it.
            selectTransition()
            val transitionClip = record(name = "preview-picker-transition-hover-and-choose", fps = 20) {
                automator.click(automator.waitForNode(tag = "ciacola-transition-type-dropdown", timeout = 5.seconds))
                automator.waitForNode(tag = "ciacola-transition-browser", timeout = 5.seconds)
                settle()
                typeSearch("ciacola-transition-browser-search", "cube")
                hover("ciacola-transition-browser-cube")
                delay(2_500)
                assertIs<StageTransitionPreview>(onUi { controller.stagePreview })
                automator.click(automator.waitForNode(tag = "ciacola-transition-browser-cube", timeout = 5.seconds))
                settle()
                delay(2_500)
            }
            println("PREVIEW_PICKER_EVIDENCE ${transitionClip.mp4EvidencePath} ${transitionClip.gifEvidencePath}")
            assertEquals(TransitionType.Cube, store.document.slides.first().transition?.type)
            assertNull(onUi { controller.stagePreview })
        }
    }

    private fun QaStudio.fullyInside(node: AutomatorNode?, listTag: String): Boolean {
        val list = checkNotNull(automator.findOneByTestTag(listTag)?.boundsOnScreen)
        val row = node?.boundsOnScreen ?: return false
        return row.y >= list.y && row.y + row.height <= list.y + list.height
    }

    private suspend fun QaStudio.press(code: Int) {
        inputFor(window).run {
            keyPress(code)
            keyRelease(code)
        }
        settle()
    }

    /**
     * Each picker opens scrolled to the current choice, with that row the one active row. After an
     * arrow key and then the pointer, there is still one highlight, and Enter applies it.
     */
    @Test
    fun pickersOpenAtTheCurrentChoiceWithOneHighlight(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            worker = "preview-picker-current",
            documentFactory = { fixture(effect = "fromDarkness", transition = TransitionType.Cube) to deckSpecimens { } },
        )
        with(studio) {
            // Effect: the current effect is far down the list.
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            selectTitleBuild()
            automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
            automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds)
            settle()
            delay(600)
            shot("picker-505-effect-open")
            val effectCurrent = automator.findOneByTestTag("ciacola-effect-browser-enter-fromDarkness")
            assertTrue(fullyInside(effectCurrent, "ciacola-effect-browser-list"), "the current effect is in view when the browser opens")
            assertEquals(
                listOf("ciacola-effect-browser-enter-fromDarkness"),
                selectedRows("ciacola-effect-browser-enter-"),
                "the current effect is the one active row",
            )
            press(java.awt.event.KeyEvent.VK_ESCAPE)

            // Transition: Cube is the last type, out of view of a list that opens at the top.
            selectTransition()
            automator.click(automator.waitForNode(tag = "ciacola-transition-type-dropdown", timeout = 5.seconds))
            automator.waitForNode(tag = "ciacola-transition-browser", timeout = 5.seconds)
            settle()
            delay(600)
            shot("picker-505-transition-open")
            val cube = automator.findOneByTestTag("ciacola-transition-browser-cube")
            assertTrue(fullyInside(cube, "ciacola-transition-browser-list"), "the current transition is in view when the browser opens")
            assertEquals(listOf("ciacola-transition-browser-cube"), selectedRows("ciacola-transition-browser-"))

            // An arrow key, then the pointer on another row: one highlight, and Enter applies it.
            // The keys go to the search field, which keeps the focus while they move the row.
            automator.click(automator.waitForNode(tag = "ciacola-transition-browser-search", timeout = 5.seconds))
            settle()
            press(java.awt.event.KeyEvent.VK_UP)
            assertEquals(listOf("ciacola-transition-browser-flip"), selectedRows("ciacola-transition-browser-"), "the arrow moves on from the current choice")
            hover("ciacola-transition-browser-scale")
            delay(400)
            shot("picker-505-transition-arrow-then-hover")
            assertEquals(listOf("ciacola-transition-browser-scale"), selectedRows("ciacola-transition-browser-"), "one highlight")
            press(java.awt.event.KeyEvent.VK_ENTER)
            delay(300)
            assertEquals(TransitionType.Scale, store.document.slides.first().transition?.type, "Enter applies the row shown highlighted")
        }
    }

    /** The tags of the selected (active) rows whose tag starts with [prefix]. */
    private fun QaStudio.selectedRows(prefix: String): List<String> =
        automator.allNodes().filter { it.isSelected && it.testTag?.startsWith(prefix) == true }.mapNotNull { it.testTag }
}
