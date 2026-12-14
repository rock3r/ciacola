@file:OptIn(ExperimentalJewelApi::class, InternalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import java.util.concurrent.atomic.AtomicLong
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ActionPresentationOverride
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.RawKeyClaimNode
import org.jetbrains.jewel.foundation.shortcut.ShortcutBindingNode
import org.jetbrains.jewel.foundation.shortcut.ShortcutRegistrarNode
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

/**
 * One keymap binding whose enablement comes from Compose state that a `Modifier.Node` reads, not
 * from the composition that applies it. Apply it with [observedShortcut].
 *
 * A spec is a fixed description: keep each one in a `val`, so the elements that use it compare
 * equal across recompositions. Everything that changes goes in the inputs [I], which should
 * compare by value (a data class of controllers, flags and stable lambdas).
 *
 * @param enabled whether the binding takes its key now. The node reads it inside `observeReads`, so
 *   it is evaluated again when a snapshot state it read changes, when the inputs change, and when
 *   the binding's subtree gains focus. It must only read state and must not write any.
 * @param blocksOuterBindings whether a disabled binding hides the outer bindings of its action.
 * @param onInvoke runs the action. It runs on the UI thread while the key is dispatched, with the
 *   node as receiver, so it can read composition locals with `currentValueOf`.
 */
class ObservedShortcut<in I>(
    val action: JewelAction,
    val repeatPolicy: ShortcutRepeatPolicy = ShortcutRepeatPolicy.RepeatWhileHeld,
    val blocksOuterBindings: (I) -> Boolean = { false },
    val enabled: (I) -> Boolean,
    val onInvoke: CompositionLocalConsumerModifierNode.(I) -> Unit,
)

/**
 * A raw key claim (`claimKeyEvent`) whose enablement comes from Compose state that a
 * `Modifier.Node` reads, like [ObservedShortcut]. Apply it with [observedKeyClaim].
 */
class ObservedKeyClaim<in I>(
    val enabled: (I) -> Boolean,
    val matches: (I, KeyEvent) -> Boolean,
    val onKeyEvent: (I, KeyEvent) -> Unit,
)

/**
 * Binds [spec] with [inputs]. The binding is one Jewel binding node, so it nests like
 * `Modifier.shortcut`: bindings applied later in the chain are nearer to the focus and win. A
 * recomposition with equal inputs makes an equal element, so the node is kept and not updated.
 * Like any binding, it must come before `focusable()` in the modifier chain.
 */
fun <I : Any> Modifier.observedShortcut(spec: ObservedShortcut<I>, inputs: I): Modifier =
    this then ObservedShortcutElement(spec, inputs)

/** Binds every spec in [specs] with [inputs], outermost first. */
fun <I : Any> Modifier.observedShortcuts(specs: List<ObservedShortcut<I>>, inputs: I): Modifier =
    specs.fold(this) { modifier, spec -> modifier.observedShortcut(spec, inputs) }

/** Applies [spec] with [inputs]; see [observedShortcut]. */
fun <I : Any> Modifier.observedKeyClaim(spec: ObservedKeyClaim<I>, inputs: I): Modifier =
    this then ObservedKeyClaimElement(spec, inputs)

/**
 * The number of observed shortcut and key claim nodes created in this process. Tests use it to
 * check that a recomposition with equal inputs keeps the nodes it already has.
 */
object ObservedShortcutNodes {
    private val created = AtomicLong()

    /** How many nodes [observedShortcut], [observedKeyClaim] and `holdKeyAfterUnseenPress` created. */
    val createdCount: Long get() = created.get()

    internal fun onCreated() {
        created.incrementAndGet()
    }
}

private class ObservedShortcutElement<I : Any>(
    private val spec: ObservedShortcut<I>,
    private val inputs: I,
) : ModifierNodeElement<ObservedShortcutNode<I>>() {
    override fun create() = ObservedShortcutNode(spec, inputs)

    override fun update(node: ObservedShortcutNode<I>) = node.update(spec, inputs)

    override fun InspectorInfo.inspectableProperties() {
        name = "observedShortcut"
        properties["action"] = spec.action.id.value
        properties["inputs"] = inputs
    }

    override fun equals(other: Any?): Boolean =
        other is ObservedShortcutElement<*> && other.spec === spec && other.inputs == inputs

    override fun hashCode(): Int = 31 * System.identityHashCode(spec) + inputs.hashCode()
}

/**
 * The base of the observed nodes: it owns one Jewel registrar node as a delegate and keeps that
 * node's enablement in step with the state [refresh] reads.
 *
 * It forwards focus events to the delegate itself, so it can refresh first: the binding registers
 * with the shortcut root on focus gain, and it then holds the current enablement, even if a value
 * the last refresh read was not snapshot state.
 */
private abstract class ObservedRegistrarNode<R : ShortcutRegistrarNode> :
    DelegatingNode(),
    ObserverModifierNode,
    FocusEventModifierNode,
    CompositionLocalConsumerModifierNode {
    abstract val registrar: R

    override val shouldAutoInvalidate: Boolean get() = false

    init {
        ObservedShortcutNodes.onCreated()
    }

    override fun onAttach() = refresh()

    override fun onObservedReadsChanged() = refresh()

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.hasFocus && !registrar.hasFocus && isAttached) refresh()
        registrar.onFocusEvent(focusState)
    }

    fun refresh() {
        if (!isAttached) return
        observeReads { apply() }
    }

    /** Reads the state the delegate depends on and copies it over. Runs inside `observeReads`. */
    abstract fun apply()
}

private class ObservedShortcutNode<I : Any>(
    private var spec: ObservedShortcut<I>,
    private var inputs: I,
) : ObservedRegistrarNode<ShortcutBindingNode>(), SemanticsModifierNode {
    override val registrar: ShortcutBindingNode = delegate(
        ShortcutBindingNode(
            action = spec.action,
            enabled = false,
            blocksOuterBindings = false,
            repeatPolicy = spec.repeatPolicy,
            presentationOverride = ActionPresentationOverride.Empty,
            onInvoke = { runAction() },
        ),
    )

    // Reads the fields when the key arrives, not the constructor's arguments.
    private fun runAction() = spec.onInvoke(this, inputs)

    // Publishes the bound action like Modifier.shortcut does, for UI tests and tooling.
    override fun SemanticsPropertyReceiver.applySemantics() = with(registrar) { applySemantics() }

    fun update(spec: ObservedShortcut<I>, inputs: I) {
        val actionChanged = spec.action != this.spec.action
        this.spec = spec
        this.inputs = inputs
        registrar.action = spec.action
        registrar.repeatPolicy = spec.repeatPolicy
        if (actionChanged) invalidateSemantics()
        refresh()
    }

    override fun apply() {
        val enabled = spec.enabled(inputs)
        val blocks = spec.blocksOuterBindings(inputs)
        if (enabled == registrar.enabled && blocks == registrar.blocksOuterBindings) return
        registrar.enabled = enabled
        registrar.blocksOuterBindings = blocks
        // Enablement feeds the sampled presentation of every control bound to the action.
        registrar.onBindingChanged()
    }
}

private class ObservedKeyClaimElement<I : Any>(
    private val spec: ObservedKeyClaim<I>,
    private val inputs: I,
) : ModifierNodeElement<ObservedKeyClaimNode<I>>() {
    override fun create() = ObservedKeyClaimNode(spec, inputs)

    override fun update(node: ObservedKeyClaimNode<I>) = node.update(spec, inputs)

    override fun InspectorInfo.inspectableProperties() {
        name = "observedKeyClaim"
        properties["inputs"] = inputs
    }

    override fun equals(other: Any?): Boolean =
        other is ObservedKeyClaimElement<*> && other.spec === spec && other.inputs == inputs

    override fun hashCode(): Int = 31 * System.identityHashCode(spec) + inputs.hashCode()
}

private class ObservedKeyClaimNode<I : Any>(
    private var spec: ObservedKeyClaim<I>,
    private var inputs: I,
) : ObservedRegistrarNode<RawKeyClaimNode>() {
    override val registrar: RawKeyClaimNode = delegate(
        RawKeyClaimNode(
            matcher = { event -> matches(event) },
            enabled = false,
            onKeyEvent = { event -> onKeyEvent(event) },
        ),
    )

    private fun matches(event: KeyEvent) = spec.matches(inputs, event)

    private fun onKeyEvent(event: KeyEvent) = spec.onKeyEvent(inputs, event)

    fun update(spec: ObservedKeyClaim<I>, inputs: I) {
        this.spec = spec
        this.inputs = inputs
        refresh()
    }

    override fun apply() {
        registrar.enabled = spec.enabled(inputs)
    }
}
