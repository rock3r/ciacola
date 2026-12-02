// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.utf16CodePoint
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.skiko.hostOs

/**
 * A host-neutral keyboard stroke based on Compose [Key] and modifier flags — deliberately not `javax.swing.KeyStroke`.
 */
@ApiStatus.Experimental
@ExperimentalJewelApi
public data class JewelKeyStroke(
    /** Primary Compose key for this stroke. */
    val key: Key,
    /** Whether Control must be held. */
    val ctrl: Boolean = false,
    /** Whether Shift must be held. */
    val shift: Boolean = false,
    /** Whether Alt or Option must be held. */
    val alt: Boolean = false,
    /** Whether Meta or Command must be held. */
    val meta: Boolean = false,
) {
    /** Returns `true` when [event] matches this key and all modifier flags. */
    public fun matches(event: KeyEvent): Boolean =
        event.key == key &&
            event.isCtrlPressed == ctrl &&
            event.isShiftPressed == shift &&
            event.isAltPressed == alt &&
            event.isMetaPressed == meta

    /**
     * A human-readable label for the stroke, rendered the way the host OS does: macOS uses the modifier glyphs `⌃⌥⇧⌘`
     * (in that order, no separators) and key glyphs like `⌫ ⌦ ↩`, every other OS uses `Ctrl+Alt+Shift+Meta+` text. It
     * is display only — never parse it back.
     */
    public fun displayText(): String = displayText(isMac = hostOs.isMacOS)

    // Ciacola vendoring: the host check moves to [displayText] so tests can render both notations on one host.
    internal fun displayText(isMac: Boolean): String =
        if (isMac) {
            buildString {
                if (ctrl) append("⌃") // ⌃
                if (alt) append("⌥") // ⌥
                if (shift) append("⇧") // ⇧
                if (meta) append("⌘") // ⌘
                append(macKeyText())
            }
        } else {
            buildString {
                if (ctrl) append("Ctrl+")
                if (alt) append("Alt+")
                if (shift) append("Shift+")
                if (meta) append("Meta+")
                append(shortcutKeyLabel(key))
            }
        }

    /** macOS shows a handful of keys as glyphs; everything else keeps its plain key label. */
    private fun macKeyText(): String =
        when (key) {
            Key.Backspace -> "⌫" // ⌫
            Key.Delete -> "⌦" // ⌦
            Key.Enter -> "↩" // ↩
            Key.Escape -> "⎋" // ⎋
            Key.Tab -> "⇥" // ⇥
            Key.Spacebar -> "␣" // ␣
            Key.DirectionUp -> "↑" // ↑
            Key.DirectionDown -> "↓" // ↓
            Key.DirectionLeft -> "←" // ←
            Key.DirectionRight -> "→" // →
            // Ciacola vendoring: the macOS glyphs for the paging keys, which AWT printed only once its toolkit loaded.
            Key.PageUp -> "⇞"
            Key.PageDown -> "⇟"
            Key.MoveHome -> "↖"
            Key.MoveEnd -> "↘"
            else -> shortcutKeyLabel(key)
        }

    /** Factory and event-conversion helpers for [JewelKeyStroke]. */
    public companion object {
        private val modifierKeyCodes =
            setOf(
                java.awt.event.KeyEvent.VK_CONTROL,
                java.awt.event.KeyEvent.VK_SHIFT,
                java.awt.event.KeyEvent.VK_ALT,
                java.awt.event.KeyEvent.VK_ALT_GRAPH,
                java.awt.event.KeyEvent.VK_META,
                java.awt.event.KeyEvent.VK_WINDOWS,
            )

        /**
         * The stroke represented by a key-down event, or null for modifier-only or unmappable key-downs.
         *
         * Modifier-only key-downs must never participate in stroke matching: the Ctrl arriving ahead of a chord's
         * second stroke would otherwise register as a nonmatching second stroke and cancel the pending chord. An
         * unmappable key-down — macOS `fn`, for instance, arrives as [Key.Unknown] (VK_UNDEFINED) — is likewise
         * dropped: it can never form a real binding, so it must not be recorded as "Unknown keyCode: 0x0" nor match on
         * the live path.
         *
         * ### AltGr aliasing
         *
         * On Windows, AltGr is reported as Ctrl+Alt, and AltGr is a *typing* modifier, not a chord modifier — e.g. on
         * the Italian layout AltGr+E types `€`/`é`. Reporting such a key-down as `Ctrl+Alt+<key>` would let a Ctrl+Alt
         * claim or binding steal the typed character. On the KEY_PRESSED the AltGraph modifier bit is NOT set (it only
         * appears on the following KEY_TYPED); what marks the key-down as AltGr typing is that it carries a printable
         * code point. We therefore drop the Ctrl and Alt flags when a Ctrl+Alt key-down carries a printable character,
         * so it resolves to a bare stroke and never matches a Ctrl+Alt claim/binding. A genuine Ctrl+Alt chord — or an
         * AltGr combination with no printable output, such as AltGr+G — carries no printable code point and is
         * unaffected. (The bridge's [toComposeKeyEvent] applies the same rule at the AWT boundary.)
         */
        public fun fromKeyDownOrNull(event: KeyEvent): JewelKeyStroke? {
            if (event.key.nativeKeyCode in modifierKeyCodes || event.key == Key.Unknown) {
                return null
            }
            val altGrTyping = event.isAltGrTyping()
            return JewelKeyStroke(
                key = event.key,
                ctrl = event.isCtrlPressed && !altGrTyping,
                shift = event.isShiftPressed,
                alt = event.isAltPressed && !altGrTyping,
                meta = event.isMetaPressed,
            )
        }

        /**
         * Whether this Compose key-down is a Windows AltGr *typing* event: Ctrl+Alt held while a printable character is
         * produced (the AltGraph bit is not set on the KEY_PRESSED, so the printable code point is the reliable
         * signal).
         */
        private fun KeyEvent.isAltGrTyping(): Boolean {
            // Ciacola vendoring: only Windows reports AltGr as Ctrl+Alt. Linux reports it as AltGraph, so a
            // Ctrl+Alt key-down there is a genuine chord even when it carries a printable character (Ctrl+Alt+1).
            if (!hostOs.isWindows) return false
            if (!isCtrlPressed || !isAltPressed) return false
            val codePoint = utf16CodePoint
            return codePoint != 0 &&
                codePoint != java.awt.event.KeyEvent.CHAR_UNDEFINED.code &&
                !Character.isISOControl(codePoint)
        }
    }
}

// Ciacola vendoring: punctuation keys print their symbol on every OS. `Key.toString()` reads AWT's key text, which is
// "Slash", "Open Bracket" or "Back Quote" until the AWT toolkit loads and "/", "[" or "`" afterwards, so the label
// depended on whether anything had touched the toolkit yet.
private val punctuationKeyLabels =
    mapOf(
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

// Ciacola vendoring: named keys use AWT's own English names on every host. Once the toolkit loads on macOS, AWT prints
// these as glyphs (⏎, ⎋, ␣, ↑), which leaked into the Windows/Linux notation rendered on a Mac.
private val namedKeyLabels =
    mapOf(
        Key.Enter to "Enter",
        Key.NumPadEnter to "Enter",
        Key.Escape to "Escape",
        Key.Spacebar to "Space",
        Key.Tab to "Tab",
        Key.Backspace to "Backspace",
        Key.Delete to "Delete",
        Key.Insert to "Insert",
        Key.DirectionUp to "Up",
        Key.DirectionDown to "Down",
        Key.DirectionLeft to "Left",
        Key.DirectionRight to "Right",
        Key.PageUp to "Page Up",
        Key.PageDown to "Page Down",
        Key.MoveHome to "Home",
        Key.MoveEnd to "End",
    )

/**
 * The label for [key] alone, without modifiers: a symbol for punctuation, a fixed English name for the named keys, and
 * the key name for letters, digits and function keys.
 */
internal fun shortcutKeyLabel(key: Key): String =
    punctuationKeyLabels[key] ?: namedKeyLabels[key] ?: key.toString().removePrefix("Key: ")

/** A one- or two-stroke shortcut, deliberately matching IJPL `KeyboardShortcut`'s arity. */
@ApiStatus.Experimental
@ExperimentalJewelApi
public data class JewelKeySequence(
    /** First (or sole) stroke in the sequence. */
    val first: JewelKeyStroke,
    /** Optional second stroke for a chord shortcut. */
    val second: JewelKeyStroke? = null,
) {
    /** Formats this sequence for user display using the host OS conventions. */
    public fun displayText(): String =
        if (second == null) first.displayText() else "${first.displayText()}, ${second.displayText()}"
}
