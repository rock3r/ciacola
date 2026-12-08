package dev.sebastiano.ciacola.ui

import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** How a float or int parameter reads as a typed numeric field. */
class NumericParamFormatTest {

    @Test
    fun aParamWithoutAStepStepsByARoundShareOfItsRange() {
        val distance = numericParamFormat(ParamSpec.FloatParam("distance", "Distance", 48f, 0f..1920f, unit = "px"))!!
        assertEquals(20.0, distance.step)
        assertEquals(1, distance.decimals, "one more decimal than the step, so values between steps can be typed")
        assertEquals("px", distance.unit)
        assertEquals("Distance", distance.label)
        assertEquals(0.0..1920.0, distance.range)

        val center = numericParamFormat(ParamSpec.FloatParam("centerX", "Center X", 0.5f, 0f..1f))!!
        assertEquals(0.01, center.step, 1e-12)
        assertEquals(3, center.decimals)
        assertEquals("", center.unit)
    }

    @Test
    fun aParamsOwnStepAndDecimalsWin() {
        val f = numericParamFormat(ParamSpec.FloatParam("fade", "Fade share", 0.2f, 0f..1f, step = 0.05f))!!
        assertEquals(0.05, f.step, 1e-6)
        assertEquals(2, f.decimals)
        val whole = numericParamFormat(ParamSpec.FloatParam("angle", "Angle", 90f, 0f..360f, step = 1f))!!
        assertEquals(0, whole.decimals)
        val cycles = numericParamFormat(ParamSpec.IntParam("cycles", "Cycles", 3, 1..20))!!
        assertEquals(1.0, cycles.step)
        assertEquals(0, cycles.decimals)
        assertEquals(1.0..20.0, cycles.range)
    }

    @Test
    fun aShortUnitAtTheEndOfTheLabelBecomesTheFieldsUnit() {
        val em = numericParamFormat(ParamSpec.FloatParam("distance", "Distance (em)", 1f, 0f..5f, step = 0.05f))!!
        assertEquals("Distance", em.label)
        assertEquals("em", em.unit)
        val deg = numericParamFormat(ParamSpec.FloatParam("tilt", "Tilt (deg)", 8f, -90f..90f, step = 0.5f))!!
        assertEquals("Tilt", deg.label)
        assertEquals("°", deg.unit)
        // Anything else in parentheses is part of the name.
        val other = numericParamFormat(ParamSpec.FloatParam("angle", "Direction (no repeat, deg)", 45f, -180f..180f))!!
        assertEquals("Direction (no repeat, deg)", other.label)
        assertEquals("", other.unit)
    }

    @Test
    fun onlyNumbersHaveANumericFormat() {
        assertNull(numericParamFormat(ParamSpec.BooleanParam("bounce", "Bounce", false)))
    }

    @Test
    fun roundStepsAreOneTwoOrFiveTimesAPowerOfTen() {
        assertEquals(20.0, roundStep(19.2))
        assertEquals(2.0, roundStep(2.0))
        assertEquals(0.5, roundStep(0.45), 1e-12)
        assertEquals(1.0, roundStep(0.9), 1e-12)
        assertEquals(0, decimalsOf(20.0))
        assertEquals(1, decimalsOf(0.5))
        assertEquals(2, decimalsOf(0.05))
    }

    @Test
    fun aFieldTakesAsManyDigitsAsItsRangeNeedsAndNeverFewerThanTheDefault() {
        val seed = ParamSpec.IntParam("seed", label = "Seed", defaultValue = 1, range = Int.MIN_VALUE..Int.MAX_VALUE)
        assertEquals(10, numericParamFormat(seed)?.maxDigits)
        val distance = ParamSpec.FloatParam("distance", label = "Distance", defaultValue = 48f, range = 0f..1920f)
        assertEquals(DEFAULT_NUMBER_FIELD_DIGITS, numericParamFormat(distance)?.maxDigits)
        assertEquals(DEFAULT_NUMBER_FIELD_DIGITS, wholeDigitsFor(0.0..1.0))
        assertEquals(9, wholeDigitsFor(-123_456_789.0..0.0))
        // The sign is not a digit: Int.MIN_VALUE fits in ten.
        assertEquals("-2147483648", sanitizeNumberEdit("1", "-2147483648", allowNegative = true, decimals = 0, maxDigits = 10))
        assertEquals("1", sanitizeNumberEdit("1", "12345678901", allowNegative = true, decimals = 0, maxDigits = 10))
    }
}
