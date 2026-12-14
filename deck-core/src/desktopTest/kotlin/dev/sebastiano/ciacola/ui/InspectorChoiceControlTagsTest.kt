package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The segments' tooltips, and the option tags that window-level automation can find (#152). */
@OptIn(ExperimentalTestApi::class)
class InspectorChoiceControlTagsTest {

    @Test
    fun `window test tags reach the merged tree and the segments still read their labels`() = runComposeUiTest {
        var picked = "Top"
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(300.dp)) {
                    InspectorChoiceControl(
                        options = listOf("Top", "Left"),
                        selected = picked,
                        label = { "From $it" },
                        onSelect = { picked = it },
                        modifier = Modifier.fillMaxWidth(),
                        tag = { "order-$it" },
                        tagSegmentsForWindowTests = true,
                    )
                }
            }
        }
        waitForIdle()

        // Merged tree: where window-level automation looks.
        onNodeWithTag("order-Left").performClick()
        waitForIdle()
        assertEquals("Left", picked)

        val segment = onNode(hasText("From Top") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).fetchSemanticsNode()
        assertEquals(Role.RadioButton, segment.config[SemanticsProperties.Role])
    }

    @Test
    fun `without fillWidth the segments keep their natural width`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(400.dp)) {
                    for ((fill, tag) in listOf(true to "stretched", false to "natural")) {
                        InspectorChoiceControl(
                            options = listOf("This build", "All builds"),
                            selected = "This build",
                            label = { it },
                            onSelect = {},
                            modifier = Modifier.fillMaxWidth(),
                            fillWidth = fill,
                            controlTag = tag,
                        )
                    }
                }
            }
        }
        waitForIdle()
        val stretched = onNodeWithTag("stretched-segments", useUnmergedTree = true).fetchSemanticsNode().size.width
        val natural = onNodeWithTag("natural-segments", useUnmergedTree = true).fetchSemanticsNode().size.width
        assertTrue(natural < stretched, "natural $natural should be narrower than stretched $stretched")
    }

    @Test
    fun `a segment shows its tooltip on hover`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(300.dp)) {
                    InspectorChoiceControl(
                        options = listOf("Top", "Left"),
                        selected = "Top",
                        label = { it },
                        onSelect = {},
                        modifier = Modifier.fillMaxWidth(),
                        tag = { "order-$it" },
                        tooltip = { "Cascade from the $it" },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("order-Left", useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithText("Cascade from the Left").assertExists()
    }
}
