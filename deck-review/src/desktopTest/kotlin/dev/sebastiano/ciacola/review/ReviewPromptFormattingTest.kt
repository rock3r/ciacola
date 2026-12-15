package dev.sebastiano.ciacola.review

import androidx.compose.ui.input.key.Key
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.primaryShortcutText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Review panel hint reflects the modifier-free Review mode UI. */
class ReviewPromptFormattingTest {

    @Test
    fun commentHintMatchesTheModifierFreeReviewMode() {
        val commentKey = primaryShortcutText(Key.M, shift = true)
        assertEquals(
            "Click any element or press C / $commentKey to comment.",
            reviewCommentHint(reviewModeActive = true),
        )
        val outside = reviewCommentHint(reviewModeActive = false)
        // The only modifier hint is the host OS's own comment shortcut (⇧⌘M on macOS, Ctrl+Shift+M elsewhere).
        // Besides the comment keys, only the keymap key of Switch Between Review and Edit may appear.
        val inspectKey = StudioKeymap.Default.shortcutText(StudioActions.SwitchReviewEdit).orEmpty()
        val withoutCommentKey = outside.replace(commentKey, "").replace(inspectKey, "")
        assertFalse(
            withoutCommentKey.contains("Ctrl") || withoutCommentKey.contains("⌘"),
            "No legacy modifier instructions: $outside",
        )
        assertFalse(outside.contains("Story window"), "No legacy window names: $outside")
    }
}
