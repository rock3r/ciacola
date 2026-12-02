package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** With several elements selected, Animate shows them all and edits their shared fields together (#177). */
@OptIn(ExperimentalTestApi::class)
class MultiElementAnimateTest {

    private fun durations(controller: DocumentTimelineController) =
        controller.store.document.slides.first { it.id == "s001" }.nodes
            .filter { it.id == "s1:prose" || it.id == "s1:aside" }
            .associate { it.id to (it.builds.single() as dev.sebastiano.ciacola.document.Build.Enter).durationMs }

    @Test
    fun `two selected elements show as 2 elements, with each one's animations and one shared duration`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.stageSelectionIds = listOf("s1:prose", "s1:aside")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithText("2 elements", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-multi-element-s1:prose", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-multi-element-s1:aside", useUnmergedTree = true).assertIsDisplayed()

        // 300 and 200: the field is empty with a "Mixed" placeholder, not the first element's value.
        val duration = onNodeWithTag("ciacola-scrub-input-multi-duration", useUnmergedTree = true)
        duration.assertTextEquals("")
        onNodeWithTag("ciacola-scrub-placeholder-multi-duration", useUnmergedTree = true).assertTextEquals("Mixed")
        // Enter on the empty field changes nothing.
        duration.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(mapOf("s1:prose" to 300, "s1:aside" to 200), durations(controller))

        duration.performTextReplacement("450")
        duration.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(mapOf("s1:prose" to 450, "s1:aside" to 450), durations(controller))
        duration.assertTextEquals("450")
        runOnIdle { controller.store.undo() }
        assertEquals(mapOf("s1:prose" to 300, "s1:aside" to 200), durations(controller), "one undo step for both")
    }
}
