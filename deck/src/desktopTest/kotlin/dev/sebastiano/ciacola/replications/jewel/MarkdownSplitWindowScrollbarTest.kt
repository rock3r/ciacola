package dev.sebastiano.ciacola.replications.jewel

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The live Markdown window's scrollbar shows where the preview is: moved by the loop, or by the user after an edit. */
@OptIn(ExperimentalTestApi::class)
class MarkdownSplitWindowScrollbarTest {
    /** Before and after the part of the 14 s loop that scrolls the preview. */
    private val beforeScroll = 8_400L
    private val afterScroll = 13_600L
    private var loopMillis by mutableLongStateOf(beforeScroll)

    private fun scrollbarTest(block: ComposeUiTest.() -> Unit) = runDesktopComposeUiTest(width = 1000, height = 400) {
        setContent { MarkdownStandaloneSampleSpecimen(loopMillis = loopMillis, modifier = Modifier.fillMaxSize()) }
        waitForIdle()
        block()
    }

    private fun ComposeUiTest.thumbTopAt(millis: Long): Int {
        loopMillis = millis
        waitForIdle()
        return thumbTop()
    }

    /** The first row of the thumb, in the 6 px strip at the right edge below the title bar. */
    private fun ComposeUiTest.thumbTop(): Int {
        val pixels = onRoot().captureToImage().toPixelMap()
        val top = (40 until pixels.height - 4).firstOrNull { y -> pixels[pixels.width - 3, y].isThumb() }
        return checkNotNull(top) { "The scrollbar thumb is not drawn" }
    }

    private fun Color.isThumb(): Boolean {
        val thumb = Color(0xFFC4C8D0)
        return abs(red - thumb.red) < 0.02f && abs(green - thumb.green) < 0.02f && abs(blue - thumb.blue) < 0.02f
    }

    @Test
    fun `the loop moves the scrollbar while it scrolls the preview`() = scrollbarTest {
        assertTrue(thumbTopAt(afterScroll) > thumbTopAt(beforeScroll) + 50)
    }

    @Test
    fun `after an edit the loop leaves the scrollbar with the still preview`() = scrollbarTest {
        onNodeWithText("Clear").performClick()
        waitForIdle()
        onNode(hasSetTextAction()).assertExists() // The click reached the button: the source is a text field now.

        assertEquals(thumbTopAt(beforeScroll), thumbTopAt(afterScroll))
    }

    @Test
    fun `after an edit the scrollbar follows the wheel`() = scrollbarTest {
        onNodeWithText("Clear").performClick()
        waitForIdle()
        onNode(hasSetTextAction()).performTextReplacement(List(60) { "Paragraph $it" }.joinToString("\n\n"))
        waitForIdle()
        val top = thumbTop()

        onRoot().performMouseInput {
            moveTo(Offset(750f, 200f))
            repeat(30) { scroll(10f) }
        }
        waitForIdle()

        assertTrue(thumbTop() > top + 50, "the thumb follows the preview down")
    }
}
