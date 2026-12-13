package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** `designActivatableFocus`, now a `Modifier.Node` (#234), reports focus and draws its ring. */
@OptIn(ExperimentalTestApi::class)
class DesignActivatableFocusTest {

    @Test
    fun aFocusableControlReportsFocusAndDrawsTheRingOnlyWhileFocused() = runComposeUiTest {
        val events = mutableListOf<Boolean>()
        val other = FocusRequester()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Column {
                    Box(
                        Modifier
                            .size(40.dp)
                            .background(Color.Black)
                            .testTag("control")
                            .designActivatableFocus(
                                ringColor = Color.Red,
                                makeFocusable = true,
                                onFocusedChanged = { events += it },
                            ),
                    )
                    Box(Modifier.size(10.dp).focusRequester(other).focusable())
                }
            }
        }
        waitForIdle()
        assertEquals(Color.Black, onNodeWithTag("control").captureToImage().toPixelMap()[20, 1])

        onNodeWithTag("control").requestFocus()
        waitForIdle()
        onNodeWithTag("control").assertIsFocused()
        assertEquals(listOf(true), events)
        assertEquals(Color.Red, onNodeWithTag("control").captureToImage().toPixelMap()[20, 1])

        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertEquals(listOf(true, false), events)
        assertEquals(Color.Black, onNodeWithTag("control").captureToImage().toPixelMap()[20, 1])
    }
}
