package dev.sebastiano.ciacola.replications.jewel

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test

/** Clicks in the "Gemini Chat Composer" specimen of a slide. */
@OptIn(ExperimentalTestApi::class)
class GeminiChatComposerClicksTest {

    @Test
    fun theFirstSubmitTakesTheAttachedFileAway() = runDesktopComposeUiTest(width = 1000, height = 700) {
        setContent {
            // The script has attached the file, and its popup is gone.
            GeminiChatComposerSpecimen(loopMillis = 4_800L, modifier = Modifier.size(980.dp, 680.dp))
        }
        onAllNodesWithText("@MainActivity.kt").assertCountEquals(1)

        onNodeWithText("Submit").performClick()
        onAllNodesWithText("@MainActivity.kt").assertCountEquals(0)

        onNodeWithText("Submit").performClick()
        onAllNodesWithText("@MainActivity.kt").assertCountEquals(1)
    }
}
