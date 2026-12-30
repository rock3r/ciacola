package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.render.DocumentImageReloads
import dev.sebastiano.ciacola.presenter.PresentScreenMemory
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.LocalAwtWindow
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.studio.AppBarButton
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.StudioMotionValues
import dev.sebastiano.ciacola.ui.shortcut.TooltipAboveComponent
import kotlin.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.HorizontalProgressBar
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.styling.TooltipMetrics
import org.jetbrains.jewel.ui.component.styling.TooltipStyle
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.popupContainerStyle
import org.jetbrains.jewel.ui.theme.tooltipStyle
import org.slf4j.LoggerFactory

/** Frames drawn at each sampled point, so the point is recorded and flushed to the GPU at least once. */
private const val FRAMES_PER_POINT = 2

/**
 * Frames drawn at each sampled point when the window renders in software. There is no GPU to flush
 * and no shader to compile, and the first frame after a seek already composes, lays out and draws
 * the point. A second frame only rasterises the same picture again, and in software that is the
 * most expensive part of a frame: the whole window is drawn on the CPU.
 */
private const val SOFTWARE_FRAMES_PER_POINT = 1

/** How many frames the warm-up waits at each point with the window's render API, by its name. */
internal fun warmUpFramesPerPoint(renderApi: String): Int =
    if (renderApi.startsWith("SOFTWARE")) SOFTWARE_FRAMES_PER_POINT else FRAMES_PER_POINT

/** Pause between units, so Studio frames always get the event thread between warm-up frames. */
private const val UNIT_GAP_MS = 40L

/** Wait after the deck loads before the first pass, so loading the deck stays fast. */
private const val FIRST_PASS_DELAY_MS = 1_000L

/** Studio must stay unedited this long before a pass re-warms the changed segments. */
private const val IDLE_AFTER_EDIT_MS = 2_000L

/** How long "Presentation ready" stays in the Studio notice, unless it is dismissed first. */
internal const val READY_NOTICE_MS = 2_000L

/** How often the warm-up checks that the frames it waits for still come. */
private const val WATCH_POLL_MS = 100L

/**
 * Space between the notice frame and its content. Jewel's popup content padding is zero, and each
 * Ciacola popup sets its own inset inside it; this is the one the notice always had.
 */
private val NOTICE_INSET = 12.dp

/** Width to height of the preview box; the slide is letterboxed inside it. */
private const val PREVIEW_ASPECT = 16f / 9f

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.WarmUp")

/**
 * The background presentation warm-up of one Story window: its [controller], plus what the Studio
 * shell shows for it ([PresentationWarmUpNotice], with its live preview).
 */
@Stable
class PresentationWarmUp internal constructor(
    val controller: PresentationWarmUpController,
    internal val storyboard: @Composable () -> Storyboard,
) {
    /**
     * The slide the warm-up draws, recorded at the presenting size while the work runs, for
     * [PresentationWarmUpStageUnderlay]. `null` when nothing is drawn.
     */
    internal var stageLayer: GraphicsLayer? by mutableStateOf(null)

    /** The presenting sizes [stageLayer] is recorded at. */
    internal var stageSize: PresentationStageSize? by mutableStateOf(null)

    /**
     * Where Present would show the slides now (see [presentationStageFor]), or `null` when no screen is
     * known. The warm-up draws at this size.
     */
    internal var presentingStage: PresentationStageSize? by mutableStateOf(null)
}

/**
 * Warms the deck in the background while it is open in Studio.
 *
 * The warm-up draws every beat and every slide transition at fixed points, with its own animatic and
 * render session ([warmStoryboard]), so nothing it does reaches the live stage. It draws each point
 * at the size the slides have while presenting, hidden under the Studio stage
 * ([PresentationWarmUpStageUnderlay]), and shows it small in the preview of the Studio notice
 * ([PresentationWarmUpPreview]). That warms the work shared by the
 * whole process (class loading and compiled code, text and image caches) and the GPU context of the
 * Studio window, which is also the window that presents. It runs at low priority: one point at a
 * time with a pause between units, and only while Studio is visible. Mouse and key input do not hold
 * it. The [PresentationWarmUpController.holdPolicy] may add a hold from the Studio [mode], from
 * whether an element is selected ([hasSelection]), or from whether an undoable gesture is open
 * ([gestureActive]). The default policy adds none. The warm-up stops a unit part-way when a hold
 * starts.
 *
 * The first pass starts shortly after the deck loads. An edit ([contentVersion] changes) or an image
 * reloaded from disk holds the work at once. Once Studio has been idle for a moment, a new plan queues
 * only the units whose slides changed: the units already drawn stay drawn, and the progress keeps
 * counting them. [presenting] holds the work: Present never waits for it.
 *
 * [deckSession] identifies the opened deck. A new one shows the notice again if the author closed it
 * in the previous deck.
 *
 * [sceneKey] gives everything that decides how a slide by scene index looks (see
 * [presentationWarmUpSceneKey]), so the warm-up can tell which units changed.
 *
 * [presentScreenMemory] is the remembered Present screen choice. With it, the warm-up draws for the
 * screen and scale that Present will use (see [presentationStageFor]). When that screen changes, every
 * unit is drawn again for the new one.
 */
@Composable
fun rememberPresentationWarmUp(
    animatic: Animatic,
    enabled: Boolean,
    presenting: Boolean,
    contentVersion: Any?,
    sceneKey: (sceneIndex: Int) -> Any?,
    mode: () -> StudioMode,
    hasSelection: () -> Boolean,
    gestureActive: () -> Boolean,
    warmStoryboard: @Composable () -> Storyboard,
    presentScreenMemory: PresentScreenMemory? = null,
    deckSession: Any? = null,
): PresentationWarmUp {
    val controller = remember { PresentationWarmUpController() }
    val latestAnimatic by rememberUpdatedState(animatic)
    val latestSceneKey by rememberUpdatedState(sceneKey)
    val latestMode by rememberUpdatedState(mode)
    val latestHasSelection by rememberUpdatedState(hasSelection)
    val latestGestureActive by rememberUpdatedState(gestureActive)
    val latestStoryboard by rememberUpdatedState(warmStoryboard)

    SideEffect { controller.presenting = presenting }
    // Read again while the warm-up is on, so a screen plugged in, removed or changed moves it there.
    val presentingStage = if (enabled) rememberPresentationStageSize(animatic.storyboard.format.size, presentScreenMemory) else null

    LaunchedEffect(controller) {
        snapshotFlow { controller.holdPolicy.holds(latestMode(), { latestHasSelection() }, { latestGestureActive() }) }
            .collect { controller.heldByPolicy = it }
    }

    // A new presenting screen or scale needs other GPU programs: it requeues every unit, like an edit.
    LaunchedEffect(controller, enabled, animatic, contentVersion, DocumentImageReloads.count, presentingStage) {
        if (!enabled) {
            controller.reset()
            return@LaunchedEffect
        }
        val firstPass = controller.phase == WarmUpPhase.Idle
        // The queued units may describe slides that changed: draw nothing until the new plan is in.
        controller.onContentChanged()
        delay(if (firstPass) FIRST_PASS_DELAY_MS else IDLE_AFTER_EDIT_MS)
        snapshotFlow { controller.heldByPolicy || controller.presenting }.first { !it }
        val live = latestAnimatic
        val states = live.stateDescriptors
        val current = live.currentIndex
        val startState = states.indexOfFirst {
            it.sceneIndex == current.sceneIndex && it.frameIndex == current.frameIndex
        }.coerceAtLeast(0)
        val sceneKeyForStage: (Int) -> Any? = { sceneIndex -> latestSceneKey(sceneIndex) to presentingStage }
        val plan = PresentationWarmUpPlanner.plan(states, startState = startState, sceneKey = sceneKeyForStage)
        val scheduled = controller.schedule(plan)
        log.info(
            "Presentation warm-up scheduled: {} of {} units to draw, {} kept warm, {} requeued by edits",
            scheduled.queued,
            scheduled.total,
            scheduled.kept,
            scheduled.changed,
        )
    }

    // After the effect above, which first holds the units that are still queued for the previous deck.
    LaunchedEffect(controller, deckSession) { controller.onDeckOpened() }

    val warmUp = remember(controller) { PresentationWarmUp(controller) { latestStoryboard() } }
    SideEffect { warmUp.presentingStage = presentingStage }
    return warmUp
}

/**
 * The live preview in the Studio notice, and the place where the warm-up composes its slides. It
 * shows the slide the warm-up is drawing, small, and draws nothing while the work is held. The slide
 * is laid out and recorded at the presenting size ([WarmUpStage]), so the GPU also compiles the
 * programs that a full-screen slide needs.
 *
 * The warm-up draws here, in the Studio window, and not in a separate hidden window, because the
 * Studio window is also the window that presents: each window has its own GPU context, so drawing
 * here warms the context that Present uses. It also means the warm-up gets frames only while Studio
 * is visible. [WarmUpSurfaceWatch] notices when Studio is minimised, covered or on another Space,
 * and pauses the work until frames come back.
 *
 * For the same reason the notice frame around this preview is not a Jewel `PopupContainer`: a popup is
 * its own native window, so the notice only takes Jewel's popup style ([warmUpNoticeFrame]).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PresentationWarmUpPreview(warmUp: PresentationWarmUp, modifier: Modifier = Modifier) {
    val controller = warmUp.controller
    val watch = remember(controller) {
        WarmUpSurfaceWatch(onHiddenChanged = { hidden ->
            controller.surfaceHidden = hidden
            log.info("Presentation warm-up {}", if (hidden) "paused: Studio is not visible" else "resumed: Studio is visible")
        })
    }
    val window = LocalAwtWindow.current
    DisposableEffect(window, watch) {
        val stop = window?.watchWarmUpSurface(watch)
        onDispose {
            stop?.invoke()
            controller.surfaceHidden = false
        }
    }
    // Asks for frames while they are too slow, only to notice when they are back to normal.
    if (watch.stalled && !watch.windowHidden) {
        LaunchedEffect(watch) {
            while (true) withFrameNanos { watch.onFrame(System.nanoTime()) }
        }
    }
    // Notices frames that stopped while the warm-up waits for one.
    LaunchedEffect(watch) {
        while (true) {
            delay(WATCH_POLL_MS)
            watch.check(System.nanoTime())
        }
    }
    val colors = JewelTheme.globalColors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(PREVIEW_ASPECT)
            .clipToBounds()
            .border(1.dp, colors.borders.normal)
            .testTag("ciacola-warmup-preview"),
    ) {
        val renderApi = (window as? ComposeWindow)?.let { composeWindow -> { composeWindow.renderApi.name } } ?: { "unknown" }
        PresentationWarmUpIsolation { WarmUpRunner(warmUp, warmUp.storyboard(), watch, renderApi) }
    }
}

/**
 * Draws the deck with its own animatic, one sampled point after the other. Each point is a fixed
 * fraction of a segment, not a moment of real time.
 */
@Composable
private fun WarmUpRunner(
    warmUp: PresentationWarmUp,
    storyboard: Storyboard,
    watch: WarmUpSurfaceWatch,
    renderApi: () -> String,
) {
    val controller = warmUp.controller
    val provider = remember(storyboard) { { storyboard } }
    val warm = rememberAnimatic(storyboard = provider)
    val stageLayer = rememberGraphicsLayer()
    val stageSize = warmUp.presentingStage
    DisposableEffect(warmUp, stageLayer, stageSize) {
        warmUp.stageLayer = stageLayer.takeIf { stageSize != null }
        warmUp.stageSize = stageSize
        onDispose {
            if (warmUp.stageLayer === stageLayer) {
                warmUp.stageLayer = null
                warmUp.stageSize = null
            }
        }
    }
    // A hold removes the stage, so renderers with their own frame loop (particles) stop too. The loop
    // below then waits in awaitCanRun, and seeks again once the stage is back. A unit that a hold
    // stopped part-way goes on from its next point.
    WarmUpContentWhileRunning(controller) {
        if (stageSize != null) {
            WarmUpStage(stageLayer, stageSize) { Easel(warm, modifier = Modifier.fillMaxSize()) }
        } else {
            Easel(warm, modifier = Modifier.fillMaxSize())
        }
    }
    LaunchedEffect(warm, controller, watch) {
        var activeTotal = 0L
        val startedAt = System.nanoTime()
        var drawn = 0
        val timing = WarmUpTiming()
        while (controller.awaitCanRun()) {
            val unit = controller.nextUnit ?: break
            val t0 = System.nanoTime()
            val paused0 = watch.pausedNanos(t0)
            timing.beginUnit()
            watch.beginFrames(t0)
            val firstPoint = controller.resumePoint(unit)
            // Read per unit: the window may fall back to another render API after it opens.
            val framesPerPoint = warmUpFramesPerPoint(renderApi())
            val nextPoint = try {
                if (unit.segment >= warm.stateDescriptors.size) {
                    unit.fractions.size
                } else {
                    drawWarmUpPoints(
                        fractions = unit.fractions,
                        framesPerPoint = framesPerPoint,
                        canContinue = { controller.canRun && controller.nextUnit == unit },
                        seek = { fraction -> warm.seekToSegment(unit.segment, fraction, rebuildScene = false) },
                        awaitFrame = {
                            withFrameNanos { watch.onFrame(System.nanoTime()) }
                            timing.frames++
                        },
                        firstPoint = firstPoint,
                    )
                }
            } finally {
                watch.endFrames()
            }
            // Only the time Studio was visible is work: a pause while it was hidden never counts.
            val active = watch.activeNanos(t0, paused0, System.nanoTime())
            timing.endUnit(unit, active)
            if (nextPoint < unit.fractions.size) {
                // Held part-way (the user started to drag, type, edit or present, or Studio is not
                // visible): keep the points drawn so far, and go on from the next one later.
                controller.pauseUnit(unit, nextPoint, active)
                continue
            }
            activeTotal += active
            drawn++
            controller.completeUnit(unit, active)
            if (controller.phase == WarmUpPhase.Ready) {
                // Log now: Ready removes the notice and this preview, which cancels the loop.
                log.info(
                    "Presentation warm-up finished: {} units, {} ms active, {} ms in all",
                    drawn,
                    activeTotal / 1_000_000L,
                    (System.nanoTime() - startedAt) / 1_000_000L,
                )
                timing.log(log, renderApi())
                break
            }
            delay(UNIT_GAP_MS)
        }
    }
}

/**
 * The small Studio notice: what the warm-up is doing, a live preview of the slide it draws, how far
 * it got, Pause/Resume and Present Now. When the whole deck is drawn it says "Presentation ready"
 * for [PresentationWarmUpController.readyNoticeMillis], or until its close button is clicked, then goes away. It is never shown
 * while presenting. The close button of the working panel ([onClose]) closes the notice and stops the
 * warm-up ([PresentationWarmUpController.dismiss]). On a small stage ([compact]) the notice is narrower,
 * with a small preview beside its title. Its frame uses Jewel's popup style ([warmUpNoticeFrame]), whose
 * shadow sets it apart from the stage and panels under it. [dragHandle] goes on its title, the part the user drags
 * it by (see [PresentationWarmUpNoticeLayer]).
 *
 * The notice changes calmly, as IntelliJ's background-task notices do: it fades in and out, and the
 * full panel shrinks to the "Presentation ready" row while one fades into the other, with no bounce
 * ([LocalStudioMotion]: [StudioMotionValues.quick] for opacity, [NOTICE_RESIZE_MS] for the size).
 * With Reduce motion on, each change takes one frame. The layer keeps the notice's top-left corner
 * in place while it shrinks.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PresentationWarmUpNotice(
    warmUp: PresentationWarmUp,
    onPresentNow: () -> Unit,
    modifier: Modifier = Modifier,
    dragHandle: Modifier = Modifier,
    compact: Boolean = false,
    onClose: () -> Unit = { warmUp.controller.dismiss() },
) {
    val controller = warmUp.controller
    var showReady by remember { mutableStateOf(false) }
    var sawWork by remember { mutableStateOf(false) }
    LaunchedEffect(controller.phase) {
        when (controller.phase) {
            WarmUpPhase.Warming -> {
                sawWork = true
                showReady = false
            }
            WarmUpPhase.Ready -> if (sawWork) {
                sawWork = false
                showReady = true
                delay(controller.readyNoticeMillis)
                showReady = false
            }
            WarmUpPhase.Idle -> showReady = false
        }
    }
    // Never shown while presenting, not even as it fades out: Present must not wait for it.
    if (controller.presenting) return
    val shown = when {
        controller.dismissed -> null
        controller.phase == WarmUpPhase.Warming -> WarmUpNoticeContent.Working
        showReady -> WarmUpNoticeContent.Ready
        else -> null
    }
    // What the notice showed last, so it fades out as it was, not as the other content.
    val lastShown = remember { arrayOf(WarmUpNoticeContent.Working) }
    if (shown != null) lastShown[0] = shown
    val content = shown ?: lastShown[0]
    val motion = LocalStudioMotion.current

    AnimatedVisibility(
        visible = shown != null,
        enter = fadeIn(motion.quick),
        exit = fadeOut(motion.quick),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .width(if (compact) COMPACT_NOTICE_WIDTH else NOTICE_WIDTH)
                .testTag("ciacola-warmup-notice")
                .warmUpNoticeFrame(JewelTheme.popupContainerStyle)
                .padding(NOTICE_INSET),
        ) {
            AnimatedContent(
                targetState = content,
                transitionSpec = {
                    // The new content fades in as the old one has mostly gone, so the two titles never mix.
                    (fadeIn(noticeIncomingFadeSpec(motion)) togetherWith fadeOut(motion.quick))
                        .using(SizeTransform(clip = true) { _, _ -> noticeResizeSpec(motion) })
                },
                contentAlignment = Alignment.TopStart,
                label = "warm-up notice",
            ) { target ->
                when (target) {
                    WarmUpNoticeContent.Working -> if (compact) {
                        WarmUpCompactContent(warmUp, onPresentNow, dragHandle, onClose)
                    } else {
                        WarmUpWorkingContent(warmUp, onPresentNow, dragHandle, onClose)
                    }
                    WarmUpNoticeContent.Ready -> WarmUpReadyContent(dragHandle, onDismiss = { showReady = false })
                }
            }
        }
    }
}

/** What the notice shows: the working panel, or the one-line "Presentation ready" row. */
private enum class WarmUpNoticeContent { Working, Ready }

/**
 * How long the notice takes to change size, with [FastOutSlowInEasing]: the same as
 * [dev.sebastiano.ciacola.ui.StudioMotion.Layout], for a size instead of a single value.
 */
internal const val NOTICE_RESIZE_MS = 200

private fun noticeResizeSpec(motion: StudioMotionValues): FiniteAnimationSpec<IntSize> =
    if (motion.isReduced) snap() else tween(durationMillis = NOTICE_RESIZE_MS, easing = FastOutSlowInEasing)

/** [StudioMotionValues.quick] for the content that comes in, starting once the resize is half done. */
private fun noticeIncomingFadeSpec(motion: StudioMotionValues): FiniteAnimationSpec<Float> =
    if (motion.isReduced) snap() else tween(durationMillis = 125, delayMillis = NOTICE_RESIZE_MS / 2, easing = LinearEasing)

/** The width of the full notice panel. */
private val NOTICE_WIDTH = 280.dp

/** The width of the small notice that a small stage shows ([WarmUpNoticePlacement.isCompact]). */
private val COMPACT_NOTICE_WIDTH = 240.dp

/** The width of the live preview in the small notice. */
private val COMPACT_PREVIEW_WIDTH = 64.dp

/**
 * The full panel: title with its close button, live preview, progress, status, Pause/Resume and
 * Present Now. While the user pauses, the warm-up draws nothing, so the panel leaves out the preview
 * instead of showing an empty box.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WarmUpWorkingContent(
    warmUp: PresentationWarmUp,
    onPresentNow: () -> Unit,
    dragHandle: Modifier,
    onClose: () -> Unit,
) {
    val controller = warmUp.controller
    @Suppress("UNUSED_VARIABLE")
    val version = controller.progressVersion
    val progress = controller.progress
    val colors = JewelTheme.globalColors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Optimizing presentation", modifier = Modifier.weight(1f).then(dragHandle))
            WarmUpCloseButton(onClose)
        }
        if (!controller.userPaused) PresentationWarmUpPreview(warmUp)
        HorizontalProgressBar(
            progress = progress?.fraction ?: 0f,
            modifier = Modifier.fillMaxWidth().testTag("ciacola-warmup-progress"),
        )
        Text(
            warmUpStatusText(controller),
            color = colors.text.info,
            modifier = Modifier.testTag("ciacola-warmup-status"),
        )
        WarmUpActionButtons(controller, onPresentNow)
    }
}

/**
 * The small notice for a small stage: a small live preview beside the title, progress and status,
 * with the close button, and Pause or Resume and Present Now under them. It covers only a corner of
 * the stage, never the timeline under it. While the user pauses, it leaves out the preview too.
 */
@Composable
private fun WarmUpCompactContent(
    warmUp: PresentationWarmUp,
    onPresentNow: () -> Unit,
    dragHandle: Modifier,
    onClose: () -> Unit,
) {
    val controller = warmUp.controller
    @Suppress("UNUSED_VARIABLE")
    val version = controller.progressVersion
    Column(
        modifier = Modifier.fillMaxWidth().testTag("ciacola-warmup-compact"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!controller.userPaused) PresentationWarmUpPreview(warmUp, Modifier.width(COMPACT_PREVIEW_WIDTH))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Optimizing presentation",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().then(dragHandle),
                )
                HorizontalProgressBar(
                    progress = controller.progress?.fraction ?: 0f,
                    modifier = Modifier.fillMaxWidth().testTag("ciacola-warmup-progress"),
                )
                Text(
                    warmUpStatusText(controller),
                    color = JewelTheme.globalColors.text.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("ciacola-warmup-status"),
                )
            }
            WarmUpCloseButton(onClose)
        }
        WarmUpActionButtons(controller, onPresentNow)
    }
}

/** Pause or Resume, and Present Now with its note. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WarmUpActionButtons(controller: PresentationWarmUpController, onPresentNow: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { controller.togglePause() },
            modifier = Modifier.testTag("ciacola-warmup-pause"),
        ) { Text(if (controller.userPaused) "Resume" else "Pause") }
        Tooltip(
            tooltip = {
                Text(
                    PRESENT_NOW_TOOLTIP,
                    modifier = Modifier.widthIn(max = PRESENT_NOW_TOOLTIP_MAX_WIDTH)
                        .testTag("ciacola-warmup-present-now-tooltip"),
                )
            },
            style = JewelTheme.tooltipStyle.let { base -> remember(base) { immediateTooltipStyle(base) } },
            // Above the button, so the note never covers it.
            tooltipPlacement = TooltipAboveComponent,
        ) {
            DefaultButton(
                onClick = onPresentNow,
                modifier = Modifier.testTag("ciacola-warmup-present-now"),
            ) { Text("Present Now") }
        }
    }
}

/** What the close button of the working notice says: closing it also stops the warm-up. */
internal const val WARM_UP_CLOSE_TOOLTIP = "Close and stop optimizing"

/** The close button of the working notice. Esc does the same while the notice has focus. */
@Composable
private fun WarmUpCloseButton(onClose: () -> Unit) {
    AppBarButton(
        icon = AllIconsKeys.Actions.Close,
        label = null,
        tooltip = WARM_UP_CLOSE_TOOLTIP,
        testTag = "ciacola-warmup-close",
        onClick = onClose,
    )
}

/** The one-line "Presentation ready" row, with its close button. */
@Composable
private fun WarmUpReadyContent(dragHandle: Modifier, onDismiss: () -> Unit) {
    // The tag sits on the row: the title's own node already carries the drag handle's tag.
    Row(
        modifier = Modifier.fillMaxWidth().testTag("ciacola-warmup-ready"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Presentation ready", modifier = Modifier.weight(1f).then(dragHandle))
        AppBarButton(
            icon = AllIconsKeys.Actions.Close,
            label = null,
            tooltip = "Dismiss",
            testTag = "ciacola-warmup-ready-dismiss",
            onClick = onDismiss,
        )
    }
}

/** Wraps the note on Present Now to a few short lines instead of one long one. */
private val PRESENT_NOW_TOOLTIP_MAX_WIDTH = 260.dp

/**
 * The hover note on Present Now. Presenting before the warm-up ends is fine: the slides it has not
 * drawn yet may only be a little less smooth the first time they play.
 */
internal const val PRESENT_NOW_TOOLTIP = "Slides that are not optimized yet may be a little less smooth the first time they play."

/**
 * [base] with no show delay, so the note on Present Now appears as soon as the pointer is on the
 * button, before the user clicks it. Everything else stays as the theme sets it.
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun immediateTooltipStyle(base: TooltipStyle): TooltipStyle {
    val metrics = base.metrics
    return TooltipStyle(
        colors = base.colors,
        metrics = TooltipMetrics(
            contentPadding = metrics.contentPadding,
            showDelay = Duration.ZERO,
            cornerSize = metrics.cornerSize,
            borderWidth = metrics.borderWidth,
            shadowSize = metrics.shadowSize,
            placement = metrics.placement,
            regularDisappearDelay = metrics.regularDisappearDelay,
            fullDisappearDelay = metrics.fullDisappearDelay,
        ),
        autoHideBehavior = base.autoHideBehavior,
    )
}

/** The status line of the notice. A pause by the user wins over a pause because Studio is hidden. */
internal fun warmUpStatusText(controller: PresentationWarmUpController): String {
    val percent = controller.progress?.percent ?: 0
    return when {
        controller.userPaused -> "Paused at $percent%"
        controller.surfaceHidden -> "$percent% · Paused while Studio is not visible"
        controller.heldByPolicy -> "$percent% · Waiting while you edit"
        controller.awaitingPlan -> "$percent% · Updating after your changes"
        else -> "$percent% · ${WarmUpProgress.formatEta(controller.progress?.etaMillis)}"
    }
}
