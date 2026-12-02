package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.shortcut.toComposeKeyEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A text field in the timeline that registers only with the app's text-input tracker (an effect's
 * text parameter, from the shared parameter rows) keeps its keys: the timeline's transport, zoom and
 * delete keys must not run while it has focus (#329).
 */
@OptIn(ExperimentalTestApi::class, InternalJewelApi::class)
class TimelineSharedTextFieldKeysTest {
    @Test
    fun aSharedTextParameterFieldTypesTheTimelineKeysInsteadOfRunningThem() = runComposeUiTest {
        // s1:prose enters with "scramble", whose "characters" argument is a text parameter.
        val base = TimelineFixtures.deck()
        val doc = base.copy(
            slides = base.slides.map { slide ->
                slide.copy(
                    nodes = slide.nodes.map { node ->
                        if (node.id == "s1:prose") {
                            node.copy(builds = listOf(Build.Enter(beat = 1, effect = "scramble", durationMs = 300)))
                        } else {
                            node
                        }
                    },
                )
            },
        )
        val controller = TimelineFixtures.controller(doc)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        val tracker = AuthoringTextInputFocusTracker()

        setKeymapContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1400.dp, 1600.dp)) { DocumentTimelineStudioPanel(controller = controller) }
                }
            }
        }
        waitForIdle()

        val field = onNodeWithTag("ciacola-effect-arg-characters")
        field.performScrollTo()
        field.requestFocus()
        waitForIdle()
        assertTrue(tracker.hasFocusedTextInput, "The text parameter registers with the app's text-input tracker")

        val playhead = controller.playheadMs
        val zoom = controller.viewport.dpPerMs
        for (char in "kjl0=-") {
            field.type(char)
        }
        field.assertTextEquals("kjl0=-")
        assertFalse(controller.isPlaying, "K must not play the timeline")
        assertEquals(playhead, controller.playheadMs, "J and L must not step the playhead")
        assertEquals(zoom, controller.viewport.dpPerMs, "=, - and 0 must not zoom or fit the timeline")

        // Backspace deletes a character, not the selected build.
        field.press(AwtKeyEvent.VK_BACK_SPACE, '\b')
        waitForIdle()
        field.assertTextEquals("kjl0=")
        val build = controller.store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds
        assertIs<Build.Enter>(build.single(), "Backspace in the field must not delete the build")
    }

    private val awtSource = object : java.awt.Component() {}

    /** What a keyboard sends for a printable character: key-down, the typed character, key-up. */
    private fun SemanticsNodeInteraction.type(char: Char) {
        val keyCode = AwtKeyEvent.getExtendedKeyCodeForChar(char.code)
        performKeyPress(awtKey(AwtKeyEvent.KEY_PRESSED, keyCode, char))
        performKeyPress(awtKey(AwtKeyEvent.KEY_TYPED, AwtKeyEvent.VK_UNDEFINED, char))
        performKeyPress(awtKey(AwtKeyEvent.KEY_RELEASED, keyCode, char))
    }

    private fun SemanticsNodeInteraction.press(keyCode: Int, char: Char) {
        performKeyPress(awtKey(AwtKeyEvent.KEY_PRESSED, keyCode, char))
        performKeyPress(awtKey(AwtKeyEvent.KEY_RELEASED, keyCode, char))
    }

    private fun awtKey(id: Int, keyCode: Int, char: Char): KeyEvent {
        val location = if (id == AwtKeyEvent.KEY_TYPED) AwtKeyEvent.KEY_LOCATION_UNKNOWN else AwtKeyEvent.KEY_LOCATION_STANDARD
        return AwtKeyEvent(awtSource, id, 0L, 0, keyCode, char, location).toComposeKeyEvent()
    }
}
