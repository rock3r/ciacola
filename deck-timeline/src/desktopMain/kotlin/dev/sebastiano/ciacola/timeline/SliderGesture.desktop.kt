package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.EditDrag
import dev.sebastiano.ciacola.ui.EditDrags
import dev.sebastiano.ciacola.ui.SliderKeys
import dev.sebastiano.ciacola.ui.endsKeyEditOnFocusLoss

/**
 * One slider drag as one edit transaction: [onChange] begins it on the first value change, and
 * [finish] commits it. A drag still open when the slider leaves composition or switches target is
 * committed too, so a collapsed section or a new selection never leaves the store mid-transaction.
 *
 * Esc or Undo can roll the transaction back while the button is still down ([EditDrags]). The rest
 * of that drag then changes nothing, and its release commits nothing.
 */
internal class SliderGesture(private val onBegin: State<() -> Unit>, private val onCommit: State<() -> Unit>) {
    private var drag: EditDrag? = null

    /** The slider's keys, once the slider has [endsWithKeyFocus]. */
    val keys: SliderKeys = SliderKeys()

    /**
     * Call from the slider's `onValueChange`, before applying the value. Returns `false` when the
     * drag was cancelled: the caller then drops the value.
     */
    fun onChange(): Boolean {
        val current = drag
        if (current != null) return !current.cancelled
        onBegin.value()
        drag = EditDrags.begin()
        return true
    }

    /** Call from the slider's `onValueChangeFinished`. */
    fun finish() {
        val current = drag ?: return
        drag = null
        EditDrags.end(current)
        if (!current.cancelled) onCommit.value()
    }
}

/**
 * Ends [gesture] when the slider or its window loses focus with a slider key still down. Every
 * slider with a [SliderGesture] needs it.
 */
internal fun Modifier.endsWithKeyFocus(gesture: SliderGesture): Modifier =
    endsKeyEditOnFocusLoss(gesture.keys, gesture::finish)

/** A [SliderGesture] for the slider editing [target]; a new [target] starts a new gesture. */
@Composable
internal fun rememberSliderGesture(target: Any?, onBegin: () -> Unit, onCommit: () -> Unit): SliderGesture {
    val latestBegin = rememberUpdatedState(onBegin)
    val latestCommit = rememberUpdatedState(onCommit)
    val gesture = remember(target) { SliderGesture(latestBegin, latestCommit) }
    DisposableEffect(gesture) { onDispose { gesture.finish() } }
    return gesture
}
