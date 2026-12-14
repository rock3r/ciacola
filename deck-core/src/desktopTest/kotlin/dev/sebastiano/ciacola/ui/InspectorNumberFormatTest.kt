package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** One number style for the Design tab (#504): the shared format's decimals, units and signs. */
@OptIn(ExperimentalTestApi::class)
class InspectorNumberFormatTest {

    @Test
    fun `decimals are capped and trailing zeros are trimmed`() {
        val length = InspectorNumberFormat.Length
        assertEquals("120.5", length.format(120.5))
        assertEquals("120", length.format(120.0))
        assertEquals("120.3", length.format(120.34))
        assertEquals("120.4", length.format(120.36))
        assertEquals("0", length.format(0.0))

        assertEquals("80", InspectorNumberFormat.Percent.format(80.4))
        assertEquals("1250", InspectorNumberFormat.Duration.format(1249.6))
        assertEquals("0.25", InspectorNumberFormat.plain(2).format(0.25))
        assertEquals("0.3", InspectorNumberFormat.plain(2).format(0.30))
        assertEquals("12.50", InspectorNumberFormat(decimals = 2, trimTrailingZeros = false).format(12.5))
    }

    @Test
    fun `the same kind of value has the same unit and decimals everywhere`() {
        assertEquals("px", InspectorNumberFormat.Length.unit)
        assertEquals(1, InspectorNumberFormat.Length.decimals)
        assertEquals("°", InspectorNumberFormat.Angle.unit)
        assertEquals(1, InspectorNumberFormat.Angle.decimals)
        assertEquals("%", InspectorNumberFormat.Percent.unit)
        assertEquals(0, InspectorNumberFormat.Percent.decimals)
        assertEquals("ms", InspectorNumberFormat.Duration.unit)
        assertEquals(0, InspectorNumberFormat.Duration.decimals)
        assertEquals("", InspectorNumberFormat.Count.unit)

        assertEquals("120.5px", InspectorNumberFormat.Length.formatWithUnit(120.5))
        assertEquals("-12.5°", InspectorNumberFormat.Angle.formatWithUnit(-12.5))
        assertEquals("80%", InspectorNumberFormat.Percent.formatWithUnit(80.0))
        assertEquals("300ms", InspectorNumberFormat.Duration.formatWithUnit(300.0))
    }

    @Test
    fun `negative values keep their sign, and a value that rounds to zero has none`() {
        assertEquals("-40", InspectorNumberFormat.Length.format(-40.0))
        assertEquals("-0.5", InspectorNumberFormat.Length.format(-0.5))
        assertEquals("-12.5", InspectorNumberFormat.Angle.format(-12.5))
        assertEquals("0", InspectorNumberFormat.Length.format(-0.04))
        assertEquals("0", InspectorNumberFormat.Percent.format(-0.4))
        assertEquals("0", InspectorNumberFormat.Length.format(-0.0))
        assertEquals("0.00", formatInspectorNumber(-0.001, decimals = 2, trimTrailingZeros = false))
    }

    @Test
    fun `the decimals follow the step, and the format parses back`() {
        assertEquals(0, decimalsForStep(20.0))
        assertEquals(0, decimalsForStep(1.0))
        assertEquals(1, decimalsForStep(0.5))
        assertEquals(2, decimalsForStep(0.05))
        assertEquals(2, decimalsForStep(0.01))
        assertEquals(InspectorNumberFormat.MAX_DECIMALS, decimalsForStep(1e-9))
        assertEquals(InspectorNumberFormat(unit = "°", decimals = 1), InspectorNumberFormat.forStep(0.1, unit = "°"))
        // A point, never a comma, whatever the system locale.
        assertEquals(1234.5, InspectorNumberFormat.Length.format(1234.5).toDouble())
        assertEquals("", InspectorNumberFormat.Length.format(Double.NaN))
        assertFailsWith<IllegalArgumentException> { InspectorNumberFormat(decimals = 5) }
    }

    @Test
    fun `a field and a read-only value show the same text and unit`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(300.dp, 200.dp)) {
                    Column {
                        InspectorNumberField(
                            value = -12.5,
                            onValueChange = { _, _ -> },
                            tag = "angle",
                            label = "Rotation",
                            format = InspectorNumberFormat.Angle,
                        )
                        InspectorNumberText(
                            text = InspectorNumberFormat.Angle.format(-12.5),
                            unit = InspectorNumberFormat.Angle.unit,
                            tag = "readout",
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-angle", useUnmergedTree = true).assertTextEquals("-12.5", includeEditableText = true)
        val readout = onNodeWithTag("readout", useUnmergedTree = false).fetchSemanticsNode()
        val texts = readout.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
            .map { it.text }
        assertTrue(texts == listOf("-12.5", "°"), "The readout shows the digits then the unit, got $texts")
    }
}
