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

    /** Each key on its own, for a list that shows one key per entry. */
    fun texts(isMac: Boolean): List<String> = listOf(text(isMac))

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
        // Inside a row with other keys ("start / end"), one action's keys read as alternatives.
        override fun text(isMac: Boolean): String = texts(isMac).joinToString(" or ")

        override fun texts(isMac: Boolean): List<String> {
            val all = StudioKeymap(isMac).keymap.shortcutsFor(action.id)
            return all.filterNot { it.isNumPadTwinIn(all) }.map { shortcutNotation(it, isMac) }
        }
    }

    /** The first key of [action], as menus and tooltips show it, for a row where its other keys would only add noise. */
    data class Main(val action: JewelAction) : ShortcutKeys {
        override fun text(isMac: Boolean): String = StudioKeymap(isMac).shortcutText(action).orEmpty()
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
            // A row for one action lists each of its keys; a row for two actions ("start / end")
            // keeps each action's keys together, so the list still reads in the title's order.
            val keys = entry.keys.singleOrNull()?.texts(isMac) ?: entry.keys.map { it.text(isMac) }
            ShortcutReferenceRow(entry.context, entry.title, keys)
        }
        return (actionRows + localRows).map { row -> row.copy(keys = row.keys.map { readableKeyNames(it, isMac) }) }
    }

    /**
     * [keys] with the macOS glyphs for Home, End, Page Up and Page Down written as words, which are
     * easier to read in a list than `↖`, `↘`, `⇞` and `⇟`. Linux and Windows already use words.
     */
    fun readableKeyNames(keys: String, isMac: Boolean): String {
        if (!isMac) return keys
        return keys.replace("↖", "Home").replace("↘", "End").replace("⇞", "Page Up").replace("⇟", "Page Down")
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
            // EaselOverview / EaselOverviewInternal.
            entry("Overview", "Close the overview", ShortcutKeys.Bound(StudioActions.Cancel)),
            entry("Overview", "Move between slides and build steps", arrows),
            entry("Overview", "Go to the selected slide", key(Key.Enter)),
            entry("Overview", "Jump to Slide", ShortcutKeys.Bound(StudioActions.JumpToSlide)),
            entry("Overview", "Go to the next / previous match", key(Key.DirectionDown), key(Key.DirectionUp)),
            // The Overview's own cards (OverviewSelection, StudioSlideClipboard).
            entry("Overview", "Add or remove a slide from the selection", ShortcutKeys.Label("⌘-Click", "Ctrl+Click")),
            entry("Overview", "Select a range of slides", ShortcutKeys.Label("⇧-Click", "Shift+Click"), ShortcutKeys.Label("⇧ Arrow", "Shift+Arrow")),
            entry("Overview", "Select every slide", ShortcutKeys.Bound(StudioActions.SelectAllElements)),
            entry("Overview", "Cut the selected slides", ShortcutKeys.Bound(StudioActions.CutElements)),
            entry("Overview", "Copy the selected slides", ShortcutKeys.Bound(StudioActions.CopyElements)),
            entry("Overview", "Paste slides after the selected ones", ShortcutKeys.Bound(StudioActions.PasteElements)),
            // StudioActions.StageAuthoring and Cancel on the Story window (studioStageBindings; Design tab, stage focused).
            entry("Stage editing", "Nudge the selection by 1", arrows),
            entry("Stage editing", "Nudge the selection by 10", ShortcutKeys.Label("⇧ Arrow, ⌥ Arrow", "Shift+Arrow, Alt+Arrow")),
            entry("Stage editing", "Nudge the selection by 25", ShortcutKeys.Label("⌥⇧ Arrow", "Alt+Shift+Arrow")),
            entry("Stage editing", "Select everything on the slide", ShortcutKeys.Bound(StudioActions.SelectAllElements)),
            entry("Stage editing", "Cut the selected elements", ShortcutKeys.Bound(StudioActions.CutElements)),
            entry("Stage editing", "Copy the selected elements", ShortcutKeys.Bound(StudioActions.CopyElements)),
            entry("Stage editing", "Paste elements", ShortcutKeys.Bound(StudioActions.PasteElements)),
            entry("Stage editing", "Duplicate the selected elements", ShortcutKeys.Bound(StudioActions.DuplicateElements)),
            entry("Stage editing", "Delete the selected elements", ShortcutKeys.Bound(StudioActions.DeleteElements)),
            entry("Stage editing", "Delete the selected motion path point", ShortcutKeys.Bound(StudioActions.DeletePathPoint)),
            entry("Stage editing", "Bring the selected elements forward", ShortcutKeys.Bound(StudioActions.BringElementsForward)),
            entry("Stage editing", "Send the selected elements backward", ShortcutKeys.Bound(StudioActions.SendElementsBackward)),
            entry("Stage editing", "Bring the selected elements to front", ShortcutKeys.Bound(StudioActions.BringElementsToFront)),
            entry("Stage editing", "Send the selected elements to back", ShortcutKeys.Bound(StudioActions.SendElementsToBack)),
            entry("Stage editing", "Edit the selected text", ShortcutKeys.Bound(StudioActions.EditText)),
            entry("Stage editing", "Add an animation to the selected element", ShortcutKeys.Bound(StudioActions.AddAnimation)),
            entry("Stage editing", "Highlight the selected text, or the characters selected while editing it", ShortcutKeys.Bound(StudioActions.AddHighlight)),
            entry("Stage editing", "Underline the selected text, or the characters selected while editing it", ShortcutKeys.Bound(StudioActions.AddUnderline)),
            // StageSelectionHandlesOverlay: read during the drag.
            entry("Stage editing", "Keep the proportions while you drag a corner handle", ShortcutKeys.Label("⇧-Drag", "Shift+Drag")),
            // StudioEscapeChain: close the newest panel or sheet, cancel a drag, then clear the whole selection.
            entry(
                "Stage editing",
                "Close the focused sheet or dock, cancel a drag, then clear the whole selection",
                ShortcutKeys.Bound(StudioActions.Cancel),
            ),
            // StudioActions.PlayPause / TimelinePlayPause: Edit mode, with the tracks open or collapsed.
            entry(
                "Stage editing",
                "Play or pause the timeline (Edit mode)",
                ShortcutKeys.Bound(StudioActions.PlayPause),
                ShortcutKeys.Bound(StudioActions.TimelinePlayPause),
            ),
            // multiLineTextFieldTabKeys: Speaker Notes, the Ask Agent composer and the text field.
            entry("Text fields", "Move to the next / previous control", key(Key.Tab), key(Key.Tab, shift = true)),
            entry("Speaker notes", "Save and go back to the stage", ShortcutKeys.Bound(StudioActions.Cancel)),
            // DocumentStageInPlaceTextEditor: editing text in place on the stage.
            entry(
                "Text on the stage",
                "Leave editing and keep the change",
                ShortcutKeys.Bound(StudioActions.Cancel),
                ShortcutKeys.Bound(StudioActions.SaveEdit),
            ),
            entry("Text on the stage", "New line", key(Key.Enter)),
            entry("Text on the stage", "Paste text", ShortcutKeys.Bound(StudioActions.PasteText)),
            entry("Text on the stage", "Bold the selected characters, or the next text you type", ShortcutKeys.Bound(StudioActions.ToggleBold)),
            entry("Text on the stage", "Make the selected characters italic, or the next text you type", ShortcutKeys.Bound(StudioActions.ToggleItalic)),
            entry("Text on the stage", "Underline the selected characters, or the next text you type", ShortcutKeys.Bound(StudioActions.ToggleTextUnderline)),
            entry("Text on the stage", "Move the keyboard to the text toolbar, and back with Esc", ShortcutKeys.Bound(StudioActions.FocusTextToolbar)),
            entry("Text on the stage", "Undo or redo inside the edit", ShortcutKeys.Bound(StudioActions.Undo), ShortcutKeys.Bound(StudioActions.Redo)),
            // DocumentKeyboardPolicy (interactive keyboard specimens).
            entry("Interactive specimens", "Give the keyboard to the focused specimen", key(Key.Enter)),
            entry("Interactive specimens", "Take the keyboard back", ShortcutKeys.Bound(StudioActions.Cancel)),
            // DocumentLayersTree: one Tab stop, arrow keys inside (rovingFocusGroup).
            entry("Layers", "Move between layers", key(Key.DirectionUp), key(Key.DirectionDown)),
            entry("Layers", "Go to the first / last layer", key(Key.MoveHome), key(Key.MoveEnd)),
            entry("Layers", "Expand a group, then go to its first layer", key(Key.DirectionRight)),
            entry("Layers", "Collapse a group, then go to the parent group", key(Key.DirectionLeft)),
            entry("Layers", "Select the layer", key(Key.Enter), key(Key.Spacebar)),
            entry("Layers", "Add the layer to the selection", key(Key.Enter, shift = true), key(Key.Spacebar, shift = true)),
            entry("Layers", "Select a range of layers", key(Key.DirectionUp, shift = true), key(Key.DirectionDown, shift = true)),
            entry("Layers", "Rename the layer", ShortcutKeys.Bound(StudioActions.RenameLayer)),
            entry("Layers", "Find a layer by name", ShortcutKeys.Label("Type")),
            entry("Layers", "Go to the next / previous match", key(Key.DirectionDown), key(Key.DirectionUp)),
            entry("Layers", "Clear the search", key(Key.Escape)),
            entry("Layers", "Open the layer's menu", ShortcutKeys.Bound(StudioActions.ShowContextMenu)),
            // PreviewBrowserPopup: the effect, transition and other pickers with previews.
            entry("Pickers", "Open the picker", key(Key.Enter), key(Key.Spacebar)),
            entry("Pickers", "Search the choices", ShortcutKeys.Label("Type")),
            entry("Pickers", "Move between choices", key(Key.DirectionUp), key(Key.DirectionDown)),
            entry("Pickers", "Pick the highlighted choice", key(Key.Enter)),
            entry("Pickers", "Clear the search, then close without picking", key(Key.Escape)),
            // StudioActions.PlayheadPreviousStep / PlayheadNextStep (playheadKeyBindings, Edit mode).
            entry(
                "Timeline",
                "Move the playhead one build step back / forward",
                ShortcutKeys.Bound(StudioActions.PlayheadPreviousStep),
                ShortcutKeys.Bound(StudioActions.PlayheadNextStep),
            ),
            // StudioActions.TimelineNextTrack / TimelinePreviousTrack and TimelineCurveEditorUi.
            entry("Timeline", "Select the next / previous track", ShortcutKeys.Bound(StudioActions.TimelineNextTrack), ShortcutKeys.Bound(StudioActions.TimelinePreviousTrack)),
            // StudioActions.TimelineSelectAll and timelineRowMultiSelectClicks on the track rows.
            entry("Timeline", "Select every track on the slide", ShortcutKeys.Bound(StudioActions.TimelineSelectAll)),
            entry("Timeline", "Add or remove a track from the selection", ShortcutKeys.Label("⌘-Click", "Ctrl+Click")),
            entry("Timeline", "Select a range of tracks", ShortcutKeys.Label("⇧-Click", "Shift+Click")),
            // StudioActions.Timeline* via timelineTransportBindings (timeline focus, docked, detached or in a loop sub-composition).
            entry(
                "Timeline",
                "Play or pause",
                ShortcutKeys.Bound(StudioActions.PlayPause),
                ShortcutKeys.Bound(StudioActions.TimelinePlayPause),
            ),
            entry("Timeline", "Previous / next build step", ShortcutKeys.Bound(StudioActions.TimelinePreviousStep), ShortcutKeys.Bound(StudioActions.TimelineNextStep)),
            entry(
                "Timeline",
                "Go to the start / end",
                ShortcutKeys.Bound(StudioActions.TimelineGoToStart),
                ShortcutKeys.Bound(StudioActions.TimelineGoToEnd),
            ),
            entry("Timeline", "Zoom in / out", ShortcutKeys.Main(StudioActions.TimelineZoomIn), ShortcutKeys.Main(StudioActions.TimelineZoomOut)),
            entry("Timeline", "Fit the timeline to the view", ShortcutKeys.Bound(StudioActions.TimelineFit)),
            entry("Timeline", "Delete the selected animation or build step", ShortcutKeys.Bound(StudioActions.TimelineDelete)),
            entry("Timeline", "Copy the inspected element's animations", ShortcutKeys.Bound(StudioActions.TimelineCopyBuilds)),
            entry("Timeline", "Paste animations onto the inspected element", ShortcutKeys.Bound(StudioActions.TimelinePasteBuilds)),
            entry("Timeline", "Cancel a drag, leave a loop, then clear the selection", ShortcutKeys.Bound(StudioActions.Cancel)),
            entry("Timeline", "Move a curve handle (fine with Shift)", arrows),
            // Track filter (StudioActions.TimelineFindTrack and the filter's own Esc).
            entry("Timeline", "Find a track (focus the track filter)", ShortcutKeys.Bound(StudioActions.TimelineFindTrack)),
            entry("Timeline", "Clear the track filter and leave it", ShortcutKeys.Bound(StudioActions.Cancel)),
            // InspectorPropertyControls / TimelineCompactControls numeric fields.
            // InspectorNumberField: Shift multiplies the step by 10, Alt / Option divides it by 10 (scrubMultiplier).
            entry("Number fields", "Step the value", key(Key.DirectionUp), key(Key.DirectionDown)),
            entry("Number fields", "Step × 10", key(Key.DirectionUp, shift = true), key(Key.DirectionDown, shift = true)),
            entry("Number fields", "Fine step (step ÷ 10)", key(Key.DirectionUp, alt = true), key(Key.DirectionDown, alt = true)),
            entry("Number fields", "Revert and leave the field", ShortcutKeys.Bound(StudioActions.Cancel)),
            // StudioActions.Blackout / Whiteout / RestartClip / ToggleClipPause on the stage (show mode: no authoring tools open).
            entry("Show", "Blackout / whiteout curtain", ShortcutKeys.Bound(StudioActions.Blackout), ShortcutKeys.Bound(StudioActions.Whiteout)),
            entry("Show", "Lift the curtain without moving on", ShortcutKeys.Label("Any other key")),
            // StudioActions.Cancel at the end of the Escape chain (after curtains and dialogs).
            entry("Show", "Return to Edit mode from Present or Review", ShortcutKeys.Bound(StudioActions.Cancel)),
            entry("Show", "Restart the slide's animated images", ShortcutKeys.Bound(StudioActions.RestartClip)),
            entry("Show", "Pause or resume the slide's animated images", ShortcutKeys.Bound(StudioActions.ToggleClipPause)),
            // StudioActions presenter bindings on the dashboard and the speaker notes pane.
            entry("Presenter", "Start or pause the timer", ShortcutKeys.Bound(StudioActions.PresenterTimerToggle)),
            entry("Presenter", "Reset the timer", ShortcutKeys.Bound(StudioActions.PresenterTimerReset)),
            entry("Presenter", "Restart the slide's animated images", ShortcutKeys.Bound(StudioActions.PresenterRestartClip)),
            entry("Presenter", "Pause or resume the slide's animated images", ShortcutKeys.Bound(StudioActions.ToggleClipPause)),
            entry("Presenter", "Blackout / whiteout curtain", ShortcutKeys.Bound(StudioActions.Blackout), ShortcutKeys.Bound(StudioActions.Whiteout)),
            entry("Presenter", "Lift the curtain without moving on", ShortcutKeys.Label("Any other key")),
            // StudioActions.NextStep / PreviousStep on the dashboard: clickers send these.
            entry("Presenter", "Next / previous build step", ShortcutKeys.Bound(StudioActions.NextStep), ShortcutKeys.Bound(StudioActions.PreviousStep)),
            entry("Presenter", "Smaller / larger speaker notes", ShortcutKeys.Main(StudioActions.NotesFontSmaller), ShortcutKeys.Main(StudioActions.NotesFontLarger)),
            entry("Presenter", "Edit the speaker notes", ShortcutKeys.Bound(StudioActions.EditNotes)),
            entry("Presenter", "Save / cancel the notes edit", ShortcutKeys.Bound(StudioActions.SaveEdit), ShortcutKeys.Bound(StudioActions.Cancel)),
            // Studio review pinning, the review stage layer, review popups and the Review window menu.
            entry("Review", "Pin a comment at the selection", ShortcutKeys.Bound(StudioActions.PinReviewComment)),
            entry("Review", "Inspect while held", ShortcutKeys.Label("hold ⌃", "hold Ctrl")),
            entry("Review", "Pin a comment at a point", ShortcutKeys.Label("⌃-Click", "Ctrl+Click")),
            entry("Review", "Send the comment / queue it", ShortcutKeys.Bound(StudioActions.SaveEdit), ShortcutKeys.Bound(StudioActions.ReviewQueueComment)),
            // ReviewSidecarPanel's comments list: one Tab stop, arrow keys inside (rovingFocusGroup).
            entry("Review comments", "Move between comments", key(Key.DirectionUp), key(Key.DirectionDown)),
            entry("Review comments", "Go to the first / last comment", key(Key.MoveHome), key(Key.MoveEnd)),
            entry("Review comments", "Go to the comment's slide", key(Key.Enter), key(Key.Spacebar)),
            entry("Review comments", "Find a comment by its text", ShortcutKeys.Label("Type")),
            entry("Review comments", "Clear the search", key(Key.Escape)),
            entry("Review comments", "Open the comment's menu", ShortcutKeys.Bound(StudioActions.ShowContextMenu)),
        )
    }

    /** Rows whose context, title and key text contain every word of [query], in any order (case-insensitive); all rows when blank. */
    fun filter(rows: List<ShortcutReferenceRow>, query: String): List<ShortcutReferenceRow> {
        val words = query.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return rows.filter { row ->
            val texts = listOf(row.context, row.title) + row.keys
            words.all { word -> texts.any { it.contains(word, ignoreCase = true) } }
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
