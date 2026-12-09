package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import kotlin.test.Test
import kotlin.test.assertEquals

class StageRotateMathTest {

    private val pivot = Offset(100f, 100f)

    @Test
    fun `the pointer angle turns clockwise on screen`() {
        assertEquals(0.0, pointerAngleDegrees(pivot, Offset(150f, 100f)), 1e-9)
        assertEquals(90.0, pointerAngleDegrees(pivot, Offset(100f, 150f)), 1e-9, "below the pivot is a quarter turn clockwise")
        assertEquals(-90.0, pointerAngleDegrees(pivot, Offset(100f, 50f)), 1e-9)
        assertEquals(180.0, pointerAngleDegrees(pivot, Offset(50f, 100f)), 1e-9)
    }

    @Test
    fun `an angle step takes the short way round`() {
        assertEquals(20.0, angleStepDegrees(170.0, -170.0), 1e-9)
        assertEquals(-20.0, angleStepDegrees(-170.0, 170.0), 1e-9)
        assertEquals(180.0, angleStepDegrees(0.0, 180.0), 1e-9)
        assertEquals(0.0, angleStepDegrees(45.0, 405.0), 1e-9)
    }

    @Test
    fun `the tracker keeps counting past half a turn`() {
        val tracker = RotateDragTracker(pivot, Offset(150f, 100f))
        // Clockwise through 90, 180 and on to 270 degrees, in small steps.
        for (deg in 10..270 step 10) {
            val rad = Math.toRadians(deg.toDouble())
            tracker.moveTo(Offset(100f + 50f * kotlin.math.cos(rad).toFloat(), 100f + 50f * kotlin.math.sin(rad).toFloat()))
        }
        assertEquals(270.0, tracker.turnedDegrees, 1e-3)
    }

    @Test
    fun `the tracker ignores a pointer on the pivot`() {
        val tracker = RotateDragTracker(pivot, Offset(150f, 100f))
        tracker.moveTo(Offset(100f, 150f))
        assertEquals(90.0, tracker.moveTo(Offset(100.5f, 100.5f)), 1e-9, "no angle on the pivot itself")
        assertEquals(180.0, tracker.moveTo(Offset(40f, 100f)), 1e-9)
    }

    @Test
    fun `angles snap to the half unit grid like the rotation field`() {
        assertEquals(mapOf("a" to 32.5), rotatedAngles(mapOf("a" to 10.0), 22.4, snapToSteps = false))
        assertEquals(mapOf("a" to 32.0), rotatedAngles(mapOf("a" to 10.0), 22.2, snapToSteps = false))
    }

    @Test
    fun `shift snaps a single node to 45 degree steps like Keynote`() {
        assertEquals(45.0, ROTATE_SNAP_STEP_DEGREES)
        assertEquals(mapOf("a" to 45.0), rotatedAngles(mapOf("a" to 10.0), 22.4, snapToSteps = true), "32.4° lands on 45°")
        assertEquals(mapOf("a" to 0.0), rotatedAngles(mapOf("a" to 10.0), 10.0, snapToSteps = true), "20° lands on 0°")
        assertEquals(mapOf("a" to -90.0), rotatedAngles(mapOf("a" to 0.0), -80.0, snapToSteps = true))
        assertEquals(mapOf("a" to 135.0), rotatedAngles(mapOf("a" to 100.0), 30.0, snapToSteps = true))
    }

    @Test
    fun `shift snaps the turn of several nodes so they keep their relative angles`() {
        val angles = rotatedAngles(mapOf("a" to 10.0, "b" to -5.0), 32.4, snapToSteps = true)
        assertEquals(mapOf("a" to 55.0, "b" to 40.0), angles, "a 32.4° turn snaps to 45°")
        assertEquals(mapOf("a" to 10.0, "b" to -5.0), rotatedAngles(mapOf("a" to 10.0, "b" to -5.0), 20.0, snapToSteps = true))
    }

    @Test
    fun `the readout shows degrees and a sign for a group turn`() {
        assertEquals("30°", formatRotationReadout(30.0))
        assertEquals("-7.5°", formatRotationReadout(-7.5))
        assertEquals("+15°", formatRotationReadout(15.0, signed = true))
        assertEquals("0°", formatRotationReadout(0.0, signed = true))
    }
}
