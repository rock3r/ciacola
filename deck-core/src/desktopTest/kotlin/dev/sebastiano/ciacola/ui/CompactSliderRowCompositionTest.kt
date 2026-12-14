package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A change to the value that a [CompactSliderRow] shows from outside (an undo, another selection)
 * composes the row once. The row used to copy that value into its drag state during composition,
 * which made it compose a second time for every change (#228).
 */
@OptIn(ExperimentalTestApi::class)
class CompactSliderRowCompositionTest {

    @AfterTest
    fun clearProbe() {
        StudioCompositionProbe.listener = null
    }

    @Test
    fun anOutsideValueChangeComposesTheRowOnceAndShowsTheNewValue() = runComposeUiTest {
        var value by mutableFloatStateOf(0.2f)
        val rowCompositions = AtomicInteger()
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.CompactSliderRow) rowCompositions.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(320.dp)) {
                    CompactSliderRow(
                        label = "Opacity",
                        value = value,
                        valueRange = 0f..1f,
                        valueText = "%.2f".format(value),
                        tagPrefix = "opacity",
                        modified = false,
                        onReset = null,
                        onGestureStart = {},
                        onChange = {},
                        onGestureEnd = {},
                    )
                }
            }
        }
        waitForIdle()
        val before = rowCompositions.get()

        val changes = listOf(0.4f, 0.6f, 0.8f, 1.0f, 0.1f)
        changes.forEach { next ->
            runOnIdle { value = next }
            waitForIdle()
        }

        assertEquals(changes.size, rowCompositions.get() - before, "one composition per outside value change")
        val range = onNodeWithTag("ciacola-opacity-slider", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.1f, range.current, "the slider shows the outside value")
    }
}
