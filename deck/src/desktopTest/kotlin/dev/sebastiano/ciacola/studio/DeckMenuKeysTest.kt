package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The menu bar takes a key that no window content took, so an item must drop its key where Studio's binding yields. */
@OptIn(ExperimentalTestApi::class)
class DeckMenuKeysTest {
    private val talk = DeckEntry(id = "talk", title = "Talk")
    private val other = DeckEntry(id = "other", title = "Other")

    @Test
    fun theDeckMenuHasNoKeysWhileTheKeyboardIsTaken() = runComposeUiTest {
        var typing by mutableStateOf(false)
        val specimen = DocumentKeyboardCaptureController()
        val opened = mutableListOf<DeckEntry>()
        val window = DeckMenuWindow(
            activeDeckProvider = { talk },
            onSelectDeck = opened::add,
            animaticProvider = { error("The menu does not navigate") },
            isTextInputActiveProvider = { typing },
            isStudioOpenProvider = { true },
            keyboardController = specimen,
            entries = listOf(talk, other),
        )
        val bar = JMenuBar()
        setContent {
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { Menu("Deck") { with(window) { Menu() } } }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        fun otherItem() = bar.getMenu(0).getItem(1)
        assertNotNull(otherItem().accelerator, "the key works from the stage")

        typing = true
        waitForIdle()
        assertNull(otherItem().accelerator, "a key pressed while typing must not switch deck")
        runOnIdle { otherItem().doClick() }
        assertEquals(listOf(other), opened, "a click still switches deck")

        typing = false
        waitForIdle()
        assertNotNull(otherItem().accelerator, "the key is back after typing")

        specimen.enterInteractive("s1", "keys")
        waitForIdle()
        assertNull(otherItem().accelerator, "a live specimen on the slide keeps every key")
    }
}
