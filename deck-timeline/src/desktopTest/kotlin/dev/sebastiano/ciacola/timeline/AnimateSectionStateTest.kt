package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorSectionState
import dev.sebastiano.ciacola.ui.LocalInspectorSectionState
import kotlin.test.Test
import org.jetbrains.jewel.ui.component.Text
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Animate sections keep their expansion in the same shared store as Design sections (#181). */
@OptIn(ExperimentalTestApi::class)
class AnimateSectionStateTest {

    @Test
    fun `an Animate section keeps its expansion in the shared section state`() = runComposeUiTest {
        val sections = InspectorSectionState(collapsed = listOf("ciacola-animate-section-track-path"))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalInspectorSectionState provides sections) {
                    Column {
                        InspectorSection(title = "Curve", testTag = "ciacola-animate-section-track-curve") { Text("curve body") }
                        InspectorSection(title = "Path", testTag = "ciacola-animate-section-track-path") { Text("path body") }
                    }
                }
            }
        }
        waitForIdle()
        // A section the store holds collapsed opens collapsed.
        assertEquals(0, onAllNodesWithText("path body").fetchSemanticsNodes().size)
        onNodeWithTag("ciacola-animate-section-track-curve-header", useUnmergedTree = true).performClick()
        waitForIdle()
        assertFalse(sections.isExpanded("ciacola-animate-section-track-curve"))
        assertEquals(0, onAllNodesWithText("curve body").fetchSemanticsNodes().size)
    }
}
