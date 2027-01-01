@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import dev.bnorm.storyboard.easel.toNumPadKey
import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.event.KeyEvent
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.DefaultJewelActionRegistry
import org.jetbrains.jewel.foundation.shortcut.InMemoryJewelKeymap
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelActionDefinition
import org.jetbrains.jewel.foundation.shortcut.JewelActionId
import org.jetbrains.jewel.foundation.shortcut.JewelActionKind
import org.jetbrains.jewel.foundation.shortcut.JewelActionRegistry
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.JewelKeymap
import org.jetbrains.skiko.hostOs
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Every Studio command that has a menu entry or a default keyboard binding, declared once.
 *
 * Titles are the menu labels; strokes live in [StudioKeymap] so menus, window key handlers, and
 * (later) tooltips and the shortcut cheat sheet all read the same bindings.
 */
object StudioActions {
    private const val PREFIX = "dev.sebastiano.ciacola.studio"

    private fun command(id: String, title: String, category: String) =
        JewelAction(JewelActionId("$PREFIX.$id"), title, category)

    private fun toggle(id: String, title: String, category: String) =
        JewelAction(JewelActionId("$PREFIX.$id"), title, category, kind = JewelActionKind.Toggle)

    /** Asks for a name and a place, and creates a deck file there. */
    val NewDeck: JewelAction = command("file.new", "New Deck…", "File")
    val OpenDeck: JewelAction = command("file.open", "Open…", "File")

    /** Empties File ▸ Open Recent. The deck files stay where they are. */
    val ClearRecentDecks: JewelAction = command("file.clearRecent", "Clear Recent Decks", "File")

    /** Saves the open deck and goes back to the welcome window. */
    val CloseDeck: JewelAction = command("file.close", "Close Deck", "File")

    /** Saves the open deck and closes the app. macOS has Quit in the menu of the app. */
    val Exit: JewelAction = command("file.exit", "Exit", "File")

    /** Lists the recovery copies of the open deck. */
    val OpenRecoveryCopy: JewelAction = command("file.openRecoveryCopy", "Open Recovery Copy…", "File")
    val ExportPdf: JewelAction = command("file.exportPdf", "Export PDF…", "File")
    val ExportVideo: JewelAction = command("file.exportVideo", "Export Video (MP4)…", "File")

    /** Saves the slide on stage, at its current build step, as a PNG or JPEG image. */
    val ExportSlideImage: JewelAction = command("file.exportSlideImage", "Export Current Slide as Image…", "File")

    val Undo: JewelAction = command("edit.undo", "Undo", "Edit")
    val Redo: JewelAction = command("edit.redo", "Redo", "Edit")
    val AddBuildStep: JewelAction = command("edit.addBuildStep", "Add Build Step", "Edit")

    /**
     * Selects the transition from the slide on stage to the next slide and opens its Type picker in
     * the Animate inspector (`⇧⌘T` / `Ctrl+Shift+T`, Edit ▸ Add Transition…).
     */
    val AddTransition: JewelAction = command("edit.addTransition", "Add Transition…", "Edit")

    /**
     * Opens the request composer aimed at the selected element (or the slide when nothing is
     * selected), so the author can ask their coding agent to change it. The same composer as Review
     * mode's comments; it adds a way in, not another way to send.
     */
    val AskAgent: JewelAction = command("edit.askAgent", "Ask Agent…", "Edit")

    val EditMode: JewelAction = command("view.mode.edit", "Edit Mode", "View")
    val ReviewMode: JewelAction = command("view.mode.review", "Review Mode", "View")
    val PresentMode: JewelAction = command("view.mode.present", "Present Mode", "View")
    val Timeline: JewelAction = toggle("view.timeline", "Timeline Tracks", "View")
    val DetachedTimeline: JewelAction = toggle("view.timeline.detached", "Detached Timeline", "View")
    val Inspector: JewelAction = toggle("view.inspector", "Inspector", "View")
    val DeckTheme: JewelAction = toggle("view.theme", "Deck Theme", "View")
    val Issues: JewelAction = toggle("view.issues", "Issues", "View")

    /** Shows or hides the Review panel window (View ▸ Review Panel, and the window key handlers). */
    val ReviewPanel: JewelAction = toggle("view.reviewPanel", "Review Panel", "Review")
    val PresenterView: JewelAction = toggle("view.presenter", "Presenter View", "View")
    /**
     * Switches to Review mode, or from Review mode back to Edit (`F3`). View ▸ Review Mode only
     * switches to Review. The Inspect toggle on the stage, which decides whether a click starts a
     * comment, is a different control and has no key.
     */
    val SwitchReviewEdit: JewelAction = command("view.switchReviewEdit", "Switch Between Review and Edit", "View")
    val ReducedMotion: JewelAction = toggle("view.reducedMotion", "Reduced Motion", "View")
    val PauseAmbientLoops: JewelAction = toggle("view.pauseLoops", "Pause Ambient Loops", "View")
    val Fullscreen: JewelAction = toggle("view.fullscreen", "Fullscreen", "View")
    val Overview: JewelAction = toggle("view.overview", "Overview", "View")

    /** Opens the "Slide # or title" field (`⌘G` or `⌘K` / `Ctrl+G` or `Ctrl+K`). */
    val JumpToSlide: JewelAction = command("navigate.jumpToSlide", "Jump to Slide…", "Navigate")

    /**
     * Goes to the start of the next or previous slide in Edit mode (`⌘↓` / `⌘↑`, `Ctrl+Down` /
     * `Ctrl+Up`), not one build step. Off while presenting and while a text field has focus.
     */
    val NextSlide: JewelAction = command("navigate.nextSlide", "Next Slide", "Navigate")
    val PreviousSlide: JewelAction = command("navigate.previousSlide", "Previous Slide", "Navigate")

    // Slide operations on the presented slide, in Edit mode. The Overview, the timeline's slide band
    // and the stage's right-click menu offer the same operations for the slide under the pointer.

    val InsertSlide: JewelAction = command("slide.insert", "Insert Slide", "Slide")
    val DuplicateSlide: JewelAction = command("slide.duplicate", "Duplicate Slide", "Slide")
    val DeleteSlide: JewelAction = command("slide.delete", "Delete Slide", "Slide")
    val MoveSlideUp: JewelAction = command("slide.moveUp", "Move Slide Up", "Slide")
    val MoveSlideDown: JewelAction = command("slide.moveDown", "Move Slide Down", "Slide")

    /** Skips the presented slide; the right-click menus unskip the skipped slides that follow a slide. */
    val SkipSlide: JewelAction = command("slide.skip", "Skip Slide", "Slide")

    /** Focuses the Title field of the Design inspector's Slide section. */
    val RenameSlide: JewelAction = command("slide.rename", "Rename Slide…", "Slide")

    // The slide clipboard. These have no keys of their own: cut, copy and paste on the stage are for
    // elements. In the Overview, the keys of CutElements, CopyElements and PasteElements run them.
    val CutSlide: JewelAction = command("slide.cut", "Cut Slide", "Slide")
    val CopySlide: JewelAction = command("slide.copy", "Copy Slide", "Slide")
    val PasteSlide: JewelAction = command("slide.paste", "Paste Slide", "Slide")

    /** The slide operations, in menu order. */
    val SlideOperations: List<JewelAction> = listOf(
        InsertSlide, DuplicateSlide, RenameSlide, CutSlide, CopySlide, PasteSlide, SkipSlide, MoveSlideUp, MoveSlideDown, DeleteSlide,
    )

    val KeyboardShortcuts: JewelAction = command("help.keyboardShortcuts", "Keyboard Shortcuts…", "Help")

    /** Shows the app log, `ciacola.log`, in Finder or the file manager. */
    val ShowLogFile: JewelAction = command("help.showLogFile", "Show Log File", "Help")

    /** `Switch to deck N` for the first nine decks, in deck-switcher order. */
    val SwitchToDeck: List<JewelAction> =
        (1..9).map { index -> command("navigate.deck.$index", "Switch to Deck $index", "Navigate") }

    /** Edit, Review and Present mode actions, in App Bar order. */
    val Modes: List<JewelAction> = listOf(EditMode, ReviewMode, PresentMode)

    // Presenting: what a clicker and the keyboard do while a talk runs. Each window binds the ones it
    // serves (the stage in the Story window, the dashboard in the Presenter window).

    /**
     * Starts or stops presenting, the way presentation clickers ask for it: `F5` / `Shift+F5`, or
     * `⌘⏎` / `Ctrl+Enter` when a Logitech Spotlight's Next button is held (Logitech's "Start
     * Presentation" uses PowerPoint's shortcut for apps it does not know). Unlike [PresentMode], it
     * toggles. An editor that saves with `⌘⏎` binds [SaveEdit], which wins while it has focus.
     */
    val ClickerStart: JewelAction = command("present.clickerStart", "Start or Stop Presenting (Clicker)", "Present")

    /**
     * Saves or commits a multi-line edit with `⌘⏎` / `Ctrl+Enter` (plain Enter is a new line). Bound
     * by each editor that has it, so it takes the keys from [ClickerStart] while that editor has focus.
     */
    val SaveEdit: JewelAction = command("edit.saveEdit", "Save the Edit", "Edit")

    /**
     * Types a tab character into a focused multi-line text field (`⌥Tab`, `Ctrl+Tab` on Linux and
     * Windows, where the system keeps `Alt+Tab`). Plain `Tab` moves focus out of the field.
     */
    val InsertTabCharacter: JewelAction = command("edit.insertTab", "Insert a Tab Character", "Edit")

    /** One build step forward: `Page Down`, what clickers send. Also works while Studio panels are open. */
    val NextStep: JewelAction = command("present.nextStep", "Next Build Step", "Present")

    /** One build step back: `Page Up`, what clickers send. Also works while Studio panels are open. */
    val PreviousStep: JewelAction = command("present.previousStep", "Previous Build Step", "Present")

    /** One build step forward with the arrow keys. */
    val Advance: JewelAction = command("present.advance", "Advance", "Present")

    /** One build step forward with `Space` or `Enter`, which a focused button keeps for itself. */
    val Continue: JewelAction = command("present.continue", "Continue", "Present")

    /** One build step back with the arrow keys or `Backspace`. */
    val GoBack: JewelAction = command("present.back", "Go Back", "Present")

    val Blackout: JewelAction = toggle("present.blackout", "Blackout Screen", "Present")
    val Whiteout: JewelAction = toggle("present.whiteout", "Whiteout Screen", "Present")

    /** Restarts the slide's animated images on the stage (`R`). */
    val RestartClip: JewelAction = command("present.clip.restart", "Restart Animated Images", "Present")

    /** Pauses or resumes the slide's animated images (`P`). */
    val ToggleClipPause: JewelAction = command("present.clip.pause", "Pause or Resume Animated Images", "Present")

    /** Restarts the slide's animated images from the Presenter window (`Shift+R`; `R` resets its timer). */
    val PresenterRestartClip: JewelAction =
        command("presenter.clip.restart", "Restart Animated Images (Presenter)", "Presenter")
    val PresenterTimerToggle: JewelAction = command("presenter.timer.toggle", "Start or Pause the Timer", "Presenter")
    val PresenterTimerReset: JewelAction = command("presenter.timer.reset", "Reset the Timer", "Presenter")
    val NotesFontSmaller: JewelAction = command("presenter.notes.smaller", "Smaller Speaker Notes", "Presenter")
    val NotesFontLarger: JewelAction = command("presenter.notes.larger", "Larger Speaker Notes", "Presenter")
    val EditNotes: JewelAction = command("presenter.notes.edit", "Edit the Speaker Notes", "Presenter")

    // Timeline: what the keys do while the timeline panel has focus (docked, detached, or inside a loop
    // sub-composition). Each is bound by the timeline surface it belongs to, so the nearest binding wins
    // over the stage's presenting keys that share a stroke (Space, the arrows, Backspace).

    /**
     * Plays or pauses the timeline (`K`), whatever in the timeline has focus. `Space` is [PlayPause],
     * which a focused button, checkbox or menu in the timeline keeps for itself.
     */
    val TimelinePlayPause: JewelAction = command("timeline.playPause", "Play or Pause the Timeline", "Timeline")


    /** Moves the playhead to the previous build step (`J`). */
    val TimelinePreviousStep: JewelAction = command("timeline.previousStep", "Previous Build Step (Timeline)", "Timeline")

    /** Moves the playhead to the next build step (`L`). */
    val TimelineNextStep: JewelAction = command("timeline.nextStep", "Next Build Step (Timeline)", "Timeline")

    /**
     * Moves the playhead one build step back (`←`) wherever [PlayheadKeyScope] lets the playhead keys
     * work: the stage, the timeline, the App Bar, or nothing in particular.
     */
    val PlayheadPreviousStep: JewelAction =
        command("playhead.previousStep", "Move the Playhead to the Previous Build Step", "Timeline")

    /** Moves the playhead one build step forward (`→`), like [PlayheadPreviousStep]. */
    val PlayheadNextStep: JewelAction = command("playhead.nextStep", "Move the Playhead to the Next Build Step", "Timeline")

    /** Moves the playhead to the start (`Home`). */
    val TimelineGoToStart: JewelAction = command("timeline.start", "Go to the Start of the Timeline", "Timeline")

    /** Moves the playhead to the end (`End`). */
    val TimelineGoToEnd: JewelAction = command("timeline.end", "Go to the End of the Timeline", "Timeline")

    /** Zooms the timeline in (`=`, `+`). */
    val TimelineZoomIn: JewelAction = command("timeline.zoomIn", "Zoom the Timeline In", "Timeline")

    /** Zooms the timeline out (`-`). */
    val TimelineZoomOut: JewelAction = command("timeline.zoomOut", "Zoom the Timeline Out", "Timeline")

    /** Fits the timeline to the view (`0`). */
    val TimelineFit: JewelAction = command("timeline.fit", "Fit the Timeline to the View", "Timeline")

    /** Deletes the selected build or build step (`Delete`, `Backspace`). */
    val TimelineDelete: JewelAction = command("timeline.delete", "Delete the Selected Animation or Build Step", "Timeline")

    /** Selects the next track (`↓`). */
    val TimelineNextTrack: JewelAction = command("timeline.nextTrack", "Select the Next Track", "Timeline")

    /** Selects the previous track (`↑`). */
    val TimelinePreviousTrack: JewelAction = command("timeline.previousTrack", "Select the Previous Track", "Timeline")

    /**
     * Selects every track of the presented slide (`⌘A` / `Ctrl+A`). It shares the stroke with
     * [SelectAllElements]: the focused timeline panel's binding is the nearer one, so it wins there.
     */
    val TimelineSelectAll: JewelAction = command("timeline.selectAll", "Select Every Track on the Slide", "Timeline")

    /** Focuses the track filter (`⌘F` / `Ctrl+F`). */
    val TimelineFindTrack: JewelAction = command("timeline.findTrack", "Find a Track", "Timeline")

    /** Copies the inspected element's animations (`⇧⌘C` / `Ctrl+Shift+C`). */
    val TimelineCopyBuilds: JewelAction = command("timeline.copyBuilds", "Copy the Inspected Element's Animations", "Timeline")

    /** Pastes animations onto the inspected element (`⇧⌘V` / `Ctrl+Shift+V`). */
    val TimelinePasteBuilds: JewelAction =
        command("timeline.pasteBuilds", "Paste Animations onto the Inspected Element", "Timeline")

    /**
     * Queues the review comment being written instead of sending it (`⇧⌘⏎` / `Ctrl+Shift+Enter`); [SaveEdit]
     * sends it.
     */
    val ReviewQueueComment: JewelAction = command("review.queueComment", "Queue the Comment", "Review")

    // Resize Panel keys (#200). Studio splitters never take focus, as in IntelliJ, whose splitters are
    // not focusable. These keys are IntelliJ's Resize Tool Window keys: each one moves a splitter of the
    // panel that has focus (the inspector, the timeline dock or the Issues dock).

    /** Moves the left / right splitter of the focused panel left (`⌃⌥←` / `Ctrl+Alt+Shift+←`). */
    val ResizePanelLeft: JewelAction = command("panel.resizeLeft", "Resize Panel Left", "Panels")

    /** Moves the left / right splitter of the focused panel right (`⌃⌥→` / `Ctrl+Alt+Shift+→`). */
    val ResizePanelRight: JewelAction = command("panel.resizeRight", "Resize Panel Right", "Panels")

    /** Moves the top / bottom splitter of the focused panel up (`⌃⌥↑` / `Ctrl+Alt+Shift+↑`). */
    val ResizePanelUp: JewelAction = command("panel.resizeUp", "Resize Panel Up", "Panels")

    /** Moves the top / bottom splitter of the focused panel down (`⌃⌥↓` / `Ctrl+Alt+Shift+↓`). */
    val ResizePanelDown: JewelAction = command("panel.resizeDown", "Resize Panel Down", "Panels")

    /** Makes the focused panel as small as its splitter allows (`⌃⌥Home` / `Ctrl+Alt+Shift+Home`). */
    val ResizePanelToMinimum: JewelAction = command("panel.resizeToMinimum", "Make Panel Smallest", "Panels")

    /** Makes the focused panel as large as its splitter allows (`⌃⌥End` / `Ctrl+Alt+Shift+End`). */
    val ResizePanelToMaximum: JewelAction = command("panel.resizeToMaximum", "Make Panel Largest", "Panels")

    /** The timeline keys, listed by hand in the shortcut sheet with the rest of the timeline's keys. */
    val TimelineKeys: List<JewelAction> = listOf(
        TimelinePlayPause, TimelinePreviousStep, TimelineNextStep,
        TimelineGoToStart, TimelineGoToEnd, TimelineZoomIn, TimelineZoomOut, TimelineFit, TimelineDelete,
        TimelineNextTrack, TimelinePreviousTrack, TimelineSelectAll, TimelineFindTrack, TimelineCopyBuilds,
        TimelinePasteBuilds,
    )

    /**
     * The presenting keys. [StudioShortcutReference] lists them with the stage and presenter keys
     * they belong to, so the shortcut sheet does not show them twice.
     */
    val Presenting: List<JewelAction> = listOf(
        NextStep, PreviousStep, Advance, Continue, GoBack, Blackout, Whiteout, RestartClip, ToggleClipPause,
        PresenterRestartClip, PresenterTimerToggle, PresenterTimerReset, NotesFontSmaller, NotesFontLarger, EditNotes,
    )

    /**
     * `Esc`: cancels the nearest thing that can be cancelled. Every surface that cancels something
     * binds it, enabled only while it has something to cancel, so the binding nearest the focus with
     * something to cancel wins: leave a keyboard specimen, cancel a gesture, close a sheet, clear the
     * stage selection, close the quick slide jump, lift a curtain, and finally leave Present, full
     * screen or not (or open the Overview in a full screen outside Present).
     */
    val Cancel: JewelAction = command("edit.cancel", "Cancel", "Edit")

    /**
     * Opens the right-click menu of the focused list's highlighted item from the keyboard
     * (`Shift+F10`, or the Menu key on Windows and Linux), as IntelliJ's Show Context Menu does. The
     * Layers tree, the review comments and the recent decks bind it.
     */
    val ShowContextMenu: JewelAction = command("edit.showContextMenu", "Show Context Menu", "Edit")

    /** Renames the highlighted layer in place (`Shift+F6`, as IntelliJ's Rename). The Layers tree binds it. */
    val RenameLayer: JewelAction = command("layers.rename", "Rename", "Layers")

    // Stage authoring: the Story window's stage keys in Edit mode (and Review pinning).

    /** Edits the selected text element in place (`Enter`). */
    val EditText: JewelAction = command("stage.editText", "Edit the Selected Text", "Stage")

    /** Selects every element on the slide (`⌘A` / `Ctrl+A`). */
    val SelectAllElements: JewelAction = command("stage.selectAll", "Select Everything on the Slide", "Stage")
    val CutElements: JewelAction = command("stage.cut", "Cut the Selected Elements", "Stage")
    val CopyElements: JewelAction = command("stage.copy", "Copy the Selected Elements", "Stage")
    val PasteElements: JewelAction = command("stage.paste", "Paste Elements", "Stage")
    val DuplicateElements: JewelAction = command("stage.duplicate", "Duplicate the Selected Elements", "Stage")
    val DeleteElements: JewelAction = command("stage.delete", "Delete the Selected Elements", "Stage")

    /**
     * Removes the selected motion path point (`Delete`, `Backspace`). While a path point is selected,
     * these keys act on it and never on the element (the most specific selection takes the keys).
     */
    val DeletePathPoint: JewelAction = command("stage.deletePathPoint", "Delete the Selected Path Point", "Stage")
    val BringElementsForward: JewelAction = command("stage.bringForward", "Bring the Selected Elements Forward", "Stage")
    val SendElementsBackward: JewelAction = command("stage.sendBackward", "Send the Selected Elements Backward", "Stage")

    /** Moves the selected elements in front of everything else in their group (`⇧⌘]` / `Ctrl+Shift+]`). */
    val BringElementsToFront: JewelAction = command("stage.bringToFront", "Bring the Selected Elements to Front", "Stage")

    /** Moves the selected elements behind everything else in their group (`⇧⌘[` / `Ctrl+Shift+[`). */
    val SendElementsToBack: JewelAction = command("stage.sendToBack", "Send the Selected Elements to Back", "Stage")

    /** Opens the effect browser for the selected element on the current Build Step (`⇧⌘A` / `Ctrl+Shift+A`). */
    val AddAnimation: JewelAction = command("stage.addAnimation", "Add Animation…", "Stage")

    /** Adds a highlighter mark over the selected text, or over the text being edited (`⌥⇧⌘H` / `Ctrl+Alt+Shift+H`). */
    val AddHighlight: JewelAction = command("stage.addHighlight", "Add Highlight", "Stage")

    /** Adds an underline mark under the selected text, or under the text being edited (`⌥⇧⌘U` / `Ctrl+Alt+Shift+U`). */
    val AddUnderline: JewelAction = command("stage.addUnderline", "Add Underline", "Stage")

    /**
     * Makes the characters selected while editing text on the stage bold, or not bold (`⌘B` / `Ctrl+B`).
     * With a text element selected and not edited, it formats the whole text.
     */
    val ToggleBold: JewelAction = command("text.toggleBold", "Bold", "Stage")

    /** Makes the characters selected while editing text on the stage italic, or not italic (`⌘I` / `Ctrl+I`). */
    val ToggleItalic: JewelAction = command("text.toggleItalic", "Italic", "Stage")

    /** Underlines the characters selected while editing text on the stage, or removes it (`⌘U` / `Ctrl+U`). */
    val ToggleTextUnderline: JewelAction = command("text.toggleUnderline", "Underline", "Stage")

    /**
     * Moves the keyboard to the floating text toolbar (`⌥F10` / `Alt+F10`, the toolbar key of common
     * rich-text editors), from the text being edited or from a selected text element. `Esc` gives it back.
     */
    val FocusTextToolbar: JewelAction = command("text.focusToolbar", "Focus the Text Toolbar", "Stage")

    /**
     * The format keys of text on the stage. The in-place editor binds them, where a collapsed caret
     * sets the style the next typed text gets. The stage binds them too while one text element is
     * selected and not edited: they then format its whole text.
     */
    val TextFormatting: List<JewelAction> = listOf(ToggleBold, ToggleItalic, ToggleTextUnderline, FocusTextToolbar)

    /**
     * Pastes plain text into the text being edited on the stage: `⌘V` / `Ctrl+V`, `Shift+Insert` and
     * the Paste key, the paste keys of a text field. The in-place editor binds it, so every paste key
     * takes the same path there. It shares `⌘V` / `Ctrl+V` with [PasteElements]: the editor's binding
     * is the nearer one while it has focus, so it wins there.
     */
    val PasteText: JewelAction = command("text.paste", "Paste Text", "Stage")

    /** Plays or pauses the timeline from the stage in Edit mode (`Space`). */
    val PlayPause: JewelAction = command("stage.playPause", "Play or Pause the Timeline", "Stage")

    /**
     * Pins a review comment at the stage selection in Review mode (`C`, `⇧⌘M` / `Ctrl+Shift+M`).
     * Not `⌘M`: macOS uses it to minimize the window.
     */
    val PinReviewComment: JewelAction = command("review.pinComment", "Pin a Comment at the Selection", "Review")

    /** The arrow-key nudges of the stage selection: each direction by 1, 10 and 25 stage units. */
    val Nudges: List<StageNudge> = StageNudge.Direction.entries.flatMap { direction ->
        StageNudge.Size.entries.map { size ->
            StageNudge(
                action = command(
                    "stage.nudge.${direction.name.lowercase()}.${size.name.lowercase()}",
                    "Nudge the Selection ${direction.name} (${size.name})",
                    "Stage",
                ),
                direction = direction,
                size = size,
            )
        }
    }

    /** The stage authoring keys, in the order the shortcut sheet lists them. */
    val StageAuthoring: List<JewelAction> = listOf(
        EditText, SelectAllElements, CutElements, CopyElements, PasteElements, DuplicateElements, DeleteElements, DeletePathPoint,
        BringElementsForward, SendElementsBackward, BringElementsToFront, SendElementsToBack, AddAnimation, AddHighlight, AddUnderline, PlayPause, PinReviewComment,
    ) + Nudges.map { it.action }

    /**
     * Keys the shortcut sheet lists by hand with the editors and panes they belong to, so it does not
     * show them twice: the presenting keys, [SaveEdit], [Cancel], the stage authoring keys, the
     * playhead arrows, and the [PanelKeys]. The Resize Panel keys are listed from the registry.
     */
    val ListedByHand: List<JewelAction>
        get() = Presenting + SaveEdit + Cancel + StageAuthoring + TextFormatting + PasteText + PanelKeys +
            listOf(PlayheadPreviousStep, PlayheadNextStep)

    /**
     * Keys bound by Studio panels (the timeline and Review's composer) for their own focus scopes.
     * Each one only lifts a presenting curtain, like a key with no action.
     */
    val PanelKeys: List<JewelAction>
        get() = TimelineKeys + ReviewQueueComment
}

/**
 * One arrow-key nudge of the stage selection: [direction] by the step [size] stands for (plain
 * arrow, `Shift` or `Alt`/`Option` arrow, `Alt+Shift` arrow).
 */
class StageNudge(val action: JewelAction, val direction: Direction, val size: Size) {
    enum class Direction(val key: Key, val dx: Int, val dy: Int) {
        Left(Key.DirectionLeft, -1, 0),
        Right(Key.DirectionRight, 1, 0),
        Up(Key.DirectionUp, 0, -1),
        Down(Key.DirectionDown, 0, 1),
    }

    /** The modifiers of each step: `Shift` and `Alt` both pick the medium step. */
    enum class Size(val modifiers: List<Pair<Boolean, Boolean>>) {
        Small(listOf(false to false)),
        Medium(listOf(true to false, false to true)),
        Large(listOf(true to true)),
    }
}

/**
 * Studio's keymap: [StudioActions] plus OS-aware default bindings, held in the vendored Jewel
 * [JewelKeymap] engine.
 *
 * The primary modifier is Cmd (Meta) on macOS and Ctrl on Linux and Windows, so menu accelerators
 * never bind to the Super key on Linux.
 */
class StudioKeymap(val isMac: Boolean = hostOs.isMacOS) {
    val registry: JewelActionRegistry = DefaultJewelActionRegistry()
    val keymap: JewelKeymap

    init {
        for (definition in defaultDefinitions(isMac)) registry.register(definition)
        keymap = InMemoryJewelKeymap.fromDefaults(KEYMAP_NAME, registry)
    }

    /** All registered actions with their default sequences, e.g. for a shortcut cheat sheet. */
    fun definitions(): List<JewelActionDefinition> = registry.definitions()

    /** The first one-stroke binding of [action], or `null` when it has none. */
    fun strokeFor(action: JewelAction): JewelKeyStroke? =
        keymap.shortcutsFor(action.id).firstOrNull { it.second == null }?.first

    /** The menu accelerator for [action], built from its keymap binding. */
    fun keyShortcut(action: JewelAction): KeyShortcut? = strokeFor(action)?.toKeyShortcut()

    /** Display text for [action]'s binding in host OS conventions (`⇧⌘E` / `Ctrl+Shift+E`). */
    fun shortcutText(action: JewelAction): String? =
        keymap.shortcutsFor(action.id).firstOrNull()?.let { shortcutNotation(it, isMac) }

    /**
     * Every binding of [actions], in order, joined the way the shortcut reference joins them
     * (`→ / ↓ / ⇟ / Space / ↩`), or `null` when none of them has a binding. Numpad twins and keys that
     * two actions share appear once. For controls that several actions drive, such as the Presenter's
     * Next Build Step button ([StudioActions.Advance], [StudioActions.NextStep], [StudioActions.Continue]).
     */
    fun allShortcutsText(vararg actions: JewelAction): String? =
        actions.flatMap { action ->
            val all = keymap.shortcutsFor(action.id)
            all.filterNot { it.isNumPadTwinIn(all) }.map { shortcutNotation(it, isMac) }
        }.distinct().takeIf { it.isNotEmpty() }?.joinToString(" / ")

    /**
     * [title] with [action]'s binding in brackets (`Issues (F8)`), or [title] alone when [action] has
     * no binding. Only for inline labels that cannot show the shortcut in muted info text. Never for
     * menu titles: a menu item takes [keyShortcut] and shows it as its accelerator. Tooltips use
     * [ShortcutTooltip] with [shortcutText] instead.
     */
    fun labelWithShortcut(title: String, action: JewelAction): String =
        shortcutText(action)?.let { "$title ($it)" } ?: title

    companion object {
        const val KEYMAP_NAME: String = "Ciacola"

        /** The app-wide keymap for the host OS. */
        val Default: StudioKeymap by lazy { StudioKeymap() }

        /** Default Studio bindings for the host OS family. */
        fun defaultDefinitions(isMac: Boolean): List<JewelActionDefinition> {
            fun stroke(
                key: Key,
                primary: Boolean = false,
                shift: Boolean = false,
                alt: Boolean = false,
            ) = JewelKeySequence(
                JewelKeyStroke(
                    key = key,
                    ctrl = primary && !isMac,
                    meta = primary && isMac,
                    shift = shift,
                    alt = alt,
                ),
            )

            // Every binding also gets its numpad twin (numpad Enter, digits, + and -), so the numpad
            // works like the main keys without listing both.
            fun define(action: JewelAction, vararg sequences: JewelKeySequence) =
                JewelActionDefinition(action, sequences.flatMap { listOfNotNull(it, it.numPadTwin()) }.distinct())

            // A panel toggle's second key, for keyboards where the function keys need Fn. macOS only:
            // Ctrl+Alt+letter chords are desktop shortcuts on Linux (Ctrl+Alt+T opens a terminal). On
            // macOS this chord comes first, so menus and tooltips show it; the function key still works.
            fun panel(action: JewelAction, functionKey: Key, chord: JewelKeySequence) =
                if (isMac) define(action, chord, stroke(functionKey)) else define(action, stroke(functionKey))

            val digits = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
            return listOf(
                define(StudioActions.NewDeck, stroke(Key.N, primary = true)),
                define(StudioActions.OpenDeck, stroke(Key.O, primary = true)),
                define(StudioActions.ClearRecentDecks),
                define(StudioActions.CloseDeck, stroke(Key.W, primary = true)),
                // No default chord: Windows and most Linux desktops close a window with Alt+F4.
                define(StudioActions.Exit),
                define(StudioActions.OpenRecoveryCopy),
                define(StudioActions.ExportPdf),
                define(StudioActions.ExportVideo),
                // No default chord: ⇧⌘E / Ctrl+Shift+E, the usual "Export" chord, is Edit Mode.
                define(StudioActions.ExportSlideImage),
                define(StudioActions.Undo, stroke(Key.Z, primary = true)),
                define(
                    StudioActions.Redo,
                    *listOfNotNull(
                        stroke(Key.Z, primary = true, shift = true),
                        // Ctrl+Y is the Linux/Windows convention; macOS has no such binding.
                        stroke(Key.Y, primary = true).takeIf { !isMac },
                    ).toTypedArray(),
                ),
                define(StudioActions.AddBuildStep, stroke(Key.B, primary = true, shift = true)),
                // Next to Add Animation (⇧⌘A) and Add Build Step (⇧⌘B).
                define(StudioActions.AddTransition, stroke(Key.T, primary = true, shift = true)),
                // ⌥⌘M / Ctrl+Alt+M: the "insert comment" chord of common document editors.
                define(StudioActions.AskAgent, stroke(Key.M, primary = true, alt = true)),
                define(StudioActions.EditMode, stroke(Key.E, primary = true, shift = true)),
                define(StudioActions.ReviewMode, stroke(Key.R, primary = true, shift = true)),
                // Switches to Present, like the View menu item it is the accelerator of.
                define(StudioActions.PresentMode, stroke(Key.P, primary = true, shift = true)),
                // The second keys avoid macOS system chords (⌥⌘D Dock, ⌥⌘H Hide Others, ⌥⌘W Close All).
                panel(StudioActions.PresenterView, Key.F2, stroke(Key.N, primary = true, alt = true)),
                panel(StudioActions.SwitchReviewEdit, Key.F3, stroke(Key.C, primary = true, alt = true)),
                panel(StudioActions.ReviewPanel, Key.F4, stroke(Key.C, primary = true, alt = true, shift = true)),
                panel(StudioActions.Timeline, Key.F9, stroke(Key.T, primary = true, alt = true)),
                panel(StudioActions.DetachedTimeline, Key.F6, stroke(Key.T, primary = true, alt = true, shift = true)),
                panel(StudioActions.DeckTheme, Key.F7, stroke(Key.E, primary = true, alt = true)),
                panel(StudioActions.Issues, Key.F8, stroke(Key.L, primary = true, alt = true)),
                define(StudioActions.Inspector, stroke(Key.I, primary = true, alt = true)),
                define(StudioActions.ReducedMotion),
                define(StudioActions.PauseAmbientLoops),
                define(StudioActions.Fullscreen, stroke(Key.P, primary = true, alt = true)),
                define(StudioActions.Overview, stroke(Key.O, primary = true, shift = true)),
                // In the open Overview both keys open its own field.
                define(StudioActions.JumpToSlide, stroke(Key.G, primary = true), stroke(Key.K, primary = true)),
                define(StudioActions.NextSlide, stroke(Key.DirectionDown, primary = true)),
                define(StudioActions.PreviousSlide, stroke(Key.DirectionUp, primary = true)),
                // Slide operations. ⇧⌘N, ⇧⌘D and ⇧⌘H follow Keynote's New Slide, Duplicate and Skip Slide
                // chords, shifted where the plain chord is already an element shortcut (⌘D duplicates
                // elements). ⇧⌘⌫ deletes the slide, since Delete alone deletes elements.
                define(StudioActions.InsertSlide, stroke(Key.N, primary = true, shift = true)),
                define(StudioActions.DuplicateSlide, stroke(Key.D, primary = true, shift = true)),
                define(
                    StudioActions.DeleteSlide,
                    stroke(Key.Backspace, primary = true, shift = true),
                    stroke(Key.Delete, primary = true, shift = true),
                ),
                define(StudioActions.MoveSlideUp, stroke(Key.DirectionUp, primary = true, alt = true)),
                define(StudioActions.MoveSlideDown, stroke(Key.DirectionDown, primary = true, alt = true)),
                define(StudioActions.SkipSlide, stroke(Key.H, primary = true, shift = true)),
                define(StudioActions.RenameSlide, stroke(Key.R, primary = true, alt = true)),
                define(StudioActions.CutSlide),
                define(StudioActions.CopySlide),
                define(StudioActions.PasteSlide),
                define(StudioActions.KeyboardShortcuts, stroke(Key.F1), stroke(Key.Slash, primary = true)),
                define(StudioActions.ShowLogFile),
                // What presentation clickers send to start (and, again, stop) a show: F5 / Shift+F5, or
                // ⌘⏎ / Ctrl+Enter for a held Next button.
                define(
                    StudioActions.ClickerStart,
                    stroke(Key.F5),
                    stroke(Key.F5, shift = true),
                    stroke(Key.Enter, primary = true),
                ),
                define(
                    StudioActions.SaveEdit,
                    stroke(Key.Enter, primary = true),
                ),
                // Alt+Tab switches windows on Linux and Windows, so those take Ctrl+Tab.
                define(
                    StudioActions.InsertTabCharacter,
                    if (isMac) stroke(Key.Tab, alt = true) else stroke(Key.Tab, primary = true),
                ),
                define(StudioActions.NextStep, stroke(Key.PageDown)),
                define(StudioActions.PreviousStep, stroke(Key.PageUp)),
                define(StudioActions.Advance, stroke(Key.DirectionRight), stroke(Key.DirectionDown)),
                define(StudioActions.Continue, stroke(Key.Spacebar), stroke(Key.Enter)),
                define(StudioActions.GoBack, stroke(Key.DirectionLeft), stroke(Key.DirectionUp), stroke(Key.Backspace)),
                define(StudioActions.Blackout, stroke(Key.B), stroke(Key.Period)),
                define(StudioActions.Whiteout, stroke(Key.W)),
                // `R` restarts animated images on the stage and resets the timer in the Presenter
                // window: the two actions are never bound in the same window.
                define(StudioActions.RestartClip, stroke(Key.R)),
                define(StudioActions.ToggleClipPause, stroke(Key.P)),
                define(StudioActions.PresenterRestartClip, stroke(Key.R, shift = true)),
                define(StudioActions.PresenterTimerToggle, stroke(Key.T)),
                define(StudioActions.PresenterTimerReset, stroke(Key.R)),
                define(
                    StudioActions.NotesFontSmaller,
                    stroke(Key.Minus, primary = true),
                ),
                define(
                    StudioActions.NotesFontLarger,
                    stroke(Key.Equals, primary = true),
                    stroke(Key.Equals, primary = true, shift = true),
                    stroke(Key.Plus, primary = true),
                ),
                define(StudioActions.EditNotes, stroke(Key.N)),
                define(StudioActions.Cancel, stroke(Key.Escape)),
                // The Menu key of Windows and Linux keyboards. Macs have none, and IntelliJ binds it in the same way.
                define(
                    StudioActions.ShowContextMenu,
                    *listOfNotNull(stroke(Key.F10, shift = true), stroke(Key(KeyEvent.VK_CONTEXT_MENU)).takeIf { !isMac })
                        .toTypedArray(),
                ),
                define(StudioActions.RenameLayer, stroke(Key.F6, shift = true)),
                // Stage authoring. Enter, Space, the arrows and Backspace also step slides while
                // presenting; the stage binds these only in Studio, where presenting keys are off.
                define(StudioActions.EditText, stroke(Key.Enter)),
                define(StudioActions.SelectAllElements, stroke(Key.A, primary = true)),
                define(StudioActions.CutElements, stroke(Key.X, primary = true)),
                define(StudioActions.CopyElements, stroke(Key.C, primary = true)),
                define(StudioActions.PasteElements, stroke(Key.V, primary = true)),
                define(StudioActions.DuplicateElements, stroke(Key.D, primary = true)),
                // The Mac "delete" key is Backspace; it comes first there, so Edit ▸ Delete shows ⌫.
                if (isMac) {
                    define(StudioActions.DeleteElements, stroke(Key.Backspace), stroke(Key.Delete))
                } else {
                    define(StudioActions.DeleteElements, stroke(Key.Delete), stroke(Key.Backspace))
                },
                if (isMac) {
                    define(StudioActions.DeletePathPoint, stroke(Key.Backspace), stroke(Key.Delete))
                } else {
                    define(StudioActions.DeletePathPoint, stroke(Key.Delete), stroke(Key.Backspace))
                },
                define(StudioActions.BringElementsForward, stroke(Key.RightBracket, primary = true)),
                define(StudioActions.SendElementsBackward, stroke(Key.LeftBracket, primary = true)),
                define(StudioActions.BringElementsToFront, stroke(Key.RightBracket, primary = true, shift = true)),
                define(StudioActions.SendElementsToBack, stroke(Key.LeftBracket, primary = true, shift = true)),
                define(StudioActions.AddAnimation, stroke(Key.A, primary = true, shift = true)),
                define(StudioActions.AddHighlight, stroke(Key.H, primary = true, shift = true, alt = true)),
                define(StudioActions.AddUnderline, stroke(Key.U, primary = true, shift = true, alt = true)),
                define(StudioActions.ToggleBold, stroke(Key.B, primary = true)),
                define(StudioActions.ToggleItalic, stroke(Key.I, primary = true)),
                define(StudioActions.ToggleTextUnderline, stroke(Key.U, primary = true)),
                define(StudioActions.FocusTextToolbar, stroke(Key.F10, alt = true)),
                define(StudioActions.PasteText, stroke(Key.V, primary = true), stroke(Key.Insert, shift = true), stroke(Key.Paste)),
                define(StudioActions.PlayPause, stroke(Key.Spacebar)),
                // Not ⌘M, which is Minimize on macOS.
                define(StudioActions.PinReviewComment, stroke(Key.C), stroke(Key.M, primary = true, shift = true)),
                // Timeline keys. The arrows and Backspace are shared with the presenting and stage keys;
                // the focused timeline's binding is the nearer one, so it wins there. Space is PlayPause.
                // The playhead's arrows work wherever PlayheadKeyScope allows; a nearer binding for the
                // same arrow (a stage nudge, the inspector divider, a slider) wins while it has focus.
                define(StudioActions.PlayheadPreviousStep, stroke(Key.DirectionLeft)),
                define(StudioActions.PlayheadNextStep, stroke(Key.DirectionRight)),
                define(StudioActions.TimelinePlayPause, stroke(Key.K)),
                define(StudioActions.TimelinePreviousStep, stroke(Key.J)),
                define(StudioActions.TimelineNextStep, stroke(Key.L)),
                // ⌘← / ⌘→ are the macOS "start / end" chords, and the only ones on keyboards
                // without Home and End (or where a remapping tool turns Fn+arrows into them).
                define(
                    StudioActions.TimelineGoToStart,
                    *listOfNotNull(stroke(Key.MoveHome), stroke(Key.DirectionLeft, primary = true).takeIf { isMac }).toTypedArray(),
                ),
                define(
                    StudioActions.TimelineGoToEnd,
                    *listOfNotNull(stroke(Key.MoveEnd), stroke(Key.DirectionRight, primary = true).takeIf { isMac }).toTypedArray(),
                ),
                // `+` is Shift+`=` on many layouts.
                define(
                    StudioActions.TimelineZoomIn,
                    stroke(Key.Equals),
                    stroke(Key.Equals, shift = true),
                    stroke(Key.Plus),
                    stroke(Key.Plus, shift = true),
                ),
                define(StudioActions.TimelineZoomOut, stroke(Key.Minus)),
                define(StudioActions.TimelineFit, stroke(Key.Zero)),
                if (isMac) {
                    define(StudioActions.TimelineDelete, stroke(Key.Backspace), stroke(Key.Delete))
                } else {
                    define(StudioActions.TimelineDelete, stroke(Key.Delete), stroke(Key.Backspace))
                },
                define(StudioActions.TimelineNextTrack, stroke(Key.DirectionDown)),
                define(StudioActions.TimelinePreviousTrack, stroke(Key.DirectionUp)),
                define(StudioActions.TimelineSelectAll, stroke(Key.A, primary = true)),
                define(StudioActions.TimelineFindTrack, stroke(Key.F, primary = true)),
                define(StudioActions.TimelineCopyBuilds, stroke(Key.C, primary = true, shift = true)),
                define(StudioActions.TimelinePasteBuilds, stroke(Key.V, primary = true, shift = true)),
                define(
                    StudioActions.ReviewQueueComment,
                    stroke(Key.Enter, primary = true, shift = true),
                ),
            ) + StudioActions.Nudges.map { nudge ->
                define(
                    nudge.action,
                    *nudge.size.modifiers.map { (shift, alt) ->
                        stroke(nudge.direction.key, shift = shift, alt = alt)
                    }.toTypedArray(),
                )
            } + StudioActions.SwitchToDeck.mapIndexed { index, action ->
                define(action, stroke(digits[index], primary = true, alt = true))
            } + resizePanelDefinitions(isMac)
        }
    }
}

/**
 * This one-stroke binding with its key swapped for the numpad key that stands for it (`5` becomes
 * numpad `5`, `-` numpad `-`), or `null` when the numpad has no such key. Also `null` when the keymap
 * already treats the two as one stroke, as it does for numpad Enter and the numpad arrows.
 */
internal fun JewelKeySequence.numPadTwin(): JewelKeySequence? {
    if (second != null) return null
    val numPadKey = first.key.toNumPadKey() ?: return null
    val twin = JewelKeySequence(
        JewelKeyStroke(numPadKey, ctrl = first.ctrl, shift = first.shift, alt = first.alt, meta = first.meta),
    )
    return twin.takeIf { it != this }
}

/** Whether this binding is only the [numPadTwin] of another of [bindings], so key lists can leave it out. */
internal fun JewelKeySequence.isNumPadTwinIn(bindings: List<JewelKeySequence>): Boolean =
    bindings.any { it != this && it.numPadTwin() == this }

/**
 * Display text for a shortcut that is not a keymap action (local field, popup and pane keys),
 * using the primary modifier those handlers accept on this OS: `⌘` on macOS, `Ctrl` elsewhere.
 * Rendered the way [JewelKeyStroke.displayText] renders keymap bindings (`⇧⌘Z` / `Ctrl+Shift+Z`).
 */
fun primaryShortcutText(key: Key, shift: Boolean = false, alt: Boolean = false): String =
    JewelKeyStroke(key = key, ctrl = !hostOs.isMacOS, meta = hostOs.isMacOS, shift = shift, alt = alt).displayText()

/** Display text for an unmodified (or Shift-only) key, in host OS conventions (`↩` / `Enter`). */
fun plainShortcutText(key: Key, shift: Boolean = false): String = JewelKeyStroke(key = key, shift = shift).displayText()

/**
 * A click with the primary modifier held, in host OS notation: `⌘-click` on macOS, `Ctrl-click`
 * elsewhere. For mouse gestures, which have no keymap binding.
 */
fun primaryClickText(isMac: Boolean = hostOs.isMacOS): String = if (isMac) "⌘-click" else "Ctrl-click"

/** A click with the Control key held, in host OS notation: `⌃-click` on macOS, `Ctrl-click` elsewhere. */
fun controlClickText(isMac: Boolean = hostOs.isMacOS): String = if (isMac) "⌃-click" else "Ctrl-click"

/** Converts a keymap stroke to a Compose menu accelerator. */
fun JewelKeyStroke.toKeyShortcut(): KeyShortcut =
    KeyShortcut(key = key, ctrl = ctrl, meta = meta, alt = alt, shift = shift)

/**
 * Runs each Studio command at most once per key event. A menu click always runs.
 *
 * Studio menu items show the keymap's keys as accelerators, and each window's keymap bindings handle
 * the same keys. For one key press only one of the two runs. The focused Compose content sees the
 * key first. When a binding runs, Compose consumes the key event, and Swing then skips the
 * accelerators of the menu bar. The macOS screen menu bar works the same way: while a Java window is
 * the key window, the native menu ignores a key that matches an item and leaves the key event to
 * Java (`CMenuItem.handleAction` in the JetBrains Runtime).
 *
 * The gate guards that rule without any timing. It drops a run only while AWT dispatches the same
 * key event that already ran [run] for the same action. A menu click is a mouse event (or the native
 * menu's action event), never a key event, so it always runs, however soon it follows a key press.
 * Each auto-repeat is a new key event, so it runs too. Calls that are not on the AWT event thread
 * see no current event and always run.
 */
class StudioCommandGate(
    private val currentEvent: () -> AWTEvent? = EventQueue::getCurrentEvent,
) {
    /** The route that asks to run a command. It names the dropped route in the log. */
    enum class Origin { Keyboard, Menu }

    /** The key event that AWT dispatches now, or null, as during a mouse click on a menu item. */
    val currentKeyEvent: KeyEvent? get() = currentEvent() as? KeyEvent

    private var keyEvent: KeyEvent? = null
    private val actionsRunInKeyEvent = mutableSetOf<JewelActionId>()

    /** Runs [block] for [action] from [origin] unless the current key event already ran [action]; returns whether it ran. */
    fun run(action: JewelActionId, origin: Origin, block: () -> Unit): Boolean {
        val event = currentKeyEvent
        if (event != null) {
            if (event !== keyEvent) {
                keyEvent = event
                actionsRunInKeyEvent.clear()
            }
            if (!actionsRunInKeyEvent.add(action)) {
                logger.warn("Dropped a second run of {} from {} for one key press", action, origin)
                return false
            }
        }
        block()
        return true
    }

    private companion object {
        val logger: Logger = LoggerFactory.getLogger(StudioCommandGate::class.java)
    }
}
