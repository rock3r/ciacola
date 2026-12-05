package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.HorizontalProgressBar
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.slf4j.LoggerFactory

/** Frames drawn at each sampled point, so the point is recorded and flushed to the GPU at least once. */
private const val FRAMES_PER_POINT = 2

/** Pause between units, so Studio frames always get the event thread between warm-up frames. */
private const val UNIT_GAP_MS = 40L

/** Wait after the deck loads before the first pass, so loading the deck stays fast. */
private const val FIRST_PASS_DELAY_MS = 1_000L

/** Studio must stay unedited this long before a pass re-warms the changed segments. */
private const val IDLE_AFTER_EDIT_MS = 2_000L

/** Studio counts as idle this long after the last mouse or key input. */
private const val INPUT_SETTLE_MS = 400L

private const val ACTIVITY_POLL_MS = 100L

/** How long "Presentation ready" stays in the Studio notice. */
private const val READY_NOTICE_MS = 5_000L

/** Where the warm-up window sits: far off every screen, so nobody sees it. */
private const val OFF_SCREEN_X_DP = -6_000

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.WarmUp")

/**
 * The background presentation warm-up of one Story window: its [controller], plus what the Studio
 * shell shows for it ([PresentationWarmUpWindow] and [PresentationWarmUpNotice]).
 */
@Stable
class PresentationWarmUp internal constructor(
    val controller: PresentationWarmUpController,
    internal val storyboard: @Composable () -> Storyboard,
)

/**
 * Warms the deck in the background while it is open in Studio.
 *
 * The warm-up draws every beat and every slide transition at fixed points in a separate, hidden
 * window, with its own animatic and render session ([warmStoryboard]), so nothing it does reaches
 * the live stage. That warms the work shared by the whole process (class loading and compiled code,
 * text and image caches). It runs at low priority: one point at a time with a pause between units,
 * and only while Studio is idle. It holds while [isBusy] and for a short time after any mouse or key
 * input, and it stops a unit part-way when a hold starts.
 *
 * The first pass starts shortly after the deck loads. An edit ([contentVersion] changes) holds the
 * work at once. Once Studio has been idle for a moment, a new plan queues only the units whose slides
 * changed: the units already drawn stay drawn, and the progress keeps counting them. [presenting]
 * holds the work: Present never waits for it.
 *
 * [sceneKey] gives everything that decides how a slide by scene index looks (see
 * [presentationWarmUpSceneKey]), so the warm-up can tell which units changed.
 */
@Composable
fun rememberPresentationWarmUp(
    animatic: Animatic,
    enabled: Boolean,
    presenting: Boolean,
    contentVersion: Any?,
    sceneKey: (sceneIndex: Int) -> Any?,
    isBusy: () -> Boolean,
    warmStoryboard: @Composable () -> Storyboard,
): PresentationWarmUp {
    val controller = remember { PresentationWarmUpController() }
    val latestAnimatic by rememberUpdatedState(animatic)
    val latestSceneKey by rememberUpdatedState(sceneKey)
    val latestBusy by rememberUpdatedState(isBusy)
    val latestStoryboard by rememberUpdatedState(warmStoryboard)

    SideEffect { controller.presenting = presenting }

    val input = remember(controller) {
        InputActivityTracker(onInput = { if (!controller.heldByActivity) controller.heldByActivity = true })
    }
    DisposableEffect(input) {
        input.install()
        onDispose { input.uninstall() }
    }
    LaunchedEffect(controller, input) {
        while (true) {
            controller.heldByActivity = latestBusy() || input.activity.isActive(System.nanoTime())
            delay(ACTIVITY_POLL_MS)
        }
    }

    LaunchedEffect(controller, enabled, animatic, contentVersion) {
        if (!enabled) {
            controller.reset()
            return@LaunchedEffect
        }
        val firstPass = controller.phase == WarmUpPhase.Idle
        // The queued units may describe slides that changed: draw nothing until the new plan is in.
        controller.onContentChanged()
        delay(if (firstPass) FIRST_PASS_DELAY_MS else IDLE_AFTER_EDIT_MS)
        snapshotFlow { controller.heldByActivity || controller.presenting }.first { !it }
        val live = latestAnimatic
        val states = live.stateDescriptors
        val current = live.currentIndex
        val startState = states.indexOfFirst {
            it.sceneIndex == current.sceneIndex && it.frameIndex == current.frameIndex
        }.coerceAtLeast(0)
        val plan = PresentationWarmUpPlanner.plan(states, startState = startState, sceneKey = latestSceneKey)
        val scheduled = controller.schedule(plan)
        log.info(
            "Presentation warm-up scheduled: {} of {} units to draw, {} kept warm, {} requeued by edits",
            scheduled.queued,
            scheduled.total,
            scheduled.kept,
            scheduled.changed,
        )
    }

    return remember(controller) { PresentationWarmUp(controller) { latestStoryboard() } }
}

/**
 * The hidden window the warm-up draws in. The Studio shell composes it; it exists only while units
 * are left and Studio is not presenting, and sizes itself like the Story window.
 */
@Composable
fun PresentationWarmUpWindow(warmUp: PresentationWarmUp) {
    val controller = warmUp.controller
    if (controller.phase != WarmUpPhase.Warming || controller.presenting) return
    val density = LocalDensity.current
    val size = LocalWindowInfo.current.containerSize
    if (size.width <= 0 || size.height <= 0) return
    val dpSize = with(density) { DpSize(size.width.toDp(), size.height.toDp()) }
    val state = rememberWindowState(size = dpSize, position = WindowPosition(OFF_SCREEN_X_DP.dp, 0.dp))
    Window(
        onCloseRequest = {},
        title = "Ciacola warm-up",
        state = state,
        undecorated = true,
        focusable = false,
        resizable = false,
    ) {
        SideEffect { window.isAutoRequestFocus = false }
        PresentationWarmUpIsolation { WarmUpRunner(controller, warmUp.storyboard()) }
    }
}

/**
 * Draws the deck with its own animatic, one sampled point after the other. Each point is a fixed
 * fraction of a segment, not a moment of real time.
 */
@Composable
private fun WarmUpRunner(controller: PresentationWarmUpController, storyboard: Storyboard) {
    val provider = remember(storyboard) { { storyboard } }
    val warm = rememberAnimatic(storyboard = provider)
    // A hold removes the hidden stage, so renderers with their own frame loop (particles) stop too.
    // The loop below then waits in awaitCanRun, and seeks again once the stage is back. A unit that a
    // hold stopped part-way goes on from its next point.
    WarmUpContentWhileRunning(controller) { Easel(warm, modifier = Modifier.fillMaxSize()) }
    LaunchedEffect(warm, controller) {
        var activeTotal = 0L
        val startedAt = System.nanoTime()
        var drawn = 0
        while (controller.awaitCanRun()) {
            val unit = controller.nextUnit ?: break
            val t0 = System.nanoTime()
            val firstPoint = controller.resumePoint(unit)
            val nextPoint = if (unit.segment >= warm.stateDescriptors.size) {
                unit.fractions.size
            } else {
                drawWarmUpPoints(
                    fractions = unit.fractions,
                    framesPerPoint = FRAMES_PER_POINT,
                    canContinue = { controller.canRun && controller.nextUnit == unit },
                    seek = { fraction -> warm.seekToSegment(unit.segment, fraction, rebuildScene = false) },
                    awaitFrame = ::awaitOneFrame,
                    firstPoint = firstPoint,
                )
            }
            if (nextPoint < unit.fractions.size) {
                // Held part-way (the user started to drag, type, edit or present): keep the points
                // drawn so far, and go on from the next one once Studio is idle.
                controller.pauseUnit(unit, nextPoint, System.nanoTime() - t0)
                continue
            }
            val active = System.nanoTime() - t0
            activeTotal += active
            drawn++
            controller.completeUnit(unit, active)
            if (controller.phase == WarmUpPhase.Ready) {
                // Log now: Ready removes this window, which cancels the loop at its next suspension.
                log.info(
                    "Presentation warm-up finished: {} units, {} ms active, {} ms in all",
                    drawn,
                    activeTotal / 1_000_000L,
                    (System.nanoTime() - startedAt) / 1_000_000L,
                )
                break
            }
            delay(UNIT_GAP_MS)
        }
    }
}

private suspend fun awaitOneFrame() {
    withFrameNanos { }
}

/**
 * The small Studio notice: what the warm-up is doing, how far it got, Pause/Resume and Present now.
 * When the whole deck is drawn it says "Presentation ready" for a few seconds, then goes away. It is
 * never shown while presenting.
 */
@Composable
fun PresentationWarmUpNotice(warmUp: PresentationWarmUp, onPresentNow: () -> Unit, modifier: Modifier = Modifier) {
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
                delay(READY_NOTICE_MS)
                showReady = false
            }
            WarmUpPhase.Idle -> showReady = false
        }
    }
    if (controller.presenting) return
    val warming = controller.phase == WarmUpPhase.Warming
    if (!warming && !showReady) return

    @Suppress("UNUSED_VARIABLE")
    val version = controller.progressVersion
    val progress = controller.progress
    val colors = JewelTheme.globalColors
    Column(
        modifier = modifier
            .width(280.dp)
            .background(colors.panelBackground, RoundedCornerShape(6.dp))
            .border(1.dp, colors.borders.normal, RoundedCornerShape(6.dp))
            .padding(12.dp)
            .testTag("ciacola-warmup-notice"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!warming) {
            Text("Presentation ready", modifier = Modifier.testTag("ciacola-warmup-ready"))
            return@Column
        }
        Text("Optimising presentation")
        HorizontalProgressBar(
            progress = progress?.fraction ?: 0f,
            modifier = Modifier.fillMaxWidth().testTag("ciacola-warmup-progress"),
        )
        val percent = progress?.percent ?: 0
        val status = when {
            controller.userPaused -> "Paused at $percent%"
            controller.heldByActivity || controller.awaitingPlan -> "$percent% · Waiting while you edit"
            else -> "$percent% · ${WarmUpProgress.formatEta(progress?.etaMillis)}"
        }
        Text(status, color = colors.text.info, modifier = Modifier.testTag("ciacola-warmup-status"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { controller.togglePause() },
                modifier = Modifier.testTag("ciacola-warmup-pause"),
            ) { Text(if (controller.userPaused) "Resume" else "Pause") }
            DefaultButton(
                onClick = onPresentNow,
                modifier = Modifier.testTag("ciacola-warmup-present-now"),
            ) { Text("Present now") }
        }
    }
}

/**
 * Watches mouse and key input in every window of the app, so the warm-up holds while the user works
 * in Studio: dragging a node, scrubbing the timeline, resizing a panel, moving the pointer, typing.
 * [onInput] runs on the event thread for every input event, so the hold starts at once instead of at
 * the next poll.
 */
private class InputActivityTracker(private val onInput: () -> Unit) : AWTEventListener {
    val activity = InputActivity(settleNanos = INPUT_SETTLE_MS * 1_000_000L)

    fun install() {
        runCatching {
            Toolkit.getDefaultToolkit().addAWTEventListener(
                this,
                AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or
                    AWTEvent.MOUSE_WHEEL_EVENT_MASK or AWTEvent.KEY_EVENT_MASK,
            )
        }
    }

    fun uninstall() {
        runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(this) }
    }

    override fun eventDispatched(event: AWTEvent) {
        val now = System.nanoTime()
        when (event.id) {
            MouseEvent.MOUSE_PRESSED -> activity.onButtonPressed(now)
            MouseEvent.MOUSE_RELEASED -> activity.onButtonReleased(now)
            else -> activity.onInput(now)
        }
        onInput()
    }
}
