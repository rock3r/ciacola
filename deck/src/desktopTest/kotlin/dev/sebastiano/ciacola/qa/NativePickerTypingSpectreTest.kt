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
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Spike check for the Jewel upgrade: typing into the effect browser's search field when the browser
 * is a native popup window, as in the app. Keys go to the Story window, as macOS sends them to the
 * key window; the popup must still get them. Prints `NATIVE_PICKER_TYPING` lines.
 */
class NativePickerTypingSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "preview-picker-fixture",
        title = "Preview Picker Fixture",
        slides = listOf(
            SlideSpec(
                id = "a",
                title = "First",
                beats = listOf(BeatSpec(), BeatSpec()),
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 700),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 380.0, w = 1600.0, h = 260.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello, stage"), size = 160.0, weight = 700),
                        builds = listOf(Build.Enter(beat = 1, effect = "fadeMove", direction = "up", durationMs = 500)),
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

    private suspend fun QaStudio.searchText(): String? {
        automator.refreshWindows()
        return runCatching { automator.waitForNode(tag = "ciacola-effect-browser-search", timeout = 2.seconds).editableText }.getOrNull()
    }

    private suspend fun QaStudio.type(text: String) {
        val keys = inputFor(window)
        for (c in text.uppercase()) {
            keys.keyPress(c.code)
            keys.keyRelease(c.code)
            delay(40)
        }
        settle()
        delay(300)
    }

    @OptIn(ExperimentalJewelApi::class)
    @Test
    fun typingReachesTheNativeEffectBrowserSearch(): Unit = runSpectreTest(timeout = 180.seconds) {
        val previous = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                worker = "native-picker-typing",
                documentFactory = { fixture() to deckSpecimens { } },
                nativePopups = true,
            )
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 1)
                selectTitleBuild()
                // A: type straight after opening, without clicking the field.
                automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
                automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds)
                delay(800)
                type("zoom")
                val afterOpen = searchText()
                println("NATIVE_PICKER_TYPING jewel=${JewelFlags::class.java.protectionDomain.codeSource?.location?.path} typeOnOpen='$afterOpen'")
                inputFor(window).tap(java.awt.event.KeyEvent.VK_ESCAPE)
                settle()
                delay(300)
                // B: click the field first, then type.
                automator.click(automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds))
                automator.waitForNode(tag = "ciacola-effect-browser", timeout = 5.seconds)
                delay(800)
                automator.click(automator.waitForNode(tag = "ciacola-effect-browser-search", timeout = 5.seconds))
                settle()
                type("fade")
                val afterClick = searchText()
                println("NATIVE_PICKER_TYPING typeAfterClick='$afterClick'")
                inputFor(window).tap(java.awt.event.KeyEvent.VK_ESCAPE)
                settle()
                delay(300)
                automator.refreshWindows()
                println("NATIVE_PICKER_TYPING escapeClosed=${automator.findOneByTestTag("ciacola-effect-browser") == null}")
                assertEquals("zoom", afterOpen, "typing right after opening reaches the search field")
                assertEquals("fade", afterClick, "typing after clicking the field reaches it")
            }
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }
}
