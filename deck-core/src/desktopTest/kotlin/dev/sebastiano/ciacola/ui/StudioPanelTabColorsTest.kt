package dev.sebastiano.ciacola.ui

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.intui.standalone.styling.Default
import org.jetbrains.jewel.ui.component.styling.TabColors

/** Studio's panel tab strips paint no fill behind a tab at rest, in both themes. */
class StudioPanelTabColorsTest {

    @Test
    fun theLightStripHasNoFillBehindItsTabs() {
        val base = TabColors.Default.light()
        val colors = studioPanelTabColors(base)
        assertEquals(Color.Unspecified, colors.background)
        assertEquals(Color.Unspecified, colors.backgroundSelected)
        assertEquals(Color.Unspecified, colors.backgroundDisabled)
        // Hover and press keep Jewel's fill, and the underline still marks the selected tab.
        assertEquals(base.backgroundHovered, colors.backgroundHovered)
        assertEquals(base.backgroundPressed, colors.backgroundPressed)
        assertEquals(base.underlineSelected, colors.underlineSelected)
        assertEquals(base.contentSelected, colors.contentSelected)
    }

    @Test
    fun theDarkStripDoesNotChange() {
        val base = TabColors.Default.dark()
        assertEquals(base, studioPanelTabColors(base))
    }
}
