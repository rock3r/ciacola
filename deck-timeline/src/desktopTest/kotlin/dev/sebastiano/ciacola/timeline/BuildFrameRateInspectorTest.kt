package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Frame rate control of the Animate tab: one animation, several, and an animation that takes none. */
@OptIn(ExperimentalTestApi::class)
class BuildFrameRateInspectorTest {

    private val tag = "ciacola-animate-frame-rate"

    private fun DocumentTimelineController.rates(): Map<String, Int?> =
        store.document.slides.first { it.id == "s001" }.nodes
            .filter { it.id == "s1:prose" || it.id == "s1:aside" }
            .associate { it.id to it.builds.single().fps }

    private fun rates(prose: Int?, aside: Int?) = mapOf("s1:prose" to prose, "s1:aside" to aside)

    /** The fixture deck, with a frame rate for the animation of `s1:prose`. */
    private fun deck(proseFps: Int? = null): DeckDocument {
        val deck = TimelineFixtures.deck()
        return deck.copy(
            slides = deck.slides.map { slide ->
                slide.copy(
                    nodes = slide.nodes.map { node ->
                        if (node.id != "s1:prose") node else node.copy(builds = node.builds.map { (it as Build.Enter).copy(fps = proseFps) })
                    },
                )
            },
        )
    }

    private fun DocumentTimelineController.selectBuildOf(nodeId: String) {
        val ref = snapshot.trackRefsByTrackId.values.first { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == nodeId }
        selectTrack(ref.trackId)
    }

    private fun ComposeUiTest.show(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.assertShown(label: String) {
        onNode(hasText(label) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).assertExists()
    }

    private fun ComposeUiTest.pick(label: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText(label, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun `picking a rate changes the selected animation in one undo step`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(deck())
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectBuildOf("s1:prose")
        show(controller)
        assertShown("Smooth")

        pick("12 fps")
        assertEquals(rates(12, null), controller.rates())
        assertShown("12 fps")

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(rates(null, null), controller.rates())
        assertShown("Smooth")
    }

    @Test
    fun `a rate that is not in the list shows and can be removed`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(deck(proseFps = 15))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectBuildOf("s1:prose")
        show(controller)
        assertShown("15 fps")
        pick("Smooth")
        assertEquals(rates(null, null), controller.rates())
    }

    @Test
    fun `two elements show Mixed and change together in one undo step`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(deck(proseFps = 8))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.stageSelectionIds = listOf("s1:prose", "s1:aside")
        show(controller)
        assertShown("Mixed")

        pick("24 fps")
        assertEquals(rates(24, 24), controller.rates())
        assertShown("24 fps")

        runOnIdle { controller.store.undo() }
        assertEquals(rates(8, null), controller.rates(), "one undo step for both")
    }

    @Test
    fun `a change of the code itself takes no rate`() = runComposeUiTest {
        val change = Build.Change(beat = 1, set = buildJsonObject { put("code", buildJsonObject { put("value", "val a = 2") }) }, durationMs = 500)
        val node = NodeSpec(
            id = "code",
            frame = FrameSpec(100.0, 100.0, 800.0, 200.0),
            code = CodePayload(value = "val a = 1", language = "kotlin"),
            builds = listOf(change),
        )
        val controller = TimelineFixtures.controller(
            DeckDocument(
                id = "code-rate",
                title = "Code",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                defaultTheme = "dark",
                slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
            ),
        )
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
        controller.selectBuildOf("code")
        show(controller)
        onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `another effect keeps the rate`() {
        val node = deck(proseFps = 12).slides.first().nodes.first { it.id == "s1:prose" }
        val dissolve = BuildEffectRegistry.Standard.find("dissolve")!!
        for (kind in BuildEffectEdits.Kind.entries) {
            assertEquals(12, BuildEffectEdits.withEffect(node.builds.single(), kind, dissolve, node).fps, "$kind")
        }
        assertEquals(12, BuildChangeEdits.withBuildAsChange(node, 0).builds.single().fps)
    }
}
