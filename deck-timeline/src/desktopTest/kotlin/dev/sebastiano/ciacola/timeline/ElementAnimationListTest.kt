package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** An element's Animations list names every build with its step, kind, effect and duration (#146). */
@OptIn(ExperimentalTestApi::class)
class ElementAnimationListTest {

    @Test
    fun `every animation row shows its duration, and a row opens its build`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 800.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        val tracks = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .filter { it.slideId == "s001" && it.nodeId == "s1:prose" }
            .sortedBy { it.buildIndex }
        for (track in tracks) {
            onNodeWithTag("ciacola-animate-build-row-${track.buildIndex}")
                .assertTextContains("${track.trackPlan.durationMs} ms", substring = true)
        }
        val last = tracks.last()
        onNodeWithTag("ciacola-animate-build-row-${last.buildIndex}").performClick()
        waitForIdle()
        assertEquals(last.trackId, (controller.selection as DocumentTimelineSelection.Track).trackId)
    }
}

/** Builds sharing a step say which one plays first (#146). */
class AnimationRowLabelTest {
    private val enter0 = dev.sebastiano.ciacola.document.Build.Enter(beat = 0, effect = "fadeMove")
    private val exit1 = dev.sebastiano.ciacola.document.Build.Exit(beat = 1, effect = "dissolve")
    private val enter1 = dev.sebastiano.ciacola.document.Build.Enter(beat = 1, effect = "dissolve")

    @Test
    fun `a build alone on its step has no order, and the duration ends the label`() {
        val label = animationRowLabel(listOf(enter0, exit1), index = 0, durationMs = 700)
        kotlin.test.assertTrue(label.startsWith("Build Step 1 · ") && label.endsWith(" · 700 ms") && " of " !in label, label)
    }

    @Test
    fun `builds sharing a step are numbered in play order`() {
        val builds = listOf(enter0, exit1, enter1)
        kotlin.test.assertTrue(animationRowLabel(builds, index = 1, durationMs = null).startsWith("Build Step 2 · 1 of 2 · "))
        kotlin.test.assertTrue(animationRowLabel(builds, index = 2, durationMs = null).startsWith("Build Step 2 · 2 of 2 · "))
    }
}
