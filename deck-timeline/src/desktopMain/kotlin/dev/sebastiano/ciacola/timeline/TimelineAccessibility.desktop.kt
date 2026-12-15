package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.activatableFocusRing
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus

/**
 * Tracks focus ownership inside Timeline Studio so global shortcuts (`Space`, `Up`/`Down`, `Esc`)
 * yield to focused buttons, pills, steppers, and layer rows instead of hijacking keyboard input.
 */
@Stable
internal class StudioA11yFocusState {
    var timelinePanelHasFocus by mutableStateOf(false)
    var layerListHasFocus by mutableStateOf(false)

    private val focusedActivatables = mutableStateMapOf<Any, Boolean>()
    private val focusedTextInputs = mutableStateMapOf<Any, Boolean>()

    val activatableControlHasFocus: Boolean
        get() = focusedActivatables.isNotEmpty()

    val textInputHasFocus: Boolean
        get() = focusedTextInputs.isNotEmpty()

    fun setActivatableFocused(key: Any, focused: Boolean) {
        if (focused) {
            focusedActivatables[key] = true
        } else {
            focusedActivatables.remove(key)
        }
    }

    fun setTextInputFocused(key: Any, focused: Boolean) {
        if (focused) {
            focusedTextInputs[key] = true
        } else {
            focusedTextInputs.remove(key)
        }
    }
}

internal val LocalStudioA11yFocusState = compositionLocalOf<StudioA11yFocusState?> { null }

/**
 * Registers this control as a keyboard-activatable studio control when focused (so `Space`/`Enter`
 * activate it rather than triggering Timeline Play/Pause) and draws a high-contrast focus ring.
 */
internal fun Modifier.studioActivatableFocus(
    ringColor: Color,
    cornerRadius: Dp = 4.dp,
    makeFocusable: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    onFocusedChanged: (Boolean) -> Unit = {},
): Modifier {
    val tracked = this
        .then(StudioFocusRegistrationElement(StudioFocusRegistrationKind.Activatable))
        .activatableFocusRing(
            ringColor = ringColor,
            cornerRadius = cornerRadius,
            onFocusedChanged = onFocusedChanged,
        )
    return if (makeFocusable) tracked.focusable(interactionSource = interactionSource) else tracked
}

/**
 * Registers a stock Jewel control (a button or a combo box) as a keyboard-activatable studio control
 * while it is focused, so `Space`/`Enter` reach it rather than Timeline Play/Pause. Unlike
 * [studioActivatableFocus], it draws no ring of its own: Jewel already draws the control's focus.
 */
internal fun Modifier.studioActivatableControl(): Modifier =
    this.then(StudioFocusRegistrationElement(StudioFocusRegistrationKind.Activatable))

/**
 * Registers a text-input field (such as numeric Bezier inputs) so global studio shortcuts yield
 * printable keys, minus/plus, brackets, and cursor arrows while the user is typing.
 */
internal fun Modifier.studioTextInputFocus(): Modifier = this
    .then(StudioFocusRegistrationElement(StudioFocusRegistrationKind.TextInput))
    .trackAuthoringTextInputFocus()

internal enum class StudioFocusRegistrationKind { Activatable, TextInput }

/**
 * Marks its node as focused in [LocalStudioA11yFocusState] while a focus target in its subtree is
 * focused, and clears the mark when it leaves the tree.
 */
private data class StudioFocusRegistrationElement(
    private val kind: StudioFocusRegistrationKind,
) : ModifierNodeElement<StudioFocusRegistrationNode>() {
    override fun create() = StudioFocusRegistrationNode(kind)

    override fun update(node: StudioFocusRegistrationNode) {
        node.kind = kind
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "studioFocusRegistration"
        properties["kind"] = kind
    }
}

private class StudioFocusRegistrationNode(
    var kind: StudioFocusRegistrationKind,
) : Modifier.Node(), FocusEventModifierNode, CompositionLocalConsumerModifierNode {
    private var lastState: FocusState? = null

    /** The state this node last marked itself in, so it can clear the mark there. */
    private var registeredIn: StudioA11yFocusState? = null

    override val shouldAutoInvalidate: Boolean get() = false

    override fun onFocusEvent(focusState: FocusState) {
        if (lastState == focusState) return
        lastState = focusState
        if (!isAttached) return
        val state = currentValueOf(LocalStudioA11yFocusState)
        if (state !== registeredIn) clear()
        registeredIn = state
        state?.mark(this, kind, focusState.isFocused)
    }

    override fun onDetach() {
        clear()
        lastState = null
    }

    private fun clear() {
        registeredIn?.mark(this, kind, false)
        registeredIn = null
    }
}

private fun StudioA11yFocusState.mark(key: Any, kind: StudioFocusRegistrationKind, focused: Boolean) {
    when (kind) {
        StudioFocusRegistrationKind.Activatable -> setActivatableFocused(key, focused)
        StudioFocusRegistrationKind.TextInput -> setTextInputFocused(key, focused)
    }
}

internal fun TrackCategory.accessibleLabel(): String = when (this) {
    TrackCategory.SharedElement -> "Shared Element"
    TrackCategory.MagicText -> "Magic Text"
    TrackCategory.WarpCode -> "Warp Code"
    TrackCategory.StaggerGroup -> "Stagger Group"
    TrackCategory.StaggerItem -> "Stagger Item"
    TrackCategory.Build -> "Build"
    TrackCategory.LineDraw -> "Line Draw"
    TrackCategory.LoopSubComp -> "Loop Sub-Composition"
}

internal fun formatMillisForAccessibility(ms: Int): String {
    val safeMs = ms.coerceAtLeast(0)
    val seconds = safeMs / 1000
    val remainderMs = safeMs % 1000
    return if (seconds == 0) {
        "$safeMs milliseconds"
    } else {
        "%d.%03d seconds".format(java.util.Locale.US, seconds, remainderMs)
    }
}
