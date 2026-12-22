@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutHostState
import org.jetbrains.jewel.foundation.shortcut.ProvideJewelShortcutHost
import org.jetbrains.jewel.foundation.shortcut.ShortcutClaimNode
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Remembers the shortcut host of one window. Every key a window handles goes through it: keymap
 * bindings (`Modifier.shortcut`) and focused claims, resolved against [keymap].
 */
@Composable
fun rememberStudioShortcutHost(keymap: StudioKeymap = StudioKeymap.Default): JewelShortcutHostState =
    remember(keymap) { JewelShortcutHostState(keymap.registry) { keymap.keymap } }

/**
 * A window's content root for [host]: installs its resolver root, which dispatches the window's
 * keys, and provides the host to the content.
 *
 * The host is deliberately not passed to the window's own key hook. That hook also sees the keys
 * of Compose popups drawn in the window (such as the quick slide jump), and the
 * window's content keeps its focus while such a popup is open, so window-level dispatch would run
 * the content's bindings on keys meant for the popup. The resolver root only sees keys sent to the
 * window's content. Editors drawn inside the content itself, such as the stage's inline text
 * editor, are under the resolver root and must bind their own keys (see [saveEditShortcut]).
 *
 * Bindings take part only while their subtree has focus, so each window also needs a focused node.
 */
@Composable
fun StudioShortcutRoot(
    host: JewelShortcutHostState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    ProvideJewelShortcutHost(host) {
        val keyPresses = LocalStudioKeyPresses.current
        Box(modifier.fillMaxSize().trackKeyPresses(keyPresses).then(host.resolverRootModifier)) { content() }
    }
}

/**
 * The shortcut root of a focusable popup, which runs in its own scene, so the window's resolver root
 * never sees its keys (the Jewel popup patches that would attach one are not vendored). Remembers a
 * host of its own over [keymap], so the popup's bindings and claims dispatch while it has focus and
 * the window's bindings never run on its keys. Unlike [StudioShortcutRoot] it keeps its content's size,
 * and [modifier] goes inside the root, so bindings and claims in it dispatch through this host.
 */
@Composable
fun StudioPopupShortcutRoot(
    modifier: Modifier = Modifier,
    keymap: StudioKeymap = StudioKeymap.Default,
    content: @Composable () -> Unit,
) {
    val host = rememberStudioShortcutHost(keymap)
    ProvideJewelShortcutHost(host) {
        val keyPresses = LocalStudioKeyPresses.current
        Box(Modifier.trackKeyPresses(keyPresses).then(host.resolverRootModifier).then(modifier)) { content() }
    }
}

/**
 * Gives a focused editor every key that a keymap action would take from an outer binding, except
 * the actions in [except]: a disabled binding of each action that blocks the outer ones.
 *
 * Like any binding, it must come before `focusable()` in the editor's modifier chain.
 */
fun Modifier.yieldShortcutsToEditor(
    keymap: StudioKeymap = StudioKeymap.Default,
    except: Set<JewelAction> = emptySet(),
): Modifier = keymap.definitions()
    .map { it.action }
    .filterNot { it in except }
    .fold(this) { modifier, action ->
        modifier.shortcut(action, enabled = false, blocksOuterBindings = true, onInvoke = NoOp)
    }

/**
 * Binds [StudioActions.SaveEdit] (`⌘⏎` / `Ctrl+Enter`) to [onSave] on a multi-line editor. While the
 * editor has focus its binding is the nearest one, so it takes the keys from the window's
 * [StudioActions.ClickerStart] binding. Plain Enter stays a new line.
 *
 * It fires once per press ([ShortcutRepeatPolicy.OnceUntilRelease]). Saving usually hands focus back to
 * the stage, so without the latch the repeats of a held `⌘⏎` would reach the clicker toggle there and
 * start presenting.
 *
 * Like any binding, it must come before `focusable()` in the editor's modifier chain.
 */
fun Modifier.saveEditShortcut(enabled: Boolean = true, onSave: () -> Unit): Modifier =
    shortcut(
        StudioActions.SaveEdit,
        enabled = enabled,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        onInvoke = onSave,
    )

/**
 * Holds back the next press of [sequence] once while [holding], for a key press this window's
 * shortcut host did not latch: one that a popup handled in its own scene, so the window never saw
 * it, or one that a component handled in its own key handler rather than through a binding.
 *
 * While [holding], a once-until-release claim swallows the next key-down of [sequence] (that press's
 * first auto-repeat) and latches the key, so its later repeats stay suppressed for every
 * once-until-release binding until the key is released. [onHoldEnd] runs then, or after
 * [timeoutMillis] if no repeat came (a quick tap), so a later deliberate press goes through. A
 * second press within [timeoutMillis] of a quick tap is swallowed too: without a release signal it
 * cannot be told from a repeat.
 *
 * Like any claim, it must come before `focusable()` in the modifier chain.
 */
fun Modifier.holdKeyAfterUnseenPress(
    sequence: JewelKeySequence,
    holding: Boolean,
    timeoutMillis: Long = UNSEEN_PRESS_HOLD_MILLIS,
    onHoldEnd: () -> Unit,
): Modifier {
    // Two-stroke claims never match a single key-down; fail like claimShortcut does.
    require(sequence.second == null) { "holdKeyAfterUnseenPress only supports one-stroke sequences" }
    return this then HoldKeyAfterUnseenPressElement(sequence, holding, timeoutMillis, onHoldEnd)
}

private class HoldKeyAfterUnseenPressElement(
    private val sequence: JewelKeySequence,
    private val holding: Boolean,
    private val timeoutMillis: Long,
    private val onHoldEnd: () -> Unit,
) : ModifierNodeElement<HoldKeyAfterUnseenPressNode>() {
    override fun create() = HoldKeyAfterUnseenPressNode(sequence, holding, timeoutMillis, onHoldEnd)

    override fun update(node: HoldKeyAfterUnseenPressNode) = node.update(sequence, holding, timeoutMillis, onHoldEnd)

    override fun InspectorInfo.inspectableProperties() {
        name = "holdKeyAfterUnseenPress"
        properties["sequence"] = sequence.displayText()
        properties["holding"] = holding
        properties["timeoutMillis"] = timeoutMillis
    }

    override fun equals(other: Any?): Boolean =
        other is HoldKeyAfterUnseenPressElement &&
            other.sequence == sequence &&
            other.holding == holding &&
            other.timeoutMillis == timeoutMillis &&
            other.onHoldEnd === onHoldEnd

    override fun hashCode(): Int {
        var result = sequence.hashCode()
        result = 31 * result + holding.hashCode()
        result = 31 * result + timeoutMillis.hashCode()
        result = 31 * result + onHoldEnd.hashCode()
        return result
    }
}

/**
 * A once-until-release claim of the held sequence, enabled while [holding], and a timer that ends the
 * hold. The timer starts when [holding] turns on (or the node attaches holding) and stops when it
 * turns off, like a `LaunchedEffect(holding)`. A new [timeoutMillis] applies from the next hold.
 */
@OptIn(InternalJewelApi::class)
private class HoldKeyAfterUnseenPressNode(
    sequence: JewelKeySequence,
    private var holding: Boolean,
    private var timeoutMillis: Long,
    private var onHoldEnd: () -> Unit,
) : DelegatingNode(), FocusEventModifierNode, SemanticsModifierNode {
    private val claim = delegate(
        ShortcutClaimNode(
            sequence = sequence,
            enabled = holding,
            blocksOuterClaims = false,
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
            onInvoke = { endHold() },
        ),
    )
    private var timer: Job? = null

    override val shouldAutoInvalidate: Boolean get() = false

    init {
        ObservedShortcutNodes.onCreated()
    }

    override fun onAttach() {
        if (holding) startTimer()
    }

    // The claim registers with the shortcut root when its subtree gains focus.
    override fun onFocusEvent(focusState: FocusState) = claim.onFocusEvent(focusState)

    // Publishes the claimed sequence like Modifier.claimShortcut does, for UI tests and tooling.
    override fun SemanticsPropertyReceiver.applySemantics() = with(claim) { applySemantics() }

    override fun onDetach() {
        timer = null
    }

    fun update(sequence: JewelKeySequence, holding: Boolean, timeoutMillis: Long, onHoldEnd: () -> Unit) {
        val sequenceChanged = claim.sequence != sequence
        claim.sequence = sequence
        if (sequenceChanged) invalidateSemantics()
        this.timeoutMillis = timeoutMillis
        this.onHoldEnd = onHoldEnd
        if (holding == this.holding) return
        this.holding = holding
        claim.enabled = holding
        timer?.cancel()
        timer = null
        if (holding && isAttached) startTimer()
    }

    private fun startTimer() {
        timer = coroutineScope.launch {
            delay(timeoutMillis)
            endHold()
        }
    }

    // Reads the field when the hold ends, so the latest callback runs.
    private fun endHold() = onHoldEnd()
}

/** Longer than the usual key-repeat delay, shorter than a deliberate second press. */
const val UNSEEN_PRESS_HOLD_MILLIS: Long = 1_000L

private val NoOp: () -> Unit = {}
