@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.skiko.hostOs

/** One way to trigger a shortcut, rendered in macOS or Linux/Windows notation. */
sealed interface ShortcutKeys {
    fun text(isMac: Boolean): String

    /**
     * A key stroke. [primary] is Cmd on macOS and Ctrl elsewhere, matching the handlers that accept
     * "the platform's primary modifier"; [ctrl] is a literal Control key on every OS.
     */
    data class Stroke(
        val key: Key,
        val primary: Boolean = false,
        val shift: Boolean = false,
        val alt: Boolean = false,
        val ctrl: Boolean = false,
    ) : ShortcutKeys {
        fun toJewelKeyStroke(isMac: Boolean): JewelKeyStroke =
            JewelKeyStroke(key = key, ctrl = ctrl || (primary && !isMac), meta = primary && isMac, shift = shift, alt = alt)

        override fun text(isMac: Boolean): String = shortcutNotation(toJewelKeyStroke(isMac), isMac)
    }

    /** The keys [action] is bound to in the default [StudioKeymap] for the OS. */
    data class Bound(val action: JewelAction) : ShortcutKeys {
        override fun text(isMac: Boolean): String =
            StudioKeymap(isMac).keymap.shortcutsFor(action.id).joinToString(" / ") { shortcutNotation(it, isMac) }
    }

    /** Keys that are not a single stroke, such as "Arrow keys" or "hold ⌃". */
    data class Label(val mac: String, val other: String = mac) : ShortcutKeys {
        override fun text(isMac: Boolean): String = if (isMac) mac else other
    }
}

/** A shortcut handled locally by a Studio surface rather than through [StudioKeymap]. */
data class ShortcutReferenceEntry(val context: String, val title: String, val keys: List<ShortcutKeys>)

/** One row of the shortcut reference: where it works, what it does, and its keys in one notation. */
data class ShortcutReferenceRow(val context: String, val title: String, val keys: List<String>)

/**
 * Renders [stroke] the way [JewelKeyStroke.displayText] renders it on macOS ([isMac]) or on Linux and
 * Windows, so the user guide can show both notations from any host.
 */
fun shortcutNotation(stroke: JewelKeyStroke, isMac: Boolean): String = stroke.displayText(isMac)

/** [shortcutNotation] for a one- or two-stroke keymap binding. */
fun shortcutNotation(sequence: JewelKeySequence, isMac: Boolean): String {
    val first = shortcutNotation(sequence.first, isMac)
    val second = sequence.second ?: return first
    return "$first, ${shortcutNotation(second, isMac)}"
}

/**
 * Keys of the timeline's bindings (`timelineTransportBindings`, the track filter's find chord),
 * shared by the shortcut reference and the transport bar's tooltips.
 */
object TimelineShortcuts {
    val PlayPause: Array<ShortcutKeys> = arrayOf(ShortcutKeys.Stroke(Key.Spacebar), ShortcutKeys.Stroke(Key.K))
    val PreviousBuildStep: ShortcutKeys = ShortcutKeys.Stroke(Key.J)
    val NextBuildStep: ShortcutKeys = ShortcutKeys.Stroke(Key.L)
    val ZoomIn: ShortcutKeys = ShortcutKeys.Stroke(Key.Equals)
    val ZoomOut: ShortcutKeys = ShortcutKeys.Stroke(Key.Minus)
    val Fit: ShortcutKeys = ShortcutKeys.Stroke(Key.Zero)
    val FindTrack: ShortcutKeys = ShortcutKeys.Stroke(Key.F, primary = true)

    /** Cancels a drag, leaves a loop, then clears the selection. */
    val Escape: ShortcutKeys = ShortcutKeys.Stroke(Key.Escape)
}

/**
 * Keys handled for stage-focused authoring (the [StudioActions.StageAuthoring] keymap actions and
 * `DocumentElementInspectorKeys`), shared by the shortcut reference, Animate inspector, and
 * Stage/Layers context menus.
 */
object StageEditingShortcuts {
    val Cut: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.X, primary = true)
    val Copy: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.C, primary = true)
    val Paste: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.V, primary = true)
    val Duplicate: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.D, primary = true)
    val Delete: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.Delete)
    val Backspace: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.Backspace)
    val BringForward: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.RightBracket, primary = true)
    val SendBackward: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.LeftBracket, primary = true)
    val EditText: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.Enter)
    val AddAnimation: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.A, primary = true, shift = true)
    val AddBuildStep: ShortcutKeys.Stroke = ShortcutKeys.Stroke(Key.B, primary = true, shift = true)
}

/**
 * Every Studio shortcut, for the Keyboard Shortcuts dialog and the user guide: the [StudioKeymap]
 * actions grouped by category, followed by [StudioShortcutReference.localEntries].
 */
object StudioShortcutReference {
    /** Keymap categories in display order; anything else follows alphabetically. */
    private val categoryOrder = listOf("File", "Edit", "Slide", "View", "Navigate", "Help")

    fun rows(isMac: Boolean = hostOs.isMacOS, keymap: StudioKeymap = StudioKeymap(isMac)): List<ShortcutReferenceRow> {
        // Declaration order within a category (the registry itself is unordered); bindings from the keymap.
        // The presenting keys are listed below with the stage and presenter keys they belong to.
        val declared = StudioKeymap.defaultDefinitions(isMac).map { it.action }.filterNot { it in StudioActions.ListedByHand }
        val actionRows = declared
            .map { it to keymap.keymap.shortcutsFor(it.id).let { all -> all.filterNot { sequence -> sequence.isNumPadTwinIn(all) } } }
            .filter { (_, sequences) -> sequences.isNotEmpty() }
            .sortedWith(
                compareBy(
                    { (action, _) -> categoryOrder.indexOf(action.category).let { index -> if (index < 0) Int.MAX_VALUE else index } },
                    { (action, _) -> action.category.orEmpty() },
                ),
            )
            .let { actions -> collapseDeckSwitching(actions, isMac) }
        val localRows = localEntries.map { entry ->
            ShortcutReferenceRow(entry.context, entry.title, entry.keys.map { it.text(isMac) })
        }
        return actionRows + localRows
    }

    /** Folds the nine "Switch to Deck N" actions into one row. */
    private fun collapseDeckSwitching(
        actions: List<Pair<JewelAction, List<JewelKeySequence>>>,
        isMac: Boolean,
    ): List<ShortcutReferenceRow> {
        val deckIds = StudioActions.SwitchToDeck.map { it.id }.toSet()
        val rows = mutableListOf<ShortcutReferenceRow>()
        var deckRowAdded = false
        for ((action, sequences) in actions) {
            if (action.id in deckIds) {
                if (deckRowAdded) continue
                deckRowAdded = true
                val first = shortcutNotation(actions.first { it.first.id == StudioActions.SwitchToDeck.first().id }.second.first(), isMac)
                val last = shortcutNotation(actions.first { it.first.id == StudioActions.SwitchToDeck.last().id }.second.first(), isMac)
                rows += ShortcutReferenceRow(action.category.orEmpty(), "Switch to deck 1–9", listOf("$first … $last"))
                continue
            }
            rows += ShortcutReferenceRow(
                context = action.category.orEmpty(),
                title = action.title.removeSuffix("…"),
                keys = sequences.map { shortcutNotation(it, isMac) },
            )
        }
        return rows
    }

    /**
     * Keys handled locally by a surface (stage, timeline, presenter, review…) rather than the keymap.
     * Each entry mirrors a real key handler; keep them in sync when a handler changes.
     */
    val localEntries: List<ShortcutReferenceEntry> = run {
        fun key(key: Key, primary: Boolean = false, shift: Boolean = false, alt: Boolean = false) =
            ShortcutKeys.Stroke(key, primary = primary, shift = shift, alt = alt)
        fun entry(context: String, title: String, vararg keys: ShortcutKeys) =
            ShortcutReferenceEntry(context, title, keys.toList())
        val next = arrayOf(key(Key.DirectionRight), key(Key.DirectionDown), key(Key.PageDown), key(Key.Enter))
        val previous = arrayOf(key(Key.DirectionLeft), key(Key.DirectionUp), key(Key.PageUp), key(Key.Backspace))
        val arrows = ShortcutKeys.Label("Arrow keys")
        listOf(
            // StudioActions.NextStep / Advance / Continue / GoBack (storyNavigationBindings) and StoryNavigation.
            entry("Slides", "Next build step or slide", *next),
            entry("Slides", "Previous build step or slide", *previous),
            entry("Slides", "Next build step or slide in Show and Present", key(Key.Spacebar)),
            entry("Slides", "Next / previous build step while the timeline is open", key(Key.PageDown), key(Key.PageUp)),
            // EaselOverview / EaselOverviewInternal.
            entry("Overview", "Close the overview", key(Key.Escape)),
            entry("Overview", "Move between slides and build steps", arrows),
            entry("Overview", "Go to the selected slide", key(Key.Enter)),
            entry("Overview", "Quick jump", key(Key.K, primary = true)),
            // StudioActions.StageAuthoring and Cancel on the Story window (studioStageBindings; Design tab, stage focused).
            entry("Stage editing", "Nudge the selection by 1", arrows),
            entry("Stage editing", "Nudge the selection by 10", ShortcutKeys.Label("⇧ Arrow, ⌥ Arrow", "Shift+Arrow, Alt+Arrow")),
            entry("Stage editing", "Nudge the selection by 25", ShortcutKeys.Label("⌥⇧ Arrow", "Alt+Shift+Arrow")),
            entry("Stage editing", "Select everything on the slide", key(Key.A, primary = true)),
            entry("Stage editing", "Cut the selected elements", StageEditingShortcuts.Cut),
            entry("Stage editing", "Copy the selected elements", StageEditingShortcuts.Copy),
            entry("Stage editing", "Paste elements", StageEditingShortcuts.Paste),
            entry("Stage editing", "Duplicate the selected elements", StageEditingShortcuts.Duplicate),
            entry("Stage editing", "Delete the selected elements", StageEditingShortcuts.Delete, StageEditingShortcuts.Backspace),
            entry("Stage editing", "Bring the selected elements forward", StageEditingShortcuts.BringForward),
            entry("Stage editing", "Send the selected elements backward", StageEditingShortcuts.SendBackward),
            entry("Stage editing", "Edit the selected text", StageEditingShortcuts.EditText),
            entry("Stage editing", "Add an animation to the selected element", StageEditingShortcuts.AddAnimation),
            entry("Stage editing", "Highlight the selected text, or the characters selected while editing it", ShortcutKeys.Bound(StudioActions.AddHighlight)),
            entry("Stage editing", "Underline the selected text, or the characters selected while editing it", ShortcutKeys.Bound(StudioActions.AddUnderline)),
            entry("Stage editing", "Cancel a drag, then clear the selection", key(Key.Escape)),
            // StudioActions.PlayPause: Edit-mode Space on the stage.
            entry("Stage editing", "Play or pause the timeline (Edit mode)", key(Key.Spacebar)),
            // DocumentInlineTextEditorPopover.
            entry("Inline text editor", "Save the edit", key(Key.Enter), key(Key.Enter, primary = true)),
            entry("Inline text editor", "New line", key(Key.Enter, shift = true)),
            entry("Inline text editor", "Cancel the edit", key(Key.Escape)),
            // DocumentKeyboardPolicy (interactive keyboard specimens).
            entry("Interactive specimens", "Give the keyboard to the focused specimen", key(Key.Enter)),
            entry("Interactive specimens", "Take the keyboard back", key(Key.Escape)),
            // StudioActions.TimelineNextTrack / TimelinePreviousTrack and TimelineCurveEditorUi.
            entry("Timeline", "Select the next / previous track", key(Key.DirectionDown), key(Key.DirectionUp)),
            // StudioActions.TimelineSelectAll and timelineRowMultiSelectClicks on the track rows.
            entry("Timeline", "Select every track on the slide", key(Key.A, primary = true)),
            entry("Timeline", "Add or remove a track from the selection", ShortcutKeys.Label("⌘-Click", "Ctrl+Click")),
            entry("Timeline", "Select a range of tracks", ShortcutKeys.Label("⇧-Click", "Shift+Click")),
            // StudioActions.Timeline* via timelineTransportBindings (timeline focus, docked, detached or in a loop sub-composition).
            entry("Timeline", "Play or pause", *TimelineShortcuts.PlayPause),
            entry("Timeline", "Previous / next build step", TimelineShortcuts.PreviousBuildStep, TimelineShortcuts.NextBuildStep),
            entry("Timeline", "Go to the start / end", ShortcutKeys.Label("↖ or ⌘←", "Home"), ShortcutKeys.Label("↘ or ⌘→", "End")),
            entry("Timeline", "Zoom in / out", TimelineShortcuts.ZoomIn, TimelineShortcuts.ZoomOut),
            entry("Timeline", "Fit the timeline to the view", TimelineShortcuts.Fit),
            entry("Timeline", "Delete the selected animation or build step", key(Key.Delete), key(Key.Backspace)),
            entry("Timeline", "Copy the inspected element's animations", key(Key.C, primary = true, shift = true)),
            entry("Timeline", "Paste animations onto the inspected element", key(Key.V, primary = true, shift = true)),
            entry("Timeline", "Cancel a drag, leave a loop, then clear the selection", TimelineShortcuts.Escape),
            entry("Timeline", "Move a curve handle (fine with Shift)", arrows),
            // Track filter (StudioActions.TimelineFindTrack and the filter's own Esc).
            entry("Timeline", "Find a track (focus the track filter)", TimelineShortcuts.FindTrack),
            entry("Timeline", "Clear the track filter and leave it", key(Key.Escape)),
            // InspectorPropertyControls / TimelineCompactControls numeric fields.
            entry("Number fields", "Step the value", key(Key.DirectionUp), key(Key.DirectionDown)),
            entry("Number fields", "Step by 10", key(Key.DirectionUp, shift = true), key(Key.DirectionDown, shift = true)),
            entry("Number fields", "Revert and leave the field", key(Key.Escape)),
            // StudioActions.Blackout / Whiteout / RestartClip / ToggleClipPause on the stage (show mode: no authoring tools open).
            entry("Show", "Blackout / whiteout curtain", key(Key.B), key(Key.Period), key(Key.W)),
            entry("Show", "Lift the curtain without moving on", ShortcutKeys.Label("Any other key")),
            // StudioActions.Cancel at the end of the Escape chain (after curtains and dialogs).
            entry("Show", "Return to Edit mode from Present", key(Key.Escape)),
            entry("Show", "Restart the slide's animated images", key(Key.R)),
            entry("Show", "Pause or resume the slide's animated images", key(Key.P)),
            entry("Show", "Jump to a slide", key(Key.G, primary = true)),
            // StudioActions presenter bindings on the dashboard and the speaker notes pane.
            entry("Presenter", "Start or pause the timer", key(Key.T)),
            entry("Presenter", "Reset the timer", key(Key.R)),
            entry("Presenter", "Restart the slide's animated images", key(Key.R, shift = true)),
            entry("Presenter", "Pause or resume the slide's animated images", key(Key.P)),
            entry("Presenter", "Blackout / whiteout curtain", key(Key.B), key(Key.Period), key(Key.W)),
            entry("Presenter", "Lift the curtain without moving on", ShortcutKeys.Label("Any other key")),
            // StudioActions.NextStep / PreviousStep on the dashboard: clickers send these.
            entry("Presenter", "Next / previous build step", key(Key.PageDown), key(Key.PageUp)),
            entry("Presenter", "Jump to a slide", key(Key.G, primary = true)),
            entry("Presenter", "Smaller / larger speaker notes", key(Key.Minus, primary = true), key(Key.Equals, primary = true)),
            entry("Presenter", "Edit the speaker notes", key(Key.N)),
            entry("Presenter", "Save / cancel the notes edit", key(Key.Enter, primary = true), key(Key.Escape)),
            // Studio review pinning, the review stage layer, review popups and the Review window menu.
            entry("Review", "Pin a comment at the selection", key(Key.C), key(Key.M, primary = true)),
            entry("Review", "Inspect while held", ShortcutKeys.Label("hold ⌃", "hold Ctrl")),
            entry("Review", "Pin a comment at a point", ShortcutKeys.Label("⌃-Click", "Ctrl+Click")),
            entry("Review", "Send the comment / queue it", key(Key.Enter, primary = true), key(Key.Enter, primary = true, shift = true)),
            entry("Review", "Show the review panel", key(Key.F4)),
        )
    }

    /** Rows whose context, title or key text contains [query] (case-insensitive); all rows when blank. */
    fun filter(rows: List<ShortcutReferenceRow>, query: String): List<ShortcutReferenceRow> {
        val q = query.trim()
        if (q.isEmpty()) return rows
        return rows.filter { row ->
            row.title.contains(q, ignoreCase = true) ||
                row.context.contains(q, ignoreCase = true) ||
                row.keys.any { it.contains(q, ignoreCase = true) }
        }
    }

    /**
     * The user guide's shortcut table: macOS notation first, the Linux/Windows form alongside, grouped by
     * context in the dialog's order.
     */
    fun markdownTable(): String {
        val mac = rows(isMac = true)
        val other = rows(isMac = false)
        require(mac.size == other.size)
        return buildString {
            appendLine("| Context | Action | macOS | Linux / Windows |")
            appendLine("|---|---|---|---|")
            for ((m, o) in mac.zip(other)) {
                append("| ").append(m.context)
                append(" | ").append(m.title.replace("|", "\\|"))
                append(" | ").append(m.keys.joinToString(" / ") { "`$it`" })
                append(" | ").append(o.keys.joinToString(" / ") { "`$it`" })
                appendLine(" |")
            }
        }
    }
}
