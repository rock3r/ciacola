@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import java.awt.Window
import javax.swing.JDialog
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The parts of a Studio window that keyboard focus can be in, as far as the playhead keys care.
 * Focus on none of them (a window's own focus fallback, the slide surface around the stage) is
 * "nothing in particular".
 */
enum class StudioFocusRegion {
    /** The stage: the slide being edited. */
    Stage,

    /** The timeline: its tracks, rows, ruler, header and toolbar, docked or detached. */
    Timeline,

    /** The App Bar above the stage. */
    AppBar,

    /** The inspector pane, with the speaker notes, and the timeline's own motion inspector. */
    Inspector,

    /** The other side panels: the Issues list, and the Theme and Insights sheets. */
    SidePanel,
}

/**
 * Which [StudioFocusRegion]s hold keyboard focus in one window. Each region registers with
 * [studioFocusRegion]; a region holds focus while any node in it does.
 */
@Stable
class StudioFocusRegionTracker {
    private val focused = mutableStateMapOf<Any, StudioFocusRegion>()

    /** The regions that hold focus now. Nested regions can hold it together. */
    val focusedRegions: Set<StudioFocusRegion>
        get() = focused.values.toSet()

    internal fun update(key: Any, region: StudioFocusRegion, hasFocus: Boolean) {
        if (hasFocus) focused[key] = region else focused.remove(key)
    }
}

/** The focus region tracker of the window being composed, or `null` outside Studio. */
val LocalStudioFocusRegionTracker = staticCompositionLocalOf<StudioFocusRegionTracker?> { null }

/** Registers this node's focus subtree as [region] with [LocalStudioFocusRegionTracker]. */
fun Modifier.studioFocusRegion(region: StudioFocusRegion): Modifier = this then StudioFocusRegionElement(region)

private data class StudioFocusRegionElement(private val region: StudioFocusRegion) :
    ModifierNodeElement<StudioFocusRegionNode>() {
    override fun create() = StudioFocusRegionNode(region)

    override fun update(node: StudioFocusRegionNode) {
        node.region = region
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "studioFocusRegion"
        properties["region"] = region
    }
}

/**
 * Reports each change of its subtree's focus to the [LocalStudioFocusRegionTracker] in scope, keyed
 * by the node itself, and leaves the tracker when it leaves the tree. A new [region] applies from
 * the next focus change, as with `onFocusChanged`.
 */
private class StudioFocusRegionNode(var region: StudioFocusRegion) :
    Modifier.Node(),
    FocusEventModifierNode,
    CompositionLocalConsumerModifierNode {
    private var lastState: FocusState? = null
    private var tracker: StudioFocusRegionTracker? = null

    override fun onFocusEvent(focusState: FocusState) {
        // Same de-duplication as onFocusChanged: act only when the state really changes.
        if (lastState == focusState) return
        lastState = focusState
        if (!isAttached) return
        val next = currentValueOf(LocalStudioFocusRegionTracker)
        if (next !== tracker) {
            tracker?.update(this, region, hasFocus = false)
            tracker = next
        }
        next?.update(this, region, focusState.hasFocus)
    }

    override fun onDetach() {
        tracker?.update(this, region, hasFocus = false)
        tracker = null
        lastState = null
    }
}

/**
 * Where the keyboard is when a playhead key is pressed: the inputs of [PlayheadKeyScope.allows].
 *
 * @param regions the [StudioFocusRegion]s that hold focus.
 * @param textInputFocused whether a text field or text area has focus (it keeps every key).
 * @param stageSelectionNudges whether the arrows nudge the stage selection (the stage has focus
 *   and something is selected), which wins over moving the playhead.
 * @param popupOpen whether the window shows a popup, menu or popover in a native window of its own
 *   ([showsPopupWindow]). Read when a key arrives, not when the bindings are composed.
 */
data class PlayheadKeyFocus(
    val regions: Set<StudioFocusRegion> = emptySet(),
    val textInputFocused: Boolean = false,
    val stageSelectionNudges: Boolean = false,
    val popupOpen: Boolean = false,
)

/**
 * The one rule for where the playhead keys work in Studio.
 *
 * The playhead keys are the [Actions]: `←` / `→` step the playhead one build step, `Space` and `K`
 * play or pause, `J` / `L` step a build step, and `Home` / `End` go to the start and the end. They
 * work while focus is on the stage, on the timeline (rows, ruler, header and empty area), on the
 * App Bar, or on nothing in particular. They never work while focus is:
 * - in a text field (it keeps arrows and `Space` for editing);
 * - in the inspector or another side panel (speaker notes, Issues, the Theme and Insights sheets);
 * - in a popup, menu, dialog or popover ([PlayheadKeyFocus.popupOpen]). Most of them take the
 *   keyboard in their own window or shortcut host, so the window's bindings never see their keys.
 *   Jewel hands the window's keys to an open popup first. A key the popup does not use comes back to
 *   the window, and this rule turns the playhead keys off then too.
 *
 * Inside the allowed regions a focused control keeps the keys it uses itself:
 * - the arrows nudge a selected stage element ([PlayheadKeyFocus.stageSelectionNudges]);
 * - a focused App Bar control (every focus target there is a button, toggle or menu) keeps `Space`;
 *   in the timeline, a focused button, checkbox or menu keeps it through the timeline panel's own
 *   binding, or [keepsPlayheadSpace] where a part of it holds only such controls;
 * - a control that moves with the arrows (a segmented control, slider or tab strip) keeps them
 *   through [keepsPlayheadArrows].
 */
object PlayheadKeyScope {
    /** The arrow steps, which a focused segmented control, slider or tab strip keeps. */
    val ArrowActions: List<JewelAction> = listOf(StudioActions.PlayheadPreviousStep, StudioActions.PlayheadNextStep)

    /** The play and pause keys, which a focused button keeps. */
    val PlayActions: List<JewelAction> = listOf(StudioActions.PlayPause, StudioActions.TimelinePlayPause)

    /** Every playhead key. */
    val Actions: List<JewelAction> = ArrowActions + PlayActions + listOf(
        StudioActions.TimelinePreviousStep,
        StudioActions.TimelineNextStep,
        StudioActions.TimelineGoToStart,
        StudioActions.TimelineGoToEnd,
    )

    private val deniedRegions = setOf(StudioFocusRegion.Inspector, StudioFocusRegion.SidePanel)

    /** Whether [action], one of the [Actions], moves the playhead with the keyboard at [focus]. */
    fun allows(action: JewelAction, focus: PlayheadKeyFocus): Boolean {
        require(action in Actions) { "${action.title} is not a playhead key" }
        if (focus.textInputFocused || focus.popupOpen) return false
        if (focus.regions.any { it in deniedRegions }) return false
        if (action == StudioActions.PlayPause && StudioFocusRegion.AppBar in focus.regions) return false
        if (action in ArrowActions && focus.stageSelectionNudges) return false
        return true
    }
}

/**
 * Whether this window shows a popup, menu or popover in a native window of its own: an undecorated
 * dialog it owns. Since Jewel 0.43 those dialogs never take the keyboard, and a tooltip is a plain
 * window, not a dialog, so it does not count.
 */
fun Window.showsPopupWindow(): Boolean =
    ownedWindows.any { it.isShowing && it is JDialog && it.isUndecorated }

/**
 * Keeps `←` and `→` for a focused control that moves with them (a segmented control, a slider, a
 * tab strip), so the window's playhead binding does not take them. Like any binding, it must come
 * before the control's own focus target in the modifier chain: apply it to a wrapper around it.
 */
fun Modifier.keepsPlayheadArrows(): Modifier = PlayheadKeyScope.ArrowActions.fold(this) { modifier, action ->
    modifier.shortcut(action, enabled = false, blocksOuterBindings = true, onInvoke = {})
}

/**
 * Keeps `Space` for the focused control in a part of a window that holds only buttons, toggles and
 * menus, so the window's play and pause binding does not take it. Same ordering rule as
 * [keepsPlayheadArrows].
 */
fun Modifier.keepsPlayheadSpace(): Modifier =
    shortcut(StudioActions.PlayPause, enabled = false, blocksOuterBindings = true, onInvoke = {})

/**
 * Keeps `Space` and `Enter` for the focused control in a part of a window that holds only buttons,
 * toggles and menus and sits over a stage that steps slides with them (Review mode). Neither play
 * and pause nor the presenting step ([StudioActions.Continue]) takes them. Same ordering rule as
 * [keepsPlayheadArrows].
 */
fun Modifier.keepsActivationKeys(): Modifier = keepsPlayheadSpace()
    .shortcut(StudioActions.Continue, enabled = false, blocksOuterBindings = true, onInvoke = {})
