@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.skiko.hostOs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ShortcutTextTest {
    @Test
    fun primaryAndPlainShortcutTextUseTheHostNotation() {
        if (hostOs.isMacOS) {
            assertEquals("⌘Z", primaryShortcutText(Key.Z))
            assertEquals("⇧⌘Z", primaryShortcutText(Key.Z, shift = true))
            assertEquals("↩", plainShortcutText(Key.Enter))
        } else {
            assertEquals("Ctrl+Z", primaryShortcutText(Key.Z))
            assertEquals("Ctrl+Shift+Z", primaryShortcutText(Key.Z, shift = true))
            assertEquals("Enter", plainShortcutText(Key.Enter))
        }
    }

    @Test
    fun defaultKeymapUndoLabelHasNoMacGlyphsOffMacOs() {
        val undo = StudioKeymap.Default.shortcutText(StudioActions.Undo)!!
        if (hostOs.isMacOS) {
            assertEquals("⌘Z", undo)
        } else {
            assertEquals("Ctrl+Z", undo)
            for (glyph in listOf("⌘", "⌥", "⇧", "↩", "⌃")) assertFalse(glyph in undo, "$glyph in $undo")
        }
    }
}
