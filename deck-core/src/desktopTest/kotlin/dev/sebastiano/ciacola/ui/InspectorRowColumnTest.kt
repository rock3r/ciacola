package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement

/**
 * Animate-tab rows share one column (#516): a choice parameter's label and control start where a
 * number parameter's do, and a segmented choice ends at the same right edge as the other fields.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorRowColumnTest {

    private object NoopEditor : ParamRowEditor {
        override fun isModified(name: String) = false
        override fun setFloat(spec: ParamSpec.FloatParam, value: Float, inGesture: Boolean) = Unit
        override fun setInt(spec: ParamSpec.IntParam, value: Int, inGesture: Boolean) = Unit
        override fun setBoolean(spec: ParamSpec.BooleanParam, value: Boolean) = Unit
        override fun setChoice(spec: ParamSpec.ChoiceParam, value: String) = Unit
        override fun setString(spec: ParamSpec.StringParam, value: String) = Unit
        override fun reset(name: String) = Unit
        override fun beginGesture(label: String) = Unit
        override fun commitGesture() = Unit
    }

    private fun ComposeUiTest.bounds(tag: String): Rect = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun near(a: Float, b: Float) = abs(a - b) <= 1f

    @Test
    fun choiceParameterRowUsesTheSharedLabelAndControlColumns() = runComposeUiTest {
        val specs = listOf(
            ParamSpec.FloatParam("fadeWindow", label = "Fade window", defaultValue = 1f, range = 0.01f..1f, step = 0.01f),
            ParamSpec.ChoiceParam("axis", label = "Axis", defaultValue = "x", choices = listOf("x", "y")),
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(320.dp)) {
                    ParamSpecRows(specs, emptyMap<String, JsonElement>(), NoopEditor, tagPrefix = "test", resetKey = "n", numericFields = true)
                }
            }
        }
        waitForIdle()
        val numberLabel = bounds("ciacola-scrub-label-test-fadeWindow")
        val numberBox = bounds("ciacola-scrub-box-test-fadeWindow")
        val choiceLabel = onNodeWithText("Axis", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val choiceBox = bounds("ciacola-test-axis")
        assertTrue(near(choiceLabel.left, numberLabel.left), "Axis label starts at ${choiceLabel.left}, Fade window label at ${numberLabel.left}")
        assertTrue(near(choiceBox.left, numberBox.left), "Axis control starts at ${choiceBox.left}, number field at ${numberBox.left}")
        assertTrue(near(choiceBox.right, numberBox.right), "Axis control ends at ${choiceBox.right}, number field at ${numberBox.right}")
    }

    @Test
    fun segmentedChoiceFillsItsRow() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.width(300.dp)) {
                    InspectorChoiceControl(
                        options = listOf("On click", "With previous", "After previous"),
                        selected = "On click",
                        label = { it },
                        onSelect = {},
                        modifier = Modifier.fillMaxWidth().testTag("row"),
                        controlTag = "start",
                        textStyle = inspectorBodyStyle(),
                        segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
                    )
                }
            }
        }
        waitForIdle()
        val row = bounds("row")
        val segments = bounds("start-segments")
        assertTrue(near(segments.left, row.left) && near(segments.right, row.right), "segments $segments fill the row $row")
    }
}
