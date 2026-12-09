package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ContextMenuState
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MenuTooltipGateTest {

    @Test
    fun theTooltipStaysHiddenFromMenuOpenUntilThePointerLeavesAfterTheMenuCloses() {
        val gate = MenuTooltipGate()
        assertTrue(gate.tooltipEnabled, "a target with a closed menu shows its tooltip")

        gate.menuState.status = ContextMenuState.Status.Open(Rect(0f, 0f, 1f, 1f))
        gate.onMenuOpened()
        assertFalse(gate.tooltipEnabled, "no tooltip while the menu is open")

        // The pointer moving onto the menu leaves the target, but the menu is still open.
        gate.onPointerExit()
        assertFalse(gate.tooltipEnabled)

        gate.menuState.status = ContextMenuState.Status.Closed
        assertFalse(gate.tooltipEnabled, "the tooltip does not pop up again under a resting pointer")

        gate.onPointerExit()
        assertTrue(gate.tooltipEnabled, "after the pointer leaves, the next hover shows the tooltip again")
    }
}
