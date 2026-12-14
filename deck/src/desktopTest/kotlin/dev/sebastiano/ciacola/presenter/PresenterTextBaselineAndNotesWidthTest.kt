package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getAlignmentLinePosition
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.studio.shortcutTestHost
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Small labels beside larger readouts sit on the readout's baseline, and the speaker notes prose
 * stops at a readable line length (#220).
 */
@OptIn(ExperimentalTestApi::class)
class PresenterTextBaselineAndNotesWidthTest {

    @Test
    fun `timer labels and readouts share one baseline in light and dark`() {
        for (dark in listOf(true, false)) {
            runDesktopComposeUiTest(width = 1_600, height = 900) {
                showDashboard(dark)
                assertSameBaseline("ciacola-presenter-wall-clock-label", "ciacola-presenter-wall-clock")
                assertSameBaseline("ciacola-presenter-elapsed-label", "ciacola-presenter-elapsed-timer")
                assertSameBaseline("ciacola-presenter-target-label", "ciacola-presenter-target-duration")
                // At this width the timer and Target groups share one line, and so one baseline.
                assertSameBaseline("ciacola-presenter-elapsed-timer", "ciacola-presenter-target-duration")
            }
        }
    }

    @Test
    fun `the slide label and the scene title share one baseline with the deck chip`() =
        runDesktopComposeUiTest(width = 1_600, height = 900) {
            showDashboard(dark = true)
            assertSameBaseline("ciacola-presenter-deck-title", "ciacola-presenter-slide-beat")
            assertSameBaseline("ciacola-presenter-slide-beat", "ciacola-presenter-scene-title")
            assertSameBaseline("ciacola-presenter-slide-beat", "ciacola-presenter-stage-status")
        }

    @Test
    fun `speaker notes prose stops at a readable width in a wide window`() =
        runDesktopComposeUiTest(width = 2_400, height = 1_000) {
            showDashboard(dark = true)
            val pane = onNodeWithTag("ciacola-presenter-notes-content").getBoundsInRoot()
            val prose = onNodeWithText(LONG_NOTES).getBoundsInRoot()
            val paneWidth = pane.right - pane.left
            val proseWidth = prose.right - prose.left
            // The default notes size is 20 pt: 32 em is 640dp.
            assertTrue(paneWidth.value > 700f, "the pane must be wider than the cap for this test to mean anything: $paneWidth")
            assertTrue(proseWidth.value <= 640.5f, "prose must stop at 640dp, was $proseWidth in a $paneWidth pane")
        }

    private fun ComposeUiTest.showDashboard(dark: Boolean) {
        val storyboard = Storyboard.build(title = "Baselines") {
            scene(frameCount = 1) {}
        }
        val notes = DeckSpeakerNotes(
            mapOf(0 to SceneSpeakerNotes(sceneIndex = 0, title = "Opening", slideNotes = LONG_NOTES)),
        )
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    speakerNotesProvider = { notes },
                    wallClockProvider = { "14:30" },
                )
            }
            Box(Modifier.fillMaxSize()) {
                CiacolaJewelTheme(isDark = dark) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.assertSameBaseline(firstTag: String, secondTag: String) {
        val first = absoluteBaseline(firstTag)
        val second = absoluteBaseline(secondTag)
        assertTrue(
            abs(first.value - second.value) <= 0.5f,
            "$firstTag baseline at $first and $secondTag baseline at $second must match",
        )
    }

    private fun ComposeUiTest.absoluteBaseline(tag: String): Dp {
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        return node.getBoundsInRoot().top + node.getAlignmentLinePosition(FirstBaseline)
    }

    private companion object {
        val LONG_NOTES = List(12) {
            "Speaker notes prose that runs long enough to wrap across many lines in a wide window."
        }.joinToString(" ")
    }
}
