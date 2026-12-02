// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.foundation.shortcut

import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.nativeKeyLocation
import androidx.compose.ui.input.key.utf16CodePoint
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.GenerateDataFunctions
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.hostOs

/**
 * A host-neutral keyboard stroke based on Compose [Key] and modifier flags — deliberately not `javax.swing.KeyStroke`.
 */
@ApiStatus.Experimental
@ExperimentalJewelApi
@GenerateDataFunctions
public class JewelKeyStroke(
    /** Primary Compose key for this stroke. */
    public val key: Key,
    /** Whether Control must be held. */
    public val ctrl: Boolean = false,
    /** Whether Shift must be held. */
    public val shift: Boolean = false,
    /** Whether Alt or Option must be held. */
    public val alt: Boolean = false,
    /** Whether Meta or Command must be held. */
    public val meta: Boolean = false,
) {
    /** Returns `true` when [event] matches this key and all modifier flags. */
    public fun matches(event: KeyEvent): Boolean =
        event.key.canonicalShortcutKey() == key.canonicalShortcutKey() &&
            event.isCtrlPressed == ctrl &&
            event.isShiftPressed == shift &&
            event.isAltPressed == alt &&
            event.isMetaPressed == meta

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is JewelKeyStroke) return false
        return key.canonicalShortcutKey() == other.key.canonicalShortcutKey() &&
            ctrl == other.ctrl &&
            shift == other.shift &&
            alt == other.alt &&
            meta == other.meta
    }

    override fun hashCode(): Int {
        var result = key.canonicalShortcutKey().hashCode()
        result = 31 * result + ctrl.hashCode()
        result = 31 * result + shift.hashCode()
        result = 31 * result + alt.hashCode()
        result = 31 * result + meta.hashCode()
        return result
    }

    override fun toString(): String = "JewelKeyStroke(key=$key, ctrl=$ctrl, shift=$shift, alt=$alt, meta=$meta)"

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
                append(shortcutKeyLabel(key.canonicalShortcutKey()))
            }
        }

    /** macOS shows a handful of keys as glyphs; everything else keeps its plain key label. */
    private fun macKeyText(): String {
        val canonicalKey = key.canonicalShortcutKey()
        return when (canonicalKey) {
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
            else -> shortcutKeyLabel(canonicalKey)
        }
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
         * The stroke represented by a key-down event, or `null` when it must not participate in shortcut matching:
         * - Modifier-only key-downs (for example, Ctrl arriving ahead of a chord's second stroke).
         * - Unmappable key-downs (for example, macOS `fn`, which arrives as [Key.Unknown] / `VK_UNDEFINED`).
         * - AltGr / level-three typing key-downs: returning `null` prevents stroke-based claims, open menu scopes, and
         *   keymap bindings from matching either `Ctrl+Alt+<key>` or a bare `<key>` and stealing the typed character.
         *     - On Windows, both an explicit `isAltGraphDown` flag on the underlying AWT event and the `Ctrl+Alt` +
         *       printable-character heuristic (non-zero, non-`CHAR_UNDEFINED`, non-ISO-control) count as AltGr typing,
         *       because Windows JBR reports physical AltGr `KEY_PRESSED` as `Ctrl+Alt` + printable char without setting
         *       the AltGraph bit.
         *     - On Linux, only an explicit `isAltGraphDown` (`ISO_Level3_Shift`) on the underlying AWT event is treated
         *       as AltGr; plain `Ctrl+Alt` is preserved.
         *     - On macOS, Option and `Ctrl+Option` (even with a spurious AltGraph bit) are never treated as AltGr;
         *       original modifiers are preserved.
         *
         * Numpad keys that share a virtual key code with a main-keyboard key (such as [Key.NumPadEnter], numpad arrows,
         * Home/End, Page Up/Down, Insert, Delete) are normalized to standard key location so they match main-keyboard
         * bindings consistently with Swing `KeyStroke`.
         */
        public fun fromKeyDownOrNull(event: KeyEvent): JewelKeyStroke? = fromKeyDownOrNull(event, hostOs)

        internal fun fromKeyDownOrNull(event: KeyEvent, os: OS): JewelKeyStroke? {
            if (isModifierOrUnmappable(event) || isAltGrKeyDown(event, os)) {
                return null
            }
            return JewelKeyStroke(
                key = event.key.canonicalShortcutKey(),
                ctrl = event.isCtrlPressed,
                shift = event.isShiftPressed,
                alt = event.isAltPressed,
                meta = event.isMetaPressed,
            )
        }

        internal fun isModifierOrUnmappable(event: KeyEvent): Boolean =
            event.key.nativeKeyCode in modifierKeyCodes || event.key == Key.Unknown

        internal fun isAltGrKeyDown(event: KeyEvent, os: OS = hostOs): Boolean {
            if (isModifierOrUnmappable(event)) return false
            val awtEvent = event.awtEventOrNull
            return when (os) {
                OS.Linux -> awtEvent?.isAltGraphDown == true
                OS.Windows -> isWindowsAltGrKeyDown(event, awtEvent)
                else -> false
            }
        }

        private fun isWindowsAltGrKeyDown(event: KeyEvent, awtEvent: java.awt.event.KeyEvent?): Boolean {
            if (awtEvent?.isAltGraphDown == true) return true
            val ctrl = awtEvent?.isControlDown ?: event.isCtrlPressed
            val alt = awtEvent?.isAltDown ?: event.isAltPressed
            val codePoint = awtEvent?.keyChar?.code ?: event.utf16CodePoint
            return ctrl &&
                alt &&
                codePoint != 0 &&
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
@GenerateDataFunctions
public class JewelKeySequence(
    /** First (or sole) stroke in the sequence. */
    public val first: JewelKeyStroke,
    /** Optional second stroke for a chord shortcut. */
    public val second: JewelKeyStroke? = null,
) {
    /** Formats this sequence for user display using the host OS conventions. */
    public fun displayText(): String =
        if (second == null) first.displayText() else "${first.displayText()}, ${second.displayText()}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as JewelKeySequence

        if (first != other.first) return false
        if (second != other.second) return false

        return true
    }

    override fun hashCode(): Int {
        var result = first.hashCode()
        result = 31 * result + (second?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String = "JewelKeySequence(first=$first, second=$second)"
}

private val keyCodesSharedWithNumpad =
    setOf(
        java.awt.event.KeyEvent.VK_ENTER,
        java.awt.event.KeyEvent.VK_UP,
        java.awt.event.KeyEvent.VK_DOWN,
        java.awt.event.KeyEvent.VK_LEFT,
        java.awt.event.KeyEvent.VK_RIGHT,
        java.awt.event.KeyEvent.VK_HOME,
        java.awt.event.KeyEvent.VK_END,
        java.awt.event.KeyEvent.VK_PAGE_UP,
        java.awt.event.KeyEvent.VK_PAGE_DOWN,
        java.awt.event.KeyEvent.VK_INSERT,
        java.awt.event.KeyEvent.VK_DELETE,
        java.awt.event.KeyEvent.VK_COMMA,
        java.awt.event.KeyEvent.VK_EQUALS,
        java.awt.event.KeyEvent.VK_LEFT_PARENTHESIS,
        java.awt.event.KeyEvent.VK_RIGHT_PARENTHESIS,
    )

private val dedicatedNumpadKeyCodes =
    setOf(
        java.awt.event.KeyEvent.VK_NUMPAD0,
        java.awt.event.KeyEvent.VK_NUMPAD1,
        java.awt.event.KeyEvent.VK_NUMPAD2,
        java.awt.event.KeyEvent.VK_NUMPAD3,
        java.awt.event.KeyEvent.VK_NUMPAD4,
        java.awt.event.KeyEvent.VK_NUMPAD5,
        java.awt.event.KeyEvent.VK_NUMPAD6,
        java.awt.event.KeyEvent.VK_NUMPAD7,
        java.awt.event.KeyEvent.VK_NUMPAD8,
        java.awt.event.KeyEvent.VK_NUMPAD9,
        java.awt.event.KeyEvent.VK_DIVIDE,
        java.awt.event.KeyEvent.VK_MULTIPLY,
        java.awt.event.KeyEvent.VK_SUBTRACT,
        java.awt.event.KeyEvent.VK_ADD,
        java.awt.event.KeyEvent.VK_DECIMAL,
        java.awt.event.KeyEvent.VK_NUM_LOCK,
        java.awt.event.KeyEvent.VK_SEPARATOR,
        java.awt.event.KeyEvent.VK_KP_UP,
        java.awt.event.KeyEvent.VK_KP_DOWN,
        java.awt.event.KeyEvent.VK_KP_LEFT,
        java.awt.event.KeyEvent.VK_KP_RIGHT,
    )

/**
 * Canonicalizes numpad key locations so Compose [Key] equality agrees with Swing `KeyStroke` (which ignores key
 * location) across bindings, claims, key-down dispatch, key-up latch release, and Swing conversions:
 * - Keys whose AWT virtual key code is shared with the main keyboard (e.g. [Key.NumPadEnter], numpad arrows, Home/End,
 *   Page Up/Down, Insert, Delete) canonicalize to `KEY_LOCATION_STANDARD`.
 * - Dedicated numpad virtual key codes (`VK_NUMPAD0..9`, `VK_ADD`, `VK_SUBTRACT`, etc.) canonicalize to
 *   `KEY_LOCATION_NUMPAD` so Swing `KeyStroke` round-trips equal Compose `Key.NumPad*` constants while staying distinct
 *   from main-keyboard digits and operators.
 */
internal fun Key.canonicalShortcutKey(): Key {
    val code = nativeKeyCode
    return when {
        nativeKeyLocation == java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD && code in keyCodesSharedWithNumpad ->
            Key(code, java.awt.event.KeyEvent.KEY_LOCATION_STANDARD)
        nativeKeyLocation != java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD && code in dedicatedNumpadKeyCodes ->
            Key(code, java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD)
        else -> this
    }
}
