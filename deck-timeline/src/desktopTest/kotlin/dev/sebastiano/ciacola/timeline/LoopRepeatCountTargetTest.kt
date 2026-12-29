package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A repeat count goes to the loop it was typed for. A click in a detached timeline selects another loop
 * and leaves the focus in the main window's field, so the field must see that its loop changed, also
 * when both loops have the same count.
 */
@OptIn(ExperimentalTestApi::class)
class LoopRepeatCountTargetTest {
    private val controller = TimelineFixtures.controller()
    private val loopIds = loops().map { it.loopId }.distinct().take(2)
    private val first = loopIds[0]
    private val second = loopIds[1]

    private fun loops() = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()

    private fun count(loopId: String) = loops().first { it.loopId == loopId }.effectiveIterations

    private fun ComposeUiTest.field() = onNodeWithTag("ciacola-scrub-input-loop-repeat-count", useUnmergedTree = true)

    private fun ComposeUiTest.shown() = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun ComposeUiTest.type(text: String) {
        field().performClick()
        waitForIdle()
        field().performTextReplacement(text)
        waitForIdle()
    }

    /** Both loops repeat 3 times. Types 5 for the first one, then selects the second one. */
    private fun ComposeUiTest.typeForTheFirstThenSelectTheSecond() {
        loopIds.forEach { controller.setLoopIterations(it, 3) }
        controller.selectLoop(first)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(400.dp, 1400.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        type("5")
        assertEquals(3, count(first), "nothing is saved while typing")
        runOnIdle { controller.selectLoop(second) }
        waitForIdle()
    }

    @Test
    fun `a count typed for one loop is saved there when another loop is selected`() = runComposeUiTest {
        typeForTheFirstThenSelectTheSecond()

        assertEquals("3", shown(), "the field shows the count of the second loop")
        assertEquals(5, count(first))
        assertEquals(3, count(second))
    }

    @Test
    fun `a count typed after another loop is selected goes to that loop`() = runComposeUiTest {
        typeForTheFirstThenSelectTheSecond()

        type("7")
        field().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(7, count(second))
        assertEquals(5, count(first))
    }
}
