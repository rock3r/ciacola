@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.HorizontalProgressBar
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography
import org.slf4j.LoggerFactory

/** Frames drawn at each sampled point, so the point is recorded and flushed to the GPU at least once. */
private const val FRAMES_PER_POINT = 2

/** The run waits until the stage size holds this long (entering full screen resizes the window). */
private const val STABLE_SIZE_MS = 400L
private const val STABLE_SIZE_POLL_MS = 100L
private const val STABLE_SIZE_MAX_WAIT_MS = 2_500L

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.WarmUp")

/**
 * Debug switch for measuring where the warm-up must draw. `stage` (the default) draws under the
 * notice in the stage window; `window` draws in a separate, borderless window instead, so its frames
 * use another GPU context. Only the measurements in the pull request need `window`.
 */
internal const val WARM_UP_HOST_PROPERTY: String = "ciacola.debug.warmUpHost"

/**
 * The presentation warm-up of one Story window: its [controller] and the [stageContent] that the
 * Studio shell draws in place of the live stage while the notice is up.
 */
@Stable
class PresentationWarmUp internal constructor(
    val controller: PresentationWarmUpController,
    val stageContent: @Composable () -> Unit,
)

/**
 * Runs a presentation warm-up each time [presenting] turns on while [enabled].
 *
 * [warmStoryboard] builds the storyboard that the warm-up draws. It must render the same slides as
 * the live stage, but through its own render session and without authoring decorators, so nothing
 * the warm-up does reaches the live stage. It is only composed while the notice is up.
 *
 * Present now (the button, Esc, or the presenter's Next key) leaves [animatic] where presenting
 * started. A navigation of [animatic] from anywhere else while the notice is up (for example from
 * the presenter view window) also counts as Present now; it returns [animatic] to the resting beat
 * where presenting started.
 */
@Composable
fun rememberPresentationWarmUp(
    animatic: Animatic,
    presenting: Boolean,
    enabled: Boolean,
    warmStoryboard: @Composable () -> Storyboard,
): PresentationWarmUp {
    val controller = remember { PresentationWarmUpController() }
    val scope = rememberCoroutineScope()
    val latestAnimatic by rememberUpdatedState(animatic)
    val latestStoryboard by rememberUpdatedState(warmStoryboard)
    controller.onPresentNow = { index ->
        log.info("Presentation warm-up stopped by Present now")
        val live = latestAnimatic
        // Move the live stage only if something navigated while the notice was up. A start between
        // two build steps stays as it was, so Present now never snaps back a step.
        if (index != null && controller.isAwayFromStart(live.currentIndex, live.targetIndex)) {
            scope.launch { live.jumpTo(index) }
        }
    }
    LaunchedEffect(controller, presenting, enabled) {
        if (presenting && enabled) {
            val live = latestAnimatic
            val plan = PresentationWarmUpPlanner.plan(live.stateDescriptors)
            if (controller.begin(plan, live.currentIndex, live.targetIndex)) {
                log.info("Presentation warm-up started: {} units", plan.size)
            }
        } else {
            controller.reset()
        }
    }
    LaunchedEffect(controller, animatic) {
        snapshotFlow { Triple(controller.isCovering, animatic.currentIndex, animatic.targetIndex) }
            .collect { (covering, current, target) ->
                if (covering && controller.isAwayFromStart(current, target)) controller.presentNow()
            }
    }
    return remember(controller) {
        PresentationWarmUp(controller) {
            PresentationWarmUpStage(controller) { latestStoryboard() }
        }
    }
}

/** The notice over the warm-up drawing. Shown by the Studio shell while [PresentationWarmUpController.isCovering]. */
@Composable
internal fun PresentationWarmUpStage(
    controller: PresentationWarmUpController,
    warmStoryboard: @Composable () -> Storyboard,
) {
    Box(Modifier.fillMaxSize().testTag("ciacola-warmup-stage")) {
        when (System.getProperty(WARM_UP_HOST_PROPERTY)) {
            "window" -> WarmUpSeparateWindow(controller, warmStoryboard)
            else -> WarmUpRunner(controller, warmStoryboard())
        }
        WarmUpNotice(controller)
    }
}

/**
 * Draws the deck with its own animatic, one sampled point after the other, as fast as the window
 * draws frames. Each point is a fixed fraction of a segment, not a moment of real time.
 */
@Composable
private fun WarmUpRunner(controller: PresentationWarmUpController, storyboard: Storyboard) {
    val provider = remember(storyboard) { { storyboard } }
    val warm = rememberAnimatic(storyboard = provider)
    Easel(warm, modifier = Modifier.fillMaxSize())
    val windowInfo = LocalWindowInfo.current
    val latestSize by rememberUpdatedState(windowInfo.containerSize)
    LaunchedEffect(warm, controller) {
        awaitStableSize { latestSize }
        val startedAt = System.nanoTime()
        while (controller.awaitRunning()) {
            val unit = controller.plan.getOrNull(controller.nextUnit) ?: break
            var activeNanos = 0L
            for (fraction in unit.fractions) {
                if (!controller.awaitRunning()) return@LaunchedEffect
                val t0 = System.nanoTime()
                warm.seekToSegment(unit.segment, fraction, rebuildScene = false)
                repeat(FRAMES_PER_POINT) { withFrameNanos { } }
                activeNanos += System.nanoTime() - t0
            }
            controller.completeUnit(unit, activeNanos)
        }
        if (controller.phase == WarmUpPhase.Finished) {
            log.info(
                "Presentation warm-up finished: {} units in {} ms",
                controller.plan.size,
                (System.nanoTime() - startedAt) / 1_000_000L,
            )
        }
    }
}

private suspend fun awaitStableSize(size: () -> Any) {
    var last = size()
    var stableFor = 0L
    var waited = 0L
    while (stableFor < STABLE_SIZE_MS && waited < STABLE_SIZE_MAX_WAIT_MS) {
        delay(STABLE_SIZE_POLL_MS)
        waited += STABLE_SIZE_POLL_MS
        val now = size()
        stableFor = if (now == last) stableFor + STABLE_SIZE_POLL_MS else 0L
        last = now
    }
}

/**
 * The calm notice over the stage: what is happening, how far it got, and the two controls.
 *
 * Its backdrop is a gradient on purpose. Skia turns an opaque single-colour rectangle that covers
 * the whole window into a clear and throws away every draw before it in the frame, so a flat black
 * cover would stop the warm-up drawing from ever reaching the GPU.
 */
@Composable
private fun WarmUpNotice(controller: PresentationWarmUpController) {
    val focus = remember { FocusRequester() }
    val presentNowKeys = setOf(StudioActions.Cancel, StudioActions.Advance, StudioActions.Continue, StudioActions.NextStep)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color.Black, Color(0xFF0A0A0A))))
            .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { controller.presentNow() }
            .shortcut(StudioActions.Advance, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { controller.presentNow() }
            .shortcut(StudioActions.Continue, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { controller.presentNow() }
            .shortcut(StudioActions.NextStep, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { controller.presentNow() }
            // Every other key does nothing while the notice is up: the live stage is not there.
            .yieldShortcutsToEditor(except = presentNowKeys)
            .focusRequester(focus)
            .focusable()
            .testTag("ciacola-warmup-notice"),
    ) {
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        @Suppress("UNUSED_VARIABLE")
        val version = controller.progressVersion
        val progress = controller.progress
        val paused = controller.phase == WarmUpPhase.Paused
        val colors = JewelTheme.globalColors
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .width(360.dp)
                .background(JewelTheme.globalColors.panelBackground, RoundedCornerShape(6.dp))
                .border(1.dp, colors.borders.normal, RoundedCornerShape(6.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Optimising presentation")
            HorizontalProgressBar(
                progress = progress?.fraction ?: 0f,
                modifier = Modifier.fillMaxWidth().testTag("ciacola-warmup-progress"),
            )
            val status = when {
                paused -> "Paused at ${progress?.percent ?: 0}%"
                else -> "${progress?.percent ?: 0}% · ${WarmUpProgress.formatEta(progress?.etaMillis)}"
            }
            Text(status, color = colors.text.info, modifier = Modifier.testTag("ciacola-warmup-status"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { controller.togglePause() },
                    modifier = Modifier.testTag("ciacola-warmup-pause"),
                ) { Text(if (paused) "Resume" else "Pause") }
                DefaultButton(
                    onClick = { controller.presentNow() },
                    modifier = Modifier.testTag("ciacola-warmup-present-now"),
                ) { Text("Present now") }
            }
            Text("Esc or Next presents now", color = colors.text.info, style = JewelTheme.typography.small)
        }
    }
}

/**
 * Debug only ([WARM_UP_HOST_PROPERTY] = `window`): draws the warm-up in a separate borderless
 * window of the stage's size, placed off screen, so its frames go through a different GPU context
 * than the stage. Used to measure whether such a window warms the stage.
 */
@Composable
private fun WarmUpSeparateWindow(
    controller: PresentationWarmUpController,
    warmStoryboard: @Composable () -> Storyboard,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val size = LocalWindowInfo.current.containerSize
    val dpSize = with(density) { androidx.compose.ui.unit.DpSize(size.width.toDp(), size.height.toDp()) }
    androidx.compose.ui.window.Window(
        onCloseRequest = {},
        title = "Warm-up",
        undecorated = true,
        focusable = false,
        state = androidx.compose.ui.window.rememberWindowState(
            size = dpSize,
            position = androidx.compose.ui.window.WindowPosition(
                (System.getProperty("ciacola.debug.warmUpWindowX")?.toIntOrNull() ?: -6000).dp,
                0.dp,
            ),
        ),
    ) {
        WarmUpRunner(controller, warmStoryboard())
    }
}
