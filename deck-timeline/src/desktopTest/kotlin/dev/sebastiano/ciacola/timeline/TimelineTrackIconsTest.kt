package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Auto-reverse, the manual stagger override and the loop row are icons with accessible names, not glyphs (#201). */
@OptIn(ExperimentalTestApi::class)
class TimelineTrackIconsTest {

    @Test
    fun theLabelsCarryNoAutoReverseGlyph() {
        val build = Build.Emphasis(beat = 1, effect = "pulse", repeat = BuildRepeat.Count(2), autoReverse = true)
        assertEquals(" · ×2", TimelineDisplayNames.repeatSuffix(build))
        assertFalse("⇄" in TimelineDisplayNames.buildKindLabel(build, TrackKind.Enter))
        assertFalse("⇄" in animationRowLabel(listOf(build), 0, 600))
    }

    @Test
    fun theIconsHaveNamesAndNoText() {
        for (dark in listOf(true, false)) runComposeUiTest {
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Column {
                        TimelineAutoReverseIcon(testTag = "reverse")
                        TimelineManualOverrideIcon("track")
                        TimelineLoopIcon()
                        TimelineBarTooltipContent("Emphasis · Pulse · ×2", autoReverse = true, detail = "On click · 600 ms")
                    }
                }
            }
            assertEquals(
                AUTO_REVERSE_LABEL,
                onNodeWithTag("reverse").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
            )
            assertEquals(
                MANUAL_OVERRIDE_LABEL,
                onNodeWithTag("ciacola-track-manual-badge-track").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
            )
            onNodeWithContentDescription(MANUAL_OVERRIDE_LABEL).assertExists()
            assertEquals(
                LOOP_LABEL,
                onNodeWithTag("ciacola-subcomp-track-loop-icon").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
            )
            for (glyph in listOf("⇄", "●", "⟳")) {
                assertTrue(onAllNodesWithText(glyph, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), glyph)
            }
            assertTrue(onAllNodesWithText("M", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "no M badge")
        }
    }
}
