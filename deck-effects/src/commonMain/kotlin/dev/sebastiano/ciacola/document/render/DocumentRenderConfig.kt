package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.AutoAdvanceController
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.drawnContainerPadding
import dev.sebastiano.ciacola.presenter.DeckSpeakerNotes
import dev.sebastiano.ciacola.presenter.SceneSpeakerNotes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Runtime rendering configuration for a `DeckDocument` mounted via [buildDocumentStoryboard] or
 * [rememberDocumentStoryboard].
 */
@Immutable
data class DocumentRenderConfig(
    val themeName: String? = null,
    val specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    val reducedMotion: Boolean? = null,
    val assetsRootDir: String? = null,
    val fontsDir: String? = null,
    /**
     * More folders that a declared font `src` loads from, searched before [fontsDir]. A Studio preview
     * that tries fonts from the app's font cache, before they are in the deck, sets it.
     */
    val extraFontDirs: List<String> = emptyList(),
    val defaultHoldMs: Long = 400L,
    val fontScale: Float = 1f,
    val baseDensity: Float = 2f,
    val isEditMode: Boolean = false,
    /** Whether this mount shows the deck's `motionBlur`. */
    val liveMotionBlur: Boolean = true,
    /** Show mode only: hovering an animated image reveals its progress bar and clicks seek it. */
    val clipScrubbing: Boolean = false,
    val keyboardController: DocumentKeyboardCaptureController? = null,
    val onNodeClick: ((slideId: String, nodeId: String) -> Unit)? = null,
    val onNodeDoubleClick: ((slideId: String, nodeId: String) -> Unit)? = null,
    val stageDecorator: ContentDecorator = ContentDecorator.None,
)

/** Active [DocumentRenderConfig] for the current document mount. */
val LocalDocumentRenderConfig = compositionLocalOf { DocumentRenderConfig() }

/** Active [DocumentKeyboardCaptureController] for the current document mount, if any. */
val LocalDocumentKeyboardController = compositionLocalOf<DocumentKeyboardCaptureController?> { null }

/** Converts a value in 1920x1080 document units into stage [Dp] under [density]. */
fun Double.toStageDp(density: Density): Dp = (this / density.density.toDouble()).dp

/** Converts a value in 1920x1080 document units into stage [Dp] under [density]. */
fun Float.toStageDp(density: Density): Dp = (this / density.density).dp

/** Converts a value in 1920x1080 document units into stage [TextUnit] (`sp`) under [density]. */
fun Double.toStageSp(density: Density): TextUnit = (this / density.density.toDouble()).sp

/** Converts a value in 1920x1080 document units into stage [TextUnit] (`sp`) under [density]. */
fun Float.toStageSp(density: Density): TextUnit = (this / density.density).sp

/**
 * Converts a [PaddingSpec] in document units into stage [PaddingValues] under [density]. A negative
 * side counts as 0, as in `deferredPadding`: [PaddingValues] throws for it.
 */
fun PaddingSpec.toPaddingValues(density: Density): PaddingValues = PaddingValues(
    start = left.coerceAtLeast(0.0).toStageDp(density),
    top = top.coerceAtLeast(0.0).toStageDp(density),
    end = right.coerceAtLeast(0.0).toStageDp(density),
    bottom = bottom.coerceAtLeast(0.0).toStageDp(density),
)

/** Combines two optional [PaddingSpec]s by summing each edge. A negative sum counts as 0, as it is drawn. */
fun combinePadding(a: PaddingSpec?, b: PaddingSpec?): PaddingSpec = drawnContainerPadding(a, b)

/**
 * Builds [DeckSpeakerNotes] from all non-skipped slides in [document], mapping each beat's `notes`
 * field to its 0-based beat index.
 */
fun buildDocumentSpeakerNotes(document: DeckDocument): DeckSpeakerNotes {
    val nonSkipped = document.slides.filterNot { it.skipped }
    if (nonSkipped.isEmpty()) return DeckSpeakerNotes.Empty
    val scenes = LinkedHashMap<Int, SceneSpeakerNotes>(nonSkipped.size)
    nonSkipped.forEachIndexed { sceneIdx, slide ->
        val beatNotes = LinkedHashMap<Int, String>()
        slide.beats.forEachIndexed { beatIdx, beat ->
            val text = beat.notes?.trim()
            if (!text.isNullOrEmpty()) {
                beatNotes[beatIdx] = text
            }
        }
        scenes[sceneIdx] = SceneSpeakerNotes(
            sceneIndex = sceneIdx,
            // Left empty without a title: the speaker then reads "Slide N", never the slide's id.
            title = slide.title.orEmpty(),
            slideNotes = beatNotes[0].orEmpty(),
            beatNotes = beatNotes,
        )
    }
    return DeckSpeakerNotes(scenes = scenes)
}

/**
 * Returns a `holdDurationForState` callback suitable for `StoryboardVideoExporter`.
 * Uses each beat's `autoAdvanceMs` when declared, falling back to [defaultHoldMs]. Nothing follows
 * the last beat of the deck, so it also holds for [defaultHoldMs] when its `autoAdvanceMs` is 0.
 */
fun holdDurationForState(
    session: RenderSession,
    defaultHoldMs: Long = 400L,
): (Storyboard.Index) -> Duration = { index ->
    val hold = session.holdDurationForState(index, defaultHoldMs = defaultHoldMs)
    val slides = session.nonSkippedSlides
    val endsDeck = index.sceneIndex == slides.lastIndex && index.frameIndex >= slides.last().beats.lastIndex
    if (endsDeck && hold == Duration.ZERO) defaultHoldMs.milliseconds else hold
}

/**
 * Composable bridge connecting an [Animatic] to [AutoAdvanceController].
 *
 * Fires `autoAdvanceMs` strictly when arriving at a resting beat via forward navigation (`next > prev`
 * in storyboard order and immediately adjacent, never on initial mount, backward travel, jump, or
 * scrub) and cancels any pending timer immediately upon any other navigation or disposal.
 *
 * While [isHeld] is `true` (the screen is blanked) the timer waits, and starts again afterwards.
 */
@Composable
fun AutoAdvanceEffect(
    animatic: Animatic,
    session: RenderSession,
    enabled: Boolean = true,
    isScrubbing: Boolean = false,
    controller: AutoAdvanceController? = null,
    isHeld: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    // Remembered on every pass, built only when no controller is passed in.
    val ownController = remember(scope, animatic) {
        lazy {
            AutoAdvanceController(
                scope = scope,
                onAdvanceForward = {
                    animatic.advance(AdvanceDirection.Forward)
                },
            )
        }
    }
    val effectiveController = controller ?: ownController.value

    val latestScrubbing by rememberUpdatedState(isScrubbing)

    SideEffect {
        effectiveController.isScrubbing = isScrubbing || !enabled
        effectiveController.isHeld = isHeld
    }

    DisposableEffect(effectiveController) {
        onDispose {
            effectiveController.cancelPending()
        }
    }

    // A change of the deck's slides or steps builds a new animatic on the slide that was shown. The show
    // then goes on: a wait that ran there, or a step on its way there, still leads to the next step.
    val lastRun = remember(session) { AutoAdvanceRun() }
    val tracker = remember(animatic) {
        Snapshot.withoutReadObservation {
            val slideIds = session.nonSkippedSlides.map { it.id }
            val awaited = if (enabled) lastRun.awaitedSlideId() else null
            AutoAdvanceArrivalTracker(
                initialScrubEpoch = animatic.scrubEpoch,
                slideIds = slideIds,
                resumedSlideId = awaited?.takeIf { it == slideIds.getOrNull(animatic.currentIndex.sceneIndex) },
            )
        }
    }
    SideEffect {
        lastRun.tracker = tracker
        lastRun.controller = effectiveController
    }

    LaunchedEffect(animatic, session, effectiveController, enabled) {
        if (!enabled) {
            effectiveController.cancelPending()
            return@LaunchedEffect
        }
        snapshotFlow {
            AutoAdvanceObservation(
                cur = animatic.currentIndex,
                tgt = animatic.targetIndex,
                fromIdx = animatic.activeFromStateIndex,
                toIdx = animatic.activeToStateIndex,
                settling = animatic.scrubSettling,
                scrubEpoch = animatic.scrubEpoch,
                activeFraction = animatic.activeFraction,
                scrubbing = latestScrubbing,
            )
        }
            .distinctUntilChanged()
            .collect { obs -> tracker.observe(obs, session.document, effectiveController) }
    }
}

/** The tracker and the controller that ran last in an [AutoAdvanceEffect], for the ones that replace them. */
private class AutoAdvanceRun {
    var tracker: AutoAdvanceArrivalTracker? = null
    var controller: AutoAdvanceController? = null

    fun awaitedSlideId(): String? = controller?.let { tracker?.awaitedSlideId(it) }
}

/**
 * Decides, from successive [AutoAdvanceObservation]s of an animatic, when a beat was reached at rest
 * by one immediate forward step, and drives [AutoAdvanceController] accordingly: it schedules the
 * beat's `autoAdvanceMs` on such an arrival and cancels the pending timer on any other navigation.
 *
 * @param slideIds The slides that play, in order. They do not change while one animatic plays.
 * @param resumedSlideId The slide whose wait the previous tracker left, when the animatic starts on it.
 *   Its first rest then counts as an arrival, and the whole time of its step runs again.
 */
internal class AutoAdvanceArrivalTracker(
    initialScrubEpoch: Int,
    private val slideIds: List<String> = emptyList(),
    private var resumedSlideId: String? = null,
) {
    private var previousRest: Storyboard.Index? = null
    private var lastScrubEpoch: Int = initialScrubEpoch
    private var sawForwardPlayback = false
    private var sawNonForwardOrJump = false
    private var prevLiveFraction = -1f

    /** The state index the animatic rested on when [previousRest] was recorded. */
    private var restStateIndex = -1

    /**
     * The last beat a forward press aimed at since [previousRest]. A press that lands while the
     * previous step still plays moves the target on by one beat without a rest in between (#534).
     */
    private var lastForwardTarget: Storyboard.Index? = null

    /** The state the last forward segment seen was heading to, and the beat it was aimed at. */
    private var headingStateIndex = -1
    private var headingTarget: Storyboard.Index? = null

    /** The slide where a timed step waits in [controller], or that a forward step heads for, if any. */
    fun awaitedSlideId(controller: AutoAdvanceController): String? {
        resumedSlideId?.let { return it }
        val step = when {
            sawNonForwardOrJump -> null
            sawForwardPlayback -> lastForwardTarget
            controller.isWaiting -> previousRest
            else -> null
        }
        return step?.let { slideIds.getOrNull(it.sceneIndex) }
    }

    fun observe(obs: AutoAdvanceObservation, document: DeckDocument, controller: AutoAdvanceController) {
        val resumes = resumedSlideId != null
        resumedSlideId = null
        if (obs.scrubbing || obs.scrubEpoch != lastScrubEpoch) {
            lastScrubEpoch = obs.scrubEpoch
            sawForwardPlayback = false
            sawNonForwardOrJump = true
            prevLiveFraction = -1f
            controller.onOtherNavigation()
        }
        if (obs.cur != obs.tgt) {
            controller.cancelPending()
            if (obs.tgt < obs.cur) {
                sawForwardPlayback = false
                sawNonForwardOrJump = true
                prevLiveFraction = -1f
            } else if (
                (obs.fromIdx == obs.toIdx && obs.fromIdx != restStateIndex && !isPressDuringForwardStep(obs)) ||
                (obs.settling && obs.activeFraction > 0.001f)
            ) {
                // `jumpTo(...)` and in-place seeks land with the segment already on another state
                // (`fromIdx == toIdx`, away from where the animatic rested), or freeze at a non-zero
                // fraction. A forward step that waits for a live frame before it starts is first seen
                // with its new target and the segment still on the resting state (#416), or on the
                // state the step it was pressed during was heading to (#534): not a jump.
                sawForwardPlayback = false
                sawNonForwardOrJump = true
                prevLiveFraction = -1f
            } else if (obs.toIdx > obs.fromIdx && !sawNonForwardOrJump) {
                val from = lastForwardTarget
                if (obs.tgt != from) {
                    lastForwardTarget = obs.tgt.takeIf { from != null && isImmediateForwardStep(document, from, obs.tgt) }
                }
                // A new segment starts again at 0, also in the middle of one step (a slide's transition,
                // then its first build). Only a drop within one segment is a reversal.
                if (obs.toIdx != headingStateIndex) prevLiveFraction = -1f
                headingStateIndex = obs.toIdx
                headingTarget = obs.tgt
                if (!obs.settling && prevLiveFraction >= 0f && obs.activeFraction < prevLiveFraction - 0.001f) {
                    // Mid-flight backward drag or reversal within the active segment.
                    sawForwardPlayback = false
                    sawNonForwardOrJump = true
                } else {
                    sawForwardPlayback = true
                    if (!obs.settling) {
                        prevLiveFraction = obs.activeFraction
                    }
                }
            }
        } else {
            val prev = previousRest
            // The same resting beat seen again with no navigation, jump or scrub since: the
            // effect restarted or an unrelated value changed. Its pending timer still stands (#416).
            if (prev == obs.cur && !sawForwardPlayback && !sawNonForwardOrJump && !obs.settling && !obs.scrubbing) {
                return
            }
            val steppedForward = prev != null &&
                obs.cur > prev &&
                sawForwardPlayback &&
                lastForwardTarget == obs.cur
            val arrivedForward = (resumes || steppedForward) && !sawNonForwardOrJump && !obs.scrubbing
            previousRest = obs.cur
            restStateIndex = obs.fromIdx
            lastForwardTarget = obs.cur
            headingStateIndex = -1
            headingTarget = null
            sawForwardPlayback = false
            sawNonForwardOrJump = false
            prevLiveFraction = -1f
            if (arrivedForward) {
                val nonSkipped = document.slides.filterNot { it.skipped }
                val slide = nonSkipped.getOrNull(obs.cur.sceneIndex)
                val autoMs = slide?.beats?.getOrNull(obs.cur.frameIndex)?.autoAdvanceMs
                if (autoMs != null) {
                    controller.onForwardAdvanceArrived(autoMs)
                } else {
                    controller.cancelPending()
                }
            } else {
                controller.cancelPending()
            }
        }
    }

    /**
     * A press while a forward step plays waits for a live frame on the state that step was heading to,
     * with the target moved one beat further. A seek that lands there keeps the target where it was.
     */
    private fun isPressDuringForwardStep(obs: AutoAdvanceObservation): Boolean =
        obs.fromIdx == headingStateIndex && headingTarget?.let { obs.tgt > it } == true
}

internal data class AutoAdvanceObservation(
    val cur: Storyboard.Index,
    val tgt: Storyboard.Index,
    val fromIdx: Int,
    val toIdx: Int,
    val settling: Boolean,
    val scrubEpoch: Int,
    val activeFraction: Float,
    val scrubbing: Boolean,
)

private fun isImmediateForwardStep(
    document: DeckDocument,
    prev: Storyboard.Index,
    cur: Storyboard.Index,
): Boolean {
    if (cur.sceneIndex == prev.sceneIndex) {
        return cur.frameIndex == prev.frameIndex + 1
    }
    if (cur.sceneIndex == prev.sceneIndex + 1 && cur.frameIndex == 0) {
        val nonSkipped = document.slides.filterNot { it.skipped }
        val prevSlide = nonSkipped.getOrNull(prev.sceneIndex) ?: return false
        val prevLastBeat = prevSlide.beats.lastIndex.coerceAtLeast(0)
        return prev.frameIndex >= prevLastBeat
    }
    return false
}
