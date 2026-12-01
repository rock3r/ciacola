package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * One slider drag as one edit transaction: [onChange] begins it on the first value change, and
 * [finish] commits it. A drag still open when the slider leaves composition or switches target is
 * committed too, so a collapsed section or a new selection never leaves the store mid-transaction.
 */
internal class SliderGesture(private val onBegin: State<() -> Unit>, private val onCommit: State<() -> Unit>) {
    private var active = false

    /** Call from the slider's `onValueChange`, before applying the value. */
    fun onChange() {
        if (!active) {
            active = true
            onBegin.value()
        }
    }

    /** Call from the slider's `onValueChangeFinished`. */
    fun finish() {
        if (active) {
            active = false
            onCommit.value()
        }
    }
}

/** A [SliderGesture] for the slider editing [target]; a new [target] starts a new gesture. */
@Composable
internal fun rememberSliderGesture(target: Any?, onBegin: () -> Unit, onCommit: () -> Unit): SliderGesture {
    val latestBegin = rememberUpdatedState(onBegin)
    val latestCommit = rememberUpdatedState(onCommit)
    val gesture = remember(target) { SliderGesture(latestBegin, latestCommit) }
    DisposableEffect(gesture) { onDispose { gesture.finish() } }
    return gesture
}
