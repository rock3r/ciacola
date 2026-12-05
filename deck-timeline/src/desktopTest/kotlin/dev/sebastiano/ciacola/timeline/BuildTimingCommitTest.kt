package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A typed Duration or Delay is never lost: it commits, as one undo step, on Tab, on a click on
 * another field, when something else (the stage) takes the focus, and when the selection changes.
 */
@OptIn(ExperimentalTestApi::class)
class BuildTimingCommitTest {

    private val stageFocus = FocusRequester()

    private fun DocumentTimelineController.build(nodeId: String = "s1:prose"): Build =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == nodeId }.builds.single()

    private fun DocumentTimelineController.trackOf(nodeId: String): String =
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == nodeId }
            .trackId

    private fun ComposeUiTest.showProseBuild(): DocumentTimelineController {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(controller.trackOf("s1:prose"))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    // Stands in for the stage: something else that takes the keyboard.
                    Box(Modifier.size(40.dp).focusRequester(stageFocus).focusable().testTag("stage"))
                    Box(Modifier.size(360.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
                }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.typeInto(tag: String, text: String) {
        onNodeWithTag("ciacola-scrub-input-$tag").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-$tag").performTextInput(text)
        waitForIdle()
    }

    private fun ComposeUiTest.shownDuration(): String =
        onNodeWithTag("ciacola-scrub-input-track-duration").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `a typed duration commits when Tab leaves the field, in one undo step`() = runComposeUiTest {
        val controller = showProseBuild()
        val before = controller.build().durationMs
        typeInto("track-duration", "350")
        onNodeWithTag("ciacola-scrub-input-track-duration").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals(350, controller.build().durationMs)
        runOnIdle { controller.store.undo() }
        assertEquals(before, controller.build().durationMs)
    }

    @Test
    fun `a typed duration commits when the Delay field is clicked`() = runComposeUiTest {
        val controller = showProseBuild()
        typeInto("track-duration", "350")
        onNodeWithTag("ciacola-scrub-input-track-delay").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-track-delay").assertIsFocused()
        assertEquals(350, controller.build().durationMs)
    }

    @Test
    fun `a typed duration commits when the stage takes the keyboard`() = runComposeUiTest {
        val controller = showProseBuild()
        typeInto("track-duration", "350")
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        assertEquals(350, controller.build().durationMs)
        assertEquals("350", shownDuration())
    }

    @Test
    fun `a typed duration goes to its own build when the selection changes before the field loses focus`() = runComposeUiTest {
        val controller = showProseBuild()
        val asideBefore = controller.build("s1:aside").durationMs
        typeInto("track-duration", "350")
        // A click on another element or bar selects it while the field still holds the keyboard.
        runOnIdle { controller.selectTrack(controller.trackOf("s1:aside")) }
        waitForIdle()
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        assertEquals(350, controller.build().durationMs, "the edit lands on the build it was typed for")
        assertEquals(asideBefore, controller.build("s1:aside").durationMs, "the newly selected build is untouched")
    }

    @Test
    fun `a typed duration goes to its own build when the selection moves to a build of the same duration`() = runComposeUiTest {
        val controller = showProseBuild()
        val same = controller.build().durationMs!!
        runOnIdle { controller.updateBuildTiming("s001", "s1:aside", 0, durationMs = same) }
        waitForIdle()
        typeInto("track-duration", "350")
        runOnIdle { controller.selectTrack(controller.trackOf("s1:aside")) }
        waitForIdle()
        assertEquals(350, controller.build().durationMs, "the switch commits the edit to the build it was typed for")
        assertEquals(same.toString(), shownDuration(), "the field then shows the newly selected build")
        onNodeWithTag("ciacola-scrub-input-track-duration").performTextReplacement("420")
        onNodeWithTag("ciacola-scrub-input-track-duration").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(350, controller.build().durationMs, "a later edit does not change the first build")
        assertEquals(420, controller.build("s1:aside").durationMs)
    }

    @Test
    fun `a typed duration commits when the field leaves the composition while it holds the keyboard`() = runComposeUiTest {
        val controller = showProseBuild()
        typeInto("track-duration", "350")
        // Selecting nothing removes the Timing section, focused field and all.
        runOnIdle { controller.clearSelection() }
        waitForIdle()
        assertEquals(350, controller.build().durationMs)
    }

    @Test
    fun `a typed duration of a build delivered by word is kept after Tab`() = runComposeUiTest {
        val controller = showProseBuild()
        runOnIdle {
            controller.applyDocumentMutation("By word", useActiveGesture = false) { doc ->
                DocumentTimelineAxisEdits.updateBuild(doc, "s001", "s1:prose", 0) { BuildEffectEdits.withBy(it, DeliveryBy.Word) }
            }
        }
        waitForIdle()
        typeInto("track-duration", "350")
        onNodeWithTag("ciacola-scrub-input-track-duration").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals("350", shownDuration())
    }

    @Test
    fun `a typed delay commits when Tab leaves it`() = runComposeUiTest {
        val controller = showProseBuild()
        typeInto("track-delay", "120")
        onNodeWithTag("ciacola-scrub-input-track-delay").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals(120, controller.build().delayMs)
    }
}
