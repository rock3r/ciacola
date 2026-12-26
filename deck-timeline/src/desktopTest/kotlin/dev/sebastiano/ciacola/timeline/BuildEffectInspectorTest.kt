package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The Animate pane's Effect section edits a build's effect, direction, arguments and delivery (#147). */
@OptIn(ExperimentalTestApi::class)
class BuildEffectInspectorTest {

    private fun DocumentTimelineController.build(nodeId: String): Build =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == nodeId }.builds.single()

    private fun androidx.compose.ui.test.ComposeUiTest.showBuildOf(nodeId: String, widthDp: Int = 480): DocumentTimelineController {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == nodeId }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(widthDp.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    @Test
    fun `picking an effect from another group changes the build's kind and keeps its timing, in one undo step`() = runComposeUiTest {
        val controller = showBuildOf("s1:prose") // Enter · fadeMove, 300 ms on beat 1
        onNodeWithTag("ciacola-track-effect").assertTextContains("Fade move", substring = true)

        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-effect-browser-group-exit", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-exit-dissolve", useUnmergedTree = true).performClick()
        waitForIdle()

        val exit = assertIs<Build.Exit>(controller.build("s1:prose"))
        assertEquals("dissolve", exit.effect)
        assertEquals(1, exit.beat)
        assertEquals(300, exit.durationMs)
        assertNull(exit.direction, "dissolve declares no direction")

        runOnIdle { controller.store.undo() }
        val enter = assertIs<Build.Enter>(controller.build("s1:prose"))
        assertEquals("fadeMove", enter.effect)
    }

    private fun moveTo(beat: Int, x: Double, path: String?) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("frame") { put("x", x) } }, path = path, durationMs = 400)

    /** An element moves from 100 to 400 on step 1, along [firstPath], and to 800 on step 2. Picks Pulse in place of the first move. */
    private fun androidx.compose.ui.test.ComposeUiTest.checkPulseInPlaceOfMove(firstPath: String?) {
        val fixture = TimelineFixtures.deck()
        val moves = listOf(moveTo(1, 400.0, firstPath), moveTo(2, 800.0, "M 0 0 C 100 80 300 80 400 0"))
        val deck = fixture.copy(
            slides = fixture.slides.map { slide ->
                if (slide.id != "s001") return@map slide
                slide.copy(
                    beats = List(3) { BeatSpec() },
                    nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(frame = FrameSpec(100.0, 100.0, 900.0, 100.0), builds = moves) else it },
                )
            },
        )
        val controller = TimelineFixtures.controller(deck)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" && it.buildIndex == 0 }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        for (tag in listOf("ciacola-track-effect", "ciacola-effect-browser-group-emphasis")) {
            onNodeWithTag(tag, useUnmergedTree = true).performClick()
            waitForIdle()
        }
        // The list only has the rows that are in view.
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput("pulse")
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-emphasis-pulse", useUnmergedTree = true).performClick()
        waitForIdle()

        val builds = controller.store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds
        assertEquals("pulse", assertIs<Build.Emphasis>(builds[0]).effect)
        // The second move now goes from 100 to 800.
        assertEquals(MotionPath.Point(700.0, 0.0), MotionPath.parse(assertIs<Build.Change>(builds[1]).path!!)?.end)
        runOnIdle { controller.store.undo() }
        assertEquals(deck, controller.store.document, "one undo step")
    }

    @Test
    fun `an effect picked in place of a straight move keeps the end of the next motion path`() = runComposeUiTest {
        checkPulseInPlaceOfMove(firstPath = null)
    }

    @Test
    fun `an effect picked in place of a move along a path keeps the end of the next motion path`() = runComposeUiTest {
        checkPulseInPlaceOfMove(firstPath = "M 0 0 C 100 50 200 50 300 0")
    }

    @Test
    fun `a declared direction is a segmented choice`() = runComposeUiTest {
        val controller = showBuildOf("s1:prose")
        onNodeWithTag("ciacola-track-direction-up", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("up", (controller.build("s1:prose") as Build.Enter).direction)
    }

    @Test
    fun `the effect's arguments get generated rows, and the modified dot resets one`() = runComposeUiTest {
        val controller = showBuildOf("s1:prose")
        onNodeWithTag("ciacola-scrub-input-effect-arg-distance", useUnmergedTree = true).assertIsDisplayed()
        runOnIdle {
            controller.applyDocumentMutation("Set distance", useActiveGesture = false) { doc ->
                DocumentTimelineAxisEdits.setEffectArg(doc, "s001", "s1:prose", 0, "distance", JsonPrimitive(80.0))
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-effect-arg-distance-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(emptyMap(), (controller.build("s1:prose") as Build.Enter).args)
    }

    @Test
    fun `an effect argument row shows a readable label, not the raw parameter name (#301)`() = runComposeUiTest {
        showBuildOf("s1:prose") // Enter · fadeMove, which declares the "distance" argument
        val inArgs = hasAnyAncestor(hasTestTag("ciacola-track-effect-args"))
        onNode(hasText("Distance") and inArgs, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, onAllNodes(hasText("distance") and inArgs, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `deliver by offers the units this node can split into`() = runComposeUiTest {
        val controller = showBuildOf("s1:prose") // a text node without children
        for (unit in listOf("whole", "paragraph", "word", "character")) {
            onNodeWithTag("ciacola-track-by-$unit", useUnmergedTree = true).assertIsDisplayed()
        }
        onNodeWithTag("ciacola-track-by-child", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-by-word", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(DeliveryBy.Word, (controller.build("s1:prose") as Build.Enter).by)
    }

    @Test
    fun `when its segments do not fit, deliver by and start are dropdowns with the same options`() = runComposeUiTest {
        val controller = showBuildOf("s1:prose", widthDp = 300)
        onNodeWithTag("ciacola-track-by-segments", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-start-segments", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-start-menu", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-track-by-menu", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-track-by-character", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(DeliveryBy.Character, (controller.build("s1:prose") as Build.Enter).by)
    }

    @Test
    fun `when its segments fit, deliver by stays a segmented control`() = runComposeUiTest {
        showBuildOf("s1:prose", widthDp = 480)
        onNodeWithTag("ciacola-track-by-segments", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-track-by-menu", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an effect without directions or arguments shows neither row`() = runComposeUiTest {
        showBuildOf("s1:aside") // Enter · dissolve
        onNodeWithTag("ciacola-track-effect").assertTextContains("Dissolve", substring = true)
        onNodeWithTag("ciacola-track-direction", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-effect-args", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a loupe is never offered the presets that only animate text glyphs`() {
        val textOnly = listOf("scramble", "fontCycle", "trackingBreathe", "axisWave", "axisRise")
        for (kind in BuildEffectEdits.Kind.entries) {
            val offered = BuildEffectEdits.effectsFor(BuildEffectRegistry.Standard, kind, NodeKind.Loupe).map { it.id }
            for (id in textOnly) assertFalse(id in offered, "$id offered to a loupe as $kind")
        }
        // A 3D preset would turn the lens, but a loupe shows only the fade of a build.
        assertFalse("drum" in BuildEffectEdits.effectsFor(BuildEffectRegistry.Standard, BuildEffectEdits.Kind.Enter, NodeKind.Loupe).map { it.id })
        // And text still gets them all.
        val forText = BuildEffectEdits.effectsFor(BuildEffectRegistry.Standard, BuildEffectEdits.Kind.Enter, NodeKind.Text).map { it.id }
        for (id in listOf("scramble", "fontCycle", "axisRise")) assertTrue(id in forText, "$id missing for text")
    }

    @Test
    fun `moveIn as an exit is called Move out, which moves the element off stage without fading (#305)`() {
        assertEquals("Move out", TimelineDisplayNames.effectName("moveIn", exit = true))
        assertEquals("Move in", TimelineDisplayNames.effectName("moveIn", exit = false))
        assertEquals("Dissolve", TimelineDisplayNames.effectName("dissolve", exit = true))
        val exit = Build.Exit(beat = 1, effect = "moveIn", direction = "left")
        assertEquals("Exit · Move out", TimelineDisplayNames.buildKindLabel(exit, TrackKind.Exit))
    }

    @Test
    fun `the picker shows Move out under Exit`() = runComposeUiTest {
        showBuildOf("s1:prose")
        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-group-exit", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-exit-moveIn").assertTextContains("Move out", substring = true)
    }

    @Test
    fun `the Effect row is one control that says the kind and effect, and Enter opens the browser`() = runComposeUiTest {
        showBuildOf("s1:prose")
        onNodeWithTag("ciacola-track-effect").assertTextContains("Enter · Fade move", substring = true)
        // The old dropdown and its separate browse button are gone.
        assertTrue(onAllNodesWithTag("ciacola-track-effect-browse", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        onNodeWithTag("ciacola-track-effect").requestFocus()
        onNodeWithTag("ciacola-track-effect").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser", useUnmergedTree = true).assertIsDisplayed()
        // Esc closes it.
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).requestFocus()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertTrue(onAllNodesWithTag("ciacola-effect-browser", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `highlighting an effect previews it on stage without editing, and choosing it plays the edited build once`() = runComposeUiTest {
        val controller = showBuildOf("s1:prose")
        val before = controller.store.document
        val undoBefore = controller.store.canUndo
        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput("dissolve")
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        // The stage plays a choice once the pointer or the keys rest on it.
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS + 50)
        waitForIdle()
        val hovered = assertIs<StageEffectPreview>(controller.stagePreview)
        assertEquals("dissolve", assertIs<Build.Enter>(hovered.build).effect)
        assertEquals(false, hovered.once)
        assertEquals(before, controller.store.document, "a preview never edits the document")
        assertEquals(undoBefore, controller.store.canUndo)

        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("dissolve", assertIs<Build.Enter>(controller.build("s1:prose")).effect)
        val chosen = assertIs<StageEffectPreview>(controller.stagePreview)
        assertTrue(chosen.once, "the chosen build plays once")
        assertEquals(controller.build("s1:prose"), chosen.build)
    }
}
