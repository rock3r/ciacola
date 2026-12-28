package dev.sebastiano.ciacola.replications.jewel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

/**
 * The Width Fraction parameter of the "Adaptive Wireframe Panes" specimen. The specimen writes its
 * current width on the stage. At [CENTER_MS] of its loop, that is the width of the parameter.
 */
@OptIn(ExperimentalTestApi::class)
class AdaptiveWireframeWidthTest {
    private var widthFraction by mutableStateOf(0.725f)

    @Test
    fun `the ends of the width slider change the width`() = runComposeUiTest {
        widthFraction = 0.425f
        setContent { AdaptiveWireframePanesSpecimen(loopMillis = CENTER_MS, widthFraction = widthFraction) }
        onNodeWithText("width 42%").assertExists()

        widthFraction = 0.935f
        waitForIdle()
        onNodeWithText("width 93%").assertExists()
    }

    @Test
    fun `a new width in the inspector shows after a size was picked on the stage`() = runComposeUiTest {
        setContent { AdaptiveWireframePanesSpecimen(loopMillis = CENTER_MS, widthFraction = widthFraction) }
        onNodeWithText("width 72%").assertExists()

        onNodeWithText("Compact").performClick()
        waitForIdle()
        onNodeWithText("width 72%").assertDoesNotExist()

        widthFraction = 0.855f
        waitForIdle()
        onNodeWithText("width 85%").assertExists()
    }

    private companion object {
        const val CENTER_MS = 800L
    }
}
