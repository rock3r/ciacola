package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** Text from an app that copies line breaks other than `\n`. */
@OptIn(ExperimentalTestApi::class, ExperimentalFoundationApi::class)
class LineFeedsOnlyTest {

    @Test
    fun everyLineBreakBecomesALineFeedAndTheCaretStaysAfterTheInsertedText() = runComposeUiTest {
        val state = TextFieldState("start end", TextRange("start ".length))
        setContent {
            BasicTextField(
                state = state,
                inputTransformation = LineFeedsOnly,
                lineLimits = TextFieldLineLimits.MultiLine(),
                modifier = Modifier.size(200.dp, 160.dp).testTag("field"),
            )
        }
        onNodeWithTag("field").performTextInput("one\r\ntwo\rthree\nfour\u000Bfive\u2028six\u2029seven\r\n\r\n")
        waitForIdle()
        val inserted = "one\ntwo\nthree\nfour\nfive\nsix\nseven\n\n"
        assertEquals("start ${inserted}end", state.text.toString())
        assertEquals(TextRange("start $inserted".length), state.selection)

        runOnIdle { state.undoState.undo() }
        assertEquals("start end", state.text.toString(), "one undo takes the whole insert back")
        assertEquals(TextRange("start ".length), state.selection)
    }
}
