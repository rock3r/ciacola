package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The timeline focus hairline, which moved from `composed {}` to `Modifier.Node` (#234), draws its
 * 1dp line only while focus is inside it and it is enabled, and follows a new colour.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineFocusHairlineTest {

    @Test
    fun theLineShowsOnlyWhileFocusIsInsideAndItIsEnabled() = runComposeUiTest {
        val inside = FocusRequester()
        val outside = FocusRequester()
        var enabled by mutableStateOf(true)
        var color by mutableStateOf(Color.Red)
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Column(Modifier.background(Color.White)) {
                    Box(
                        Modifier.size(20.dp)
                            .timelineFocusHairline(enabled = enabled, color = color)
                            .testTag("hairline"),
                    ) {
                        Box(Modifier.padding(5.dp).size(4.dp).focusRequester(inside).focusable())
                    }
                    Box(Modifier.size(4.dp).focusRequester(outside).focusable())
                }
            }
        }
        fun corner(): Color = onNodeWithTag("hairline").captureToImage().toPixelMap()[0, 0]
        fun centre(): Color = onNodeWithTag("hairline").captureToImage().toPixelMap()[10, 10]

        waitForIdle()
        assertEquals(Color.White, corner(), "no line without focus")

        runOnIdle { inside.requestFocus() }
        waitForIdle()
        assertEquals(Color.Red, corner(), "the line shows while a child has focus")
        assertEquals(Color.White, centre(), "the line is only at the edge")

        runOnIdle { color = Color.Blue }
        waitForIdle()
        assertEquals(Color.Blue, corner(), "a new colour redraws the line")

        runOnIdle { enabled = false }
        waitForIdle()
        assertEquals(Color.White, corner(), "a disabled hairline draws nothing")

        runOnIdle { enabled = true }
        waitForIdle()
        assertEquals(Color.Blue, corner())

        runOnIdle { outside.requestFocus() }
        waitForIdle()
        assertEquals(Color.White, corner(), "the line goes when focus leaves")
    }
}
