package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Holds the App Bar's layout from a press anywhere on this node until every button is up again.
 *
 * Without it, a deck check that finishes between mouse down and mouse up lays the bar out again, and
 * Compose drops the click: the pressed button moves away from the pointer, or the bar replaces it
 * with its other form, which never saw the press.
 *
 * It only watches: it consumes nothing. The press can start on any control, so put it on the whole bar.
 */
internal fun Modifier.holdAppBarLayoutWhilePressed(hold: AppBarLayoutHold): Modifier =
    this then HoldLayoutWhilePressedElement(hold)

private class HoldLayoutWhilePressedElement(private val hold: AppBarLayoutHold) :
    ModifierNodeElement<HoldLayoutWhilePressedNode>() {
    override fun create() = HoldLayoutWhilePressedNode(hold)

    override fun update(node: HoldLayoutWhilePressedNode) {
        node.updateHold(hold)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "holdAppBarLayoutWhilePressed"
    }

    override fun equals(other: Any?): Boolean = other is HoldLayoutWhilePressedElement && other.hold === hold

    override fun hashCode(): Int = System.identityHashCode(hold)
}

internal class HoldLayoutWhilePressedNode(private var hold: AppBarLayoutHold) : Modifier.Node(), PointerInputModifierNode {

    /** Whether this node has acquired [hold]. It acquires it once, however many buttons are down. */
    private var holding = false
    private var releaseJob: Job? = null

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        when (pass) {
            PointerEventPass.Initial -> if (pointerEvent.type == PointerEventType.Press) acquire()
            PointerEventPass.Main -> Unit
            // The click ran in the Main pass, so it has already asked for its popup.
            PointerEventPass.Final -> if (holding && pointerEvent.changes.none { it.pressed }) releaseAfterClick()
        }
    }

    override fun onCancelPointerInput() = release()

    override fun onDetach() = release()

    // A press on this node must reach whatever it reached before.
    override fun sharePointerInputWithSiblings(): Boolean = true

    fun updateHold(newHold: AppBarLayoutHold) {
        if (newHold === hold) return
        release()
        hold = newHold
    }

    private fun acquire() {
        releaseJob?.cancel()
        releaseJob = null
        if (holding) return
        holding = true
        hold.acquire()
    }

    /**
     * Releases once the click's own popup, if it opened one, holds the layout. A popup takes its hold
     * when it enters the composition, in the next frame. The first [withFrameNanos] can resume before
     * that frame composes, so this waits for the frame after it.
     */
    private fun releaseAfterClick() {
        if (releaseJob != null) return
        releaseJob = coroutineScope.launch {
            withFrameNanos {}
            withFrameNanos {}
            release()
        }
    }

    private fun release() {
        releaseJob?.cancel()
        releaseJob = null
        if (!holding) return
        holding = false
        hold.release()
    }
}
