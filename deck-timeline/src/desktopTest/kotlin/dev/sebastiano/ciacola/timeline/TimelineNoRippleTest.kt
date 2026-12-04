package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The timeline's hand-drawn clickable surfaces never use the ambient indication (Compose's
 * Material ripple by default): they draw Jewel-style hover, selection and focus states themselves.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineNoRippleTest {

    /** An indication that only counts how many surfaces picked it up. */
    private class CountingIndication : IndicationNodeFactory {
        var created = 0

        override fun create(interactionSource: InteractionSource): DelegatableNode {
            created++
            return object : Modifier.Node() {}
        }

        override fun equals(other: Any?): Boolean = other === this
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    @Test
    fun `track rows, beat ticks and transition markers use no ambient indication`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val indication = CountingIndication()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalIndication provides indication) {
                    Box(Modifier.size(1_200.dp, 420.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                    }
                }
            }
        }
        waitForIdle()
        val trackId = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().first { it.slideId == "s001" }.trackId
        onNodeWithTag("ciacola-header-transition-s001-s002", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-doc-track-row-$trackId", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-header-beat-s001-1", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(0, indication.created, "no timeline surface draws the ambient (ripple) indication")
    }
}
