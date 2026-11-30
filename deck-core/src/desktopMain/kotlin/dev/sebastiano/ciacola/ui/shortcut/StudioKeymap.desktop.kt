@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.input.key.type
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

    val OpenDeck: JewelAction = command("file.open", "Open .deck.json…", "File")
    val ExportPdf: JewelAction = command("file.exportPdf", "Export PDF…", "File")
    val ExportVideo: JewelAction = command("file.exportVideo", "Export Video (MP4)…", "File")

    val Undo: JewelAction = command("edit.undo", "Undo", "Edit")
    val Redo: JewelAction = command("edit.redo", "Redo", "Edit")

    val EditMode: JewelAction = command("view.mode.edit", "Edit Mode", "View")
    val ReviewMode: JewelAction = command("view.mode.review", "Review Mode", "View")
    val PresentMode: JewelAction = command("view.mode.present", "Present Mode", "View")
    val Timeline: JewelAction = toggle("view.timeline", "Timeline", "View")
    val DetachedTimeline: JewelAction = toggle("view.timeline.detached", "Detached Timeline", "View")
    val Inspector: JewelAction = toggle("view.inspector", "Inspector", "View")
    val DeckTheme: JewelAction = toggle("view.theme", "Deck Theme", "View")
    val Issues: JewelAction = toggle("view.issues", "Issues", "View")
    val PresenterView: JewelAction = toggle("view.presenter", "Presenter View", "View")
    val ReviewInspect: JewelAction = toggle("view.reviewInspect", "Review Inspect", "View")
    val ReducedMotion: JewelAction = toggle("view.reducedMotion", "Reduced Motion", "View")
    val PauseAmbientLoops: JewelAction = toggle("view.pauseLoops", "Pause Ambient Loops", "View")
    val Fullscreen: JewelAction = toggle("view.fullscreen", "Fullscreen", "View")

    val JumpToSlide: JewelAction = command("navigate.jumpToSlide", "Jump to Slide…", "Navigate")

    /** `Switch to deck N` for the first nine decks, in deck-switcher order. */
    val SwitchToDeck: List<JewelAction> =
        (1..9).map { index -> command("navigate.deck.$index", "Switch to Deck $index", "Navigate") }

    /** Edit, Review and Present mode actions, in App Bar order. */
    val Modes: List<JewelAction> = listOf(EditMode, ReviewMode, PresentMode)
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
        keymap.shortcutsFor(action.id).firstOrNull()?.displayText()

    /** The Studio action bound to [event]'s stroke, for key-down events only. */
    fun actionFor(event: KeyEvent): JewelActionId? {
        if (event.type != KeyEventType.KeyDown) return null
        val stroke = JewelKeyStroke.fromKeyDownOrNull(event) ?: return null
        return keymap.actionIdsFor(JewelKeySequence(stroke)).firstOrNull()
    }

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

            fun define(action: JewelAction, vararg sequences: JewelKeySequence) =
                JewelActionDefinition(action, sequences.toList())

            val digits = listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine)
            return listOf(
                define(StudioActions.OpenDeck, stroke(Key.O, primary = true)),
                define(StudioActions.ExportPdf),
                define(StudioActions.ExportVideo),
                define(StudioActions.Undo, stroke(Key.Z, primary = true)),
                define(
                    StudioActions.Redo,
                    *listOfNotNull(
                        stroke(Key.Z, primary = true, shift = true),
                        // Ctrl+Y is the Linux/Windows convention; macOS has no such binding.
                        stroke(Key.Y, primary = true).takeIf { !isMac },
                    ).toTypedArray(),
                ),
                define(StudioActions.EditMode, stroke(Key.E, primary = true, shift = true)),
                define(StudioActions.ReviewMode, stroke(Key.R, primary = true, shift = true)),
                define(StudioActions.PresentMode, stroke(Key.P, primary = true, shift = true)),
                define(StudioActions.PresenterView, stroke(Key.F2)),
                define(StudioActions.ReviewInspect, stroke(Key.F3)),
                define(StudioActions.Timeline, stroke(Key.F5)),
                define(StudioActions.DetachedTimeline, stroke(Key.F6)),
                define(StudioActions.DeckTheme, stroke(Key.F7)),
                define(StudioActions.Issues, stroke(Key.F8)),
                define(StudioActions.Inspector),
                define(StudioActions.ReducedMotion),
                define(StudioActions.PauseAmbientLoops),
                define(StudioActions.Fullscreen, stroke(Key.P, primary = true, alt = true)),
                define(StudioActions.JumpToSlide, stroke(Key.G, primary = true)),
            ) + StudioActions.SwitchToDeck.mapIndexed { index, action ->
                define(action, stroke(digits[index], primary = true, alt = true))
            }
        }
    }
}

/** Converts a keymap stroke to a Compose menu accelerator. */
fun JewelKeyStroke.toKeyShortcut(): KeyShortcut =
    KeyShortcut(key = key, ctrl = ctrl, meta = meta, alt = alt, shift = shift)

/**
 * Runs each Studio command once per physical key press.
 *
 * A menu-bar accelerator and the window's preview key handler can both see the same key press
 * (the macOS screen menu bar handles accelerators natively, ahead of Compose). Commands invoked
 * from both routes go through [run]: when the *other* route ran the same action within
 * [windowNanos], the second invocation is dropped. Repeated presses from one route always run.
 */
class StudioCommandGate(
    private val windowNanos: Long = DEFAULT_WINDOW_NANOS,
    private val clock: () -> Long = System::nanoTime,
) {
    enum class Origin { Keyboard, Menu }

    private var lastAction: JewelActionId? = null
    private var lastOrigin: Origin? = null
    private var lastAtNanos: Long = 0L

    /** Runs [block] for [action] from [origin] unless the other origin just ran it; returns whether it ran. */
    fun run(action: JewelActionId, origin: Origin, block: () -> Unit): Boolean {
        val now = clock()
        if (action == lastAction && origin != lastOrigin && now - lastAtNanos < windowNanos) {
            lastAction = null
            return false
        }
        lastAction = action
        lastOrigin = origin
        lastAtNanos = now
        block()
        return true
    }

    companion object {
        const val DEFAULT_WINDOW_NANOS: Long = 250_000_000L
    }
}
