package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.internal.EaselRangeSlider
import dev.bnorm.storyboard.easel.internal.EaselSliderColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class EaselRangeSliderTest {
    private val colors = EaselSliderColors(Color.White, Color.Blue, Color.Gray)

    private fun dragFromCentre(dx: Float): ClosedFloatingPointRange<Float> {
        var range by mutableStateOf(5f..5f)
        runComposeUiTest {
            setContent {
                EaselRangeSlider(
                    value = range,
                    onValueChange = { range = it },
                    valueRange = 0f..10f,
                    colors = colors,
                    modifier = Modifier.width(220.dp).testTag("range"),
                )
            }
            onNodeWithTag("range").performTouchInput {
                down(center)
                moveBy(androidx.compose.ui.geometry.Offset(dx, 0f))
                up()
            }
            waitForIdle()
        }
        return range
    }

    @Test
    fun `coincident thumbs separate to the left by moving the start thumb`() {
        val range = dragFromCentre(-60f)
        assertTrue(range.start < 5f, "start should move left, was $range")
        assertEquals(5f, range.endInclusive, 0.01f)
    }

    @Test
    fun `coincident thumbs separate to the right by moving the end thumb`() {
        val range = dragFromCentre(60f)
        assertEquals(5f, range.start, 0.01f)
        assertTrue(range.endInclusive > 5f, "end should move right, was $range")
    }
}
