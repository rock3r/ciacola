package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** [ApplyChangedArguments] writes changed arguments once the frame is applied, never while composing (#228). */
@OptIn(ExperimentalTestApi::class)
class AppliedArgumentsTest {

    private class Target(var label: String, var hook: String)

    @Test
    fun aChangedArgumentIsWrittenOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        var label by mutableStateOf("first")
        val seenWhileComposing = mutableListOf<String>()
        lateinit var target: Target
        setContent {
            val current = label
            target = remember { Target(current, hook = "none") }
            ApplyChangedArguments {
                write(current) { target.label = it }
            }
            seenWhileComposing += target.label
        }
        waitForIdle()
        runOnIdle { label = "second" }
        waitForIdle()

        assertEquals(listOf("first", "first"), seenWhileComposing.take(2), "composition never writes the field")
        assertEquals("second", target.label, "the field holds the new argument once the frame is applied")
    }

    @Test
    fun anUnchangedArgumentKeepsAValueTheHostSetAfterTheCall() = runComposeUiTest {
        var label by mutableStateOf("first")
        var recompose by mutableIntStateOf(0)
        lateinit var target: Target
        setContent {
            recompose
            val current = label
            target = remember { Target(current, hook = "none") }
            ApplyChangedArguments {
                write(current) { target.label = it }
                write("none") { target.hook = it }
            }
            // The host sets the hook itself, after the call, as Studio's root still does for some fields.
            target.hook = "host"
        }
        waitForIdle()
        runOnIdle { recompose++ }
        waitForIdle()
        assertEquals("host", target.hook, "an argument that did not change does not replace the host's value")

        runOnIdle { label = "second" }
        waitForIdle()
        assertEquals("second", target.label)
        assertEquals("host", target.hook)
    }
}
