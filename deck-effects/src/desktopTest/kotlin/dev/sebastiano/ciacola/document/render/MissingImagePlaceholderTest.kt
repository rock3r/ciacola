package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MissingImagePlaceholderTest {

    @Test
    fun theTextSizeFollowsTheFrameSoEverythingFitsInside() {
        val roomy = MissingImagePlaceholderLayout.of(440.dp, 330.dp)
        assertTrue(roomy.showIcon && roomy.showLabel, "a large frame shows the icon, the label and the file name")
        assertTrue(roomy.fontSize.value * 5f <= 330f - 16f, "the three lines fit in the frame's height")

        val short = MissingImagePlaceholderLayout.of(440.dp, 60.dp)
        assertFalse(short.showIcon, "a short frame drops the icon")

        val tiny = MissingImagePlaceholderLayout.of(48.dp, 24.dp)
        assertFalse(tiny.showIcon || tiny.showLabel, "a tiny frame keeps only the file name")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theFileNameShowsOnOneLineInsideASmallFrame() = runComposeUiTest {
        setContent {
            Box(Modifier.size(160.dp, 90.dp)) {
                MissingImagePlaceholder(src = "images/a-rather-long-file-name-that-does-not-exist.png", modifier = Modifier.size(160.dp, 90.dp))
            }
        }

        onNodeWithContentDescription("Missing image: images/a-rather-long-file-name-that-does-not-exist.png").assertExists()
        val frame = onNodeWithContentDescription("Missing image: images/a-rather-long-file-name-that-does-not-exist.png").getBoundsInRoot()
        val name = onNodeWithText("a-rather-long-file-name-that-does-not-exist.png").getBoundsInRoot()
        assertTrue(name.left >= frame.left && name.right <= frame.right, "the file name stays inside the frame: $name in $frame")
        assertTrue(name.top >= frame.top && name.bottom <= frame.bottom, "the file name stays inside the frame: $name in $frame")
        assertTrue(name.bottom - name.top < (frame.bottom - frame.top) / 2, "the file name takes one line, not several: $name")
    }
}
