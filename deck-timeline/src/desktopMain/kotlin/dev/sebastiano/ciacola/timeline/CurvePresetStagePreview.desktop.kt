package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Plays the animation behind [ref] once on stage after a curve preset was picked for it, so the new
 * curve's feel shows at once: a build plays its Build Step, a transition plays between its slides.
 * It is the effect pickers' play-on-choose ([chosenBuildPreview], [chosenTransitionPreview]), so it
 * never edits the document, adds an undo step or moves the playhead, and the stage shows the deck
 * as before when it ends. Returns whether a preview started: nothing plays for a specimen track or
 * a loop, or while the stage shows another slide.
 */
internal fun DocumentTimelineController.playPickedCurve(ref: DocumentTimelineTrackRef): Boolean = playPickedCurve(
    when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> chosenBuildPreview(ref.slideId, ref.nodeId, ref.buildIndex)
        is DocumentTimelineTrackRef.TransitionTrackBar -> chosenTransitionPreview(ref.fromSlideId, ref.toSlideId)
        is DocumentTimelineTrackRef.SpecimenTrackBar, is DocumentTimelineTrackRef.LoopTrackBar -> null
    },
)

/** As [playPickedCurve], for the transition from [fromSlideId] to [toSlideId] (its Curve and Phases sections). */
internal fun DocumentTimelineController.playPickedTransitionCurve(fromSlideId: String, toSlideId: String): Boolean =
    playPickedCurve(chosenTransitionPreview(fromSlideId, toSlideId))

private fun DocumentTimelineController.playPickedCurve(preview: StagePreview?): Boolean {
    if (preview == null || !preview.showsOn(currentPresentedSlideId)) return false
    stagePreview = preview
    return true
}

/**
 * Stops a play-once preview (a picker's play-on-choose) at once, so the stage shows the deck again.
 * With [only], it stops that preview and leaves a newer one playing. A hover preview stays: its
 * picker owns it. Returns whether a preview stopped.
 */
fun DocumentTimelineController.stopPlayOncePreview(only: StagePreview? = null): Boolean {
    val playing = stagePreview ?: return false
    if (!playing.once || (only != null && playing != only)) return false
    stagePreview = null
    return true
}

/** Where the stage rested when a play-once preview started: Studio stops the preview when it moves on. */
internal data class PlayOnceAnchor(val slideId: String?, val beatIndex: Int)

internal fun DocumentTimelineController.playOnceAnchor(): PlayOnceAnchor =
    PlayOnceAnchor(currentPresentedSlideId, currentPresentedBeatIndex)

/**
 * Whether the person moved on from [anchor] while a play-once preview played: the playhead went to
 * another Build Step or slide, playback started, or the ruler is being scrubbed.
 */
internal fun DocumentTimelineController.movedOnFrom(anchor: PlayOnceAnchor): Boolean =
    isPlaying || isScrubbingRuler || playOnceAnchor() != anchor

/**
 * Stops a play-once preview early when the person does something else: a mouse press in any Studio
 * window (on the stage, the timeline, the inspector or a menu), scrubbing, stepping or playing. A
 * new pick starts its own preview after the press that stopped the old one. Compose it next to the
 * stage's preview overlay.
 */
@Composable
fun StopPlayOncePreviewOnInterrupt(controller: DocumentTimelineController) {
    val preview = controller.stagePreview?.takeIf { it.once } ?: return
    DisposableEffect(controller, preview) {
        val listener = AWTEventListener { event ->
            if (event.id == MouseEvent.MOUSE_PRESSED) controller.stopPlayOncePreview(preview)
        }
        val toolkit = Toolkit.getDefaultToolkit()
        toolkit.addAWTEventListener(listener, AWTEvent.MOUSE_EVENT_MASK)
        onDispose { toolkit.removeAWTEventListener(listener) }
    }
    LaunchedEffect(controller, preview) {
        val anchor = controller.playOnceAnchor()
        snapshotFlow { controller.movedOnFrom(anchor) }.first { it }
        controller.stopPlayOncePreview(preview)
    }
}

/**
 * `true` while a play-once preview plays. It changes only when one starts or ends, so a picker's
 * hover previews never recompose the caller.
 */
@Composable
internal fun rememberPlayOncePreviewPlaying(controller: DocumentTimelineController): State<Boolean> =
    remember(controller) { derivedStateOf { controller.stagePreview?.once == true } }

/**
 * `Esc` ([StudioActions.Cancel]) stops a play-once preview. Pass [enabled] only while one plays (see
 * [rememberPlayOncePreviewPlaying]) and no text field has focus, so otherwise the next binding of the
 * Escape chain gets the key. Once per press, as in the stage's Escape chain: stopping the preview turns
 * this binding off, and a held Esc must not walk on and clear the selection.
 */
internal fun Modifier.playOncePreviewCancelBinding(controller: DocumentTimelineController, enabled: Boolean): Modifier =
    shortcut(StudioActions.Cancel, enabled = enabled, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
        controller.stopPlayOncePreview()
    }
