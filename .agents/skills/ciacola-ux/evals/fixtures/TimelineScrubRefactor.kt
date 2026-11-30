package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Proposed simplification of timeline ruler scrub and track scroll handling. */
@Composable
fun SimplifiedTimelineSurface(
    scope: CoroutineScope,
    onSeekAnimaticImmediately: suspend (Int) -> Unit,
    onAutoFramePlayhead: (Int) -> Unit,
    onScrollHorizontally: (Float) -> Unit,
    onZoomAtX: (Float, Float) -> Unit,
    readPresentedSceneAndBeat: () -> Pair<Int, Int>,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    val rawMs = (change.position.x * 10f).toInt()
                    scope.launch {
                        onSeekAnimaticImmediately(rawMs)
                    }
                    onAutoFramePlayhead(rawMs)
                }
            },
    ) {
        // Each track row attaches its own wheel listener on Main pass
        Box(
            modifier = Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Main)
                        if (ev.type != PointerEventType.Scroll) continue
                        val c = ev.changes.firstOrNull() ?: continue
                        if (ev.keyboardModifiers.isAltPressed) {
                            onZoomAtX(c.scrollDelta.y, c.position.x)
                            c.consume()
                        } else if (c.scrollDelta.x != 0f) {
                            onScrollHorizontally(c.scrollDelta.x * 48f)
                            c.consume()
                        }
                    }
                }
            },
        ) {
            content()
        }
    }
}

fun reportCurrentLocation(
    presentedSceneIndex: Int,
    presentedFrameIndex: Int,
    activeDescriptorIsBoundaryStart: Boolean,
    activeDescriptorSceneIndex: Int,
    activeFraction: Float,
): Pair<Int, Int> {
    // Simplified: always trust presentedIndex directly.
    return presentedSceneIndex to presentedFrameIndex
}
