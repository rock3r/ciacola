package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

/**
 * Copies the arguments of a `rememberX` function to the fields of the object it remembers, once the
 * frame is applied and never while composing (#228).
 *
 * The object takes the arguments of its first composition in its constructor. After that, a field is
 * written only when its argument changes. So a value that a host sets on the field after the call, in
 * the same composition, is not replaced by an argument that did not change. That is how a field copy
 * in composition behaved too: the host's later write won.
 *
 * Call [write] for every field, in the same order, on every pass. Arguments are compared with
 * `equals`, which is identity for a lambda and the receiver and function for a function reference.
 */
class AppliedArguments internal constructor() {
    private val applied = ArrayList<Any?>()
    private var cursor = 0
    private var firstPass = true

    /** Writes [value] with [assign] when it differs from the argument that this field had last time. */
    fun <T> write(value: T, assign: (T) -> Unit) {
        val index = cursor++
        if (firstPass) {
            // The constructor already holds the first composition's arguments.
            applied += value
            return
        }
        if (applied[index] != value) {
            applied[index] = value
            assign(value)
        }
    }

    internal fun pass(block: AppliedArguments.() -> Unit) {
        cursor = 0
        block()
        check(firstPass || cursor == applied.size) { "Each pass must write the same fields in the same order" }
        firstPass = false
    }
}

/**
 * Runs [block] once each frame is applied, to copy the arguments that changed to their fields with
 * [AppliedArguments.write]. Pass the same [keys] as the `remember` that builds the object, so a new
 * object starts from its constructor again.
 */
@Composable
fun ApplyChangedArguments(vararg keys: Any?, block: AppliedArguments.() -> Unit) {
    val applied = remember(*keys) { AppliedArguments() }
    SideEffect { applied.pass(block) }
}
