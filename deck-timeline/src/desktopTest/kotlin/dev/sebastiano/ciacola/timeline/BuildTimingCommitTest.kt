package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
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
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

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

    /**
     * Types a delay for the first of two animations, then runs [command] while the field keeps the
     * focus, as it does when the author clicks in the detached Timeline.
     */
    private fun ComposeUiTest.typeDelayThen(command: DocumentTimelineController.() -> Unit): DocumentTimelineController {
        val doc = TimelineFixtures.deck()
        val builds = listOf(
            Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300),
            Build.Emphasis(beat = 1, effect = "pulse", durationMs = 400),
        )
        val controller = TimelineFixtures.controller(
            doc.copy(slides = doc.slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == "s1:prose") it.copy(builds = builds) else it }) }),
        )
        val typing = PendingTextEdits()
        controller.onBeforeBuildStepEdit = { typing.flushAll() }
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(
            controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .first { it.slideId == "s001" && it.nodeId == "s1:prose" && it.buildIndex == 0 }.trackId,
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalPendingTextEdits provides typing) {
                    Box(Modifier.size(360.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
                }
            }
        }
        waitForIdle()
        typeInto("track-delay", "120")
        runOnIdle { controller.command() }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.delays(): List<Pair<String, Int?>> =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.map {
            it::class.simpleName.orEmpty() to it.delayMs
        }

    @Test
    fun `a delay typed for a deleted animation comes back with it on Undo`() = runComposeUiTest {
        val controller = typeDelayThen { deleteBuild("s001", "s1:prose", 0) }
        assertEquals(listOf<Pair<String, Int?>>("Emphasis" to null), controller.delays())
        runOnIdle { controller.store.undo() }
        assertEquals(listOf("Enter" to 120, "Emphasis" to null), controller.delays(), "Undo brings it back with the typed delay")
    }

    @Test
    fun `a delay typed before the animations are reordered stays with its animation`() = runComposeUiTest {
        val controller = typeDelayThen { moveBuild("s001", "s1:prose", 0, 1) }
        assertEquals(listOf("Emphasis" to null, "Enter" to 120), controller.delays())
    }

    @Test
    fun `Move Down passes the next animation when a typed value adds a Change between the two`() {
        val doc = TimelineFixtures.deck()
        val enter = Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 400)
        val typed = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })
        fun DeckDocument.withProse(builds: List<Build>) = copy(
            slides = slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == "s1:prose") it.copy(builds = builds) else it }) },
        )
        val controller = TimelineFixtures.controller(doc.withProse(listOf(enter, pulse)))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.onBeforeBuildStepEdit = { controller.store.edit("Opacity") { it.withProse(listOf(enter, typed, pulse)) } }

        assertTrue(controller.moveBuild("s001", "s1:prose", fromIndex = 0, toIndex = 1))
        val moved = controller.store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds
        assertEquals(listOf("Change", "Emphasis", "Enter"), moved.map { it::class.simpleName })
    }

    private fun withPropertyEdit(builds: List<Build>, edit: (NodeSpec) -> NodeSpec): DocumentTimelineController {
        fun DeckDocument.editProse(change: (NodeSpec) -> NodeSpec) =
            copy(slides = slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == "s1:prose") change(it) else it }) })
        val deck = TimelineFixtures.deck().editProse { it.copy(frame = FrameSpec(x = 100.0, y = 100.0), builds = builds) }
        val controller = TimelineFixtures.controller(deck.copy(slides = deck.slides.map { it.copy(beats = List(3) { BeatSpec() }) }))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.onBeforeBuildStepEdit = { controller.store.edit("Property") { it.editProse(edit) } }
        return controller
    }

    private fun DocumentTimelineController.prose() =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds

    private fun position(x: Double) = buildJsonObject { putJsonObject("frame") { put("x", x) } }

    @Test
    fun `Delete removes the motion path whose end a typed position moves`() {
        val path = Build.Change(beat = 2, set = position(300.0), path = "M0 0 L200 0")
        val controller = withPropertyEdit(listOf(path)) { JsonMergePatch.applyEditAtBeat(it, 1, position(150.0)) }

        assertTrue(controller.deleteBuild("s001", "s1:prose", 0))
        assertEquals(listOf<Build>(Build.Change(beat = 1, set = position(150.0))), controller.prose())
    }

    @Test
    fun `Delete leaves the other animations alone when saving a typed value removes the animation`() {
        val gone = Build.Change(beat = 1, set = position(150.0))
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 400)
        val controller = withPropertyEdit(listOf(gone, pulse)) { JsonMergePatch.applyToAllBeats(it, position(120.0)) }

        assertFalse(controller.deleteBuild("s001", "s1:prose", 0))
        assertEquals(listOf<Build>(pulse), controller.prose())
    }

    @Test
    fun `Delete does nothing when a typed value leaves one of two animations and they cannot be told apart`() {
        val both = Build.Change(beat = 1, set = buildJsonObject { position(150.0).forEach { (key, value) -> put(key, value) }; put("opacity", 0.5) })
        val move = Build.Change(beat = 1, set = position(180.0))
        val fade = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })
        for (index in 0..1) {
            val controller = withPropertyEdit(listOf(both, move)) { JsonMergePatch.applyToAllBeats(it, position(120.0)) }

            assertFalse(controller.deleteBuild("s001", "s1:prose", index), "animation $index")
            assertEquals(listOf<Build>(fade), controller.prose())
        }
    }
}
