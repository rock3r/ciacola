// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// Ciacola vendoring: new test for the punctuation and named-key labels in JewelKeyStroke.displayText.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Punctuation and named keys print a fixed label on macOS and on Windows/Linux, whether or not the AWT toolkit has
 * loaded yet. Before the fix they printed AWT's key text, so `Ctrl+/` came out as `Ctrl+Slash` before the toolkit loaded,
 * and on a Mac the Windows/Linux notation showed `⏎` and `⎋` after it loaded.
 */
internal class JewelKeyStrokePunctuationTest {
    private val symbols =
        listOf(
            Key.Slash to "/",
            Key.Backslash to "\\",
            Key.Equals to "=",
            Key.Minus to "-",
            Key.Plus to "+",
            Key.Comma to ",",
            Key.Period to ".",
            Key.Semicolon to ";",
            Key.Apostrophe to "'",
            Key.Grave to "`",
            Key.LeftBracket to "[",
            Key.RightBracket to "]",
        )

    @Test
    fun `punctuation prints its symbol in the Windows and Linux notation`() {
        for ((key, symbol) in symbols) {
            assertEquals("Ctrl+$symbol", JewelKeyStroke(key, ctrl = true).displayText(isMac = false))
            assertEquals("Ctrl+Shift+$symbol", JewelKeyStroke(key, ctrl = true, shift = true).displayText(isMac = false))
            assertEquals(symbol, JewelKeyStroke(key).displayText(isMac = false))
        }
    }

    @Test
    fun `punctuation prints its symbol in the macOS notation`() {
        for ((key, symbol) in symbols) {
            assertEquals("⌘$symbol", JewelKeyStroke(key, meta = true).displayText(isMac = true))
            assertEquals("⌥⇧⌘$symbol", JewelKeyStroke(key, alt = true, shift = true, meta = true).displayText(isMac = true))
            assertEquals(symbol, JewelKeyStroke(key).displayText(isMac = true))
        }
    }

    @Test
    fun `named keys keep their names and macOS glyphs`() {
        assertEquals("Ctrl+F1", JewelKeyStroke(Key.F1, ctrl = true).displayText(isMac = false))
        assertEquals("Ctrl+A", JewelKeyStroke(Key.A, ctrl = true).displayText(isMac = false))
        assertEquals("⌘A", JewelKeyStroke(Key.A, meta = true).displayText(isMac = true))
        assertEquals("⌘⌫", JewelKeyStroke(Key.Backspace, meta = true).displayText(isMac = true))
    }

    @Test
    fun `named keys print fixed names off macOS and glyphs on macOS`() {
        val expected =
            listOf(
                Triple(Key.Enter, "Enter", "↩"),
                Triple(Key.Escape, "Escape", "⎋"),
                Triple(Key.Spacebar, "Space", "␣"),
                Triple(Key.Tab, "Tab", "⇥"),
                Triple(Key.Backspace, "Backspace", "⌫"),
                Triple(Key.Delete, "Delete", "⌦"),
                Triple(Key.DirectionUp, "Up", "↑"),
                Triple(Key.DirectionDown, "Down", "↓"),
                Triple(Key.DirectionLeft, "Left", "←"),
                Triple(Key.DirectionRight, "Right", "→"),
                Triple(Key.PageUp, "Page Up", "⇞"),
                Triple(Key.PageDown, "Page Down", "⇟"),
                Triple(Key.MoveHome, "Home", "↖"),
                Triple(Key.MoveEnd, "End", "↘"),
            )
        for ((key, other, mac) in expected) {
            assertEquals("Ctrl+$other", JewelKeyStroke(key, ctrl = true).displayText(isMac = false))
            assertEquals("⌘$mac", JewelKeyStroke(key, meta = true).displayText(isMac = true))
        }
    }

    @Test
    fun `labels do not change once the AWT toolkit loads`() {
        val before = JewelKeyStroke(Key.Slash, ctrl = true).displayText(isMac = false)
        java.awt.Toolkit.getDefaultToolkit()
        assertEquals(before, JewelKeyStroke(Key.Slash, ctrl = true).displayText(isMac = false))
        assertEquals("Ctrl+Enter", JewelKeyStroke(Key.Enter, ctrl = true).displayText(isMac = false))
        assertEquals("Escape", JewelKeyStroke(Key.Escape).displayText(isMac = false))
    }

    @Test
    fun `a chord joins both strokes`() {
        val chord = JewelKeySequence(JewelKeyStroke(Key.K, ctrl = true), JewelKeyStroke(Key.Slash, ctrl = true))
        assertEquals("Ctrl+K, Ctrl+/", "${chord.first.displayText(isMac = false)}, ${chord.second!!.displayText(isMac = false)}")
    }
}
