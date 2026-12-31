package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.DesktopClipboard
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.document.HotReloadCompositionRecovery
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Test tags of the hot-reload status indicator, banner, and fallback window. */
object HotReloadUiTestTags {
    const val STATUS = "ciacola-app-bar-hot-reload"
    const val BANNER = "hot-reload-problem-banner"
    const val STACK_TRACE = "hot-reload-problem-stack-trace"
    const val PROBLEM_WINDOW = "hot-reload-problem-window"
    const val SAVE_FAILURE = "hot-reload-save-failure"
}

/** Short App Bar label for [status] at [nowMillis]. */
fun hotReloadStatusLabel(status: HotReloadStatus, nowMillis: Long): String = when (status) {
    HotReloadStatus.Idle -> "Hot reload"
    HotReloadStatus.Reloading -> "Reloading…"
    is HotReloadStatus.Reloaded -> "Reloaded ${formatAgo(nowMillis - status.atMillis)}"
    is HotReloadStatus.Failed -> "Reload failed"
}

/** Tooltip text for [status]. */
fun hotReloadStatusTooltip(status: HotReloadStatus): String = when (status) {
    HotReloadStatus.Idle -> "Hot reload is on. Run ./gradlew :deck:reload to apply code changes."
    HotReloadStatus.Reloading -> "Compiling and reloading the changed code"
    is HotReloadStatus.Reloaded -> "Reload ${status.count} of this run applied the changed code"
    is HotReloadStatus.Failed -> "The last reload failed: ${status.summary}"
}

private fun formatAgo(elapsedMillis: Long): String {
    val seconds = (elapsedMillis / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 60L -> "$seconds s ago"
        seconds < 3600L -> "${seconds / 60L} min ago"
        else -> "${seconds / 3600L} h ago"
    }
}

/**
 * App Bar status of Compose Hot Reload: an icon and a short label, with the details in a tooltip.
 * Studio only composes it in a hot-reload run.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HotReloadStatusIndicator(
    status: HotReloadStatus,
    modifier: Modifier = Modifier,
    clock: () -> Long = System::currentTimeMillis,
) {
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(status) {
        now = clock()
        // Only "Reloaded N s ago" changes with time: tick every second for a minute, then slower.
        while (status is HotReloadStatus.Reloaded) {
            delay(if (now - status.atMillis < 60_000L) 1_000L else 30_000L)
            now = clock()
        }
    }
    val label = hotReloadStatusLabel(status, now)
    val color = when (status) {
        is HotReloadStatus.Failed -> JewelTheme.globalColors.text.error
        else -> JewelTheme.globalColors.text.info
    }
    val icon = when (status) {
        HotReloadStatus.Idle, HotReloadStatus.Reloading -> AllIconsKeys.Actions.Refresh
        is HotReloadStatus.Reloaded -> AllIconsKeys.General.GreenCheckmark
        is HotReloadStatus.Failed -> AllIconsKeys.General.Error
    }
    Tooltip(tooltip = { Text(hotReloadStatusTooltip(status)) }) {
        Row(
            modifier = modifier
                .testTag(HotReloadUiTestTags.STATUS)
                .semantics { contentDescription = "Hot reload status: $label" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(key = icon, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(text = label, color = color, maxLines = 1)
        }
    }
}

/**
 * Stock Jewel error banner for a hot-reload or specimen problem: the exception type and its source,
 * an expandable stack trace that can be selected and copied, **Retry** and **Restart App**.
 */
@Composable
fun HotReloadProblemBanner(
    problem: HotReloadProblem,
    restartDescription: String,
    onRetry: () -> Unit,
    onRestart: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    var expanded by remember(problem) { mutableStateOf(initiallyExpanded) }
    // Jewel 0.42 remembers banner actions from the first composition only: read the latest callbacks.
    val currentOnRetry by rememberUpdatedState(onRetry)
    val currentOnRestart by rememberUpdatedState(onRestart)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    Column(modifier = modifier.fillMaxWidth().testTag(HotReloadUiTestTags.BANNER)) {
        DefaultErrorBanner(
            modifier = Modifier.fillMaxWidth(),
            linkActions = {
                action("Retry") { currentOnRetry() }
                action("Restart App") { currentOnRestart() }
            },
            iconActions = {
                iconAction(AllIconsKeys.General.Close, contentDescription = "Dismiss", tooltipText = "Dismiss") {
                    currentOnDismiss()
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(problem.title)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Source: ${problem.source}", color = JewelTheme.globalColors.text.info, maxLines = 1)
                    Link(
                        text = if (expanded) "Hide Stack Trace" else "Show Stack Trace",
                        onClick = { expanded = !expanded },
                    )
                    if (expanded) {
                        Link(text = "Copy Stack Trace", onClick = { DesktopClipboard.copyText(problem.stackTrace) })
                    }
                }
                if (expanded) {
                    Text(restartDescription, color = JewelTheme.globalColors.text.info)
                }
            }
        }
        if (expanded) {
            val traceState = remember(problem) { TextFieldState(problem.stackTrace) }
            TextArea(
                state = traceState,
                readOnly = true,
                textStyle = JewelTheme.defaultTextStyle.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag(HotReloadUiTestTags.STACK_TRACE),
            )
        }
    }
}

/**
 * Story window decorator that puts [HotReloadProblemBanner] above the Studio content while a problem
 * is open. It hides the banner while the audience sees the stage, so presenting never changes.
 */
@Composable
fun rememberHotReloadProblemWindow(
    supervisor: HotReloadSupervisor,
    isPresentingProvider: () -> Boolean,
    onRetry: () -> Unit,
    onRestart: () -> Unit,
): EaselWindow {
    val latestIsPresenting by rememberUpdatedState(isPresentingProvider)
    val latestOnRetry by rememberUpdatedState(onRetry)
    val latestOnRestart by rememberUpdatedState(onRestart)
    return remember(supervisor) {
        object : EaselWindow {
            override val name: String = "HotReloadProblems"
            override var visible: Boolean = false
            override val decorator: ContentDecorator = ContentDecorator { content ->
                val problem = supervisor.problem?.takeUnless { latestIsPresenting() }
                // One layout and one content() call site whether or not the banner shows: moving
                // content between call sites would dispose and rebuild the whole Studio subtree.
                Column(Modifier.fillMaxSize()) {
                    if (problem != null) {
                        HotReloadProblemBanner(
                            problem = problem,
                            restartDescription = StudioHotReload.restartDescription,
                            onRetry = { latestOnRetry() },
                            onRestart = { latestOnRestart() },
                            onDismiss = supervisor::dismissProblem,
                        )
                    }
                    Box(Modifier.fillMaxWidth().weight(1f), propagateMinConstraints = true) { content() }
                }
            }

            @Composable
            override fun MenuScope.Menu() = Unit

            @Composable
            override fun Content() = Unit
        }
    }
}

/**
 * Watches the running recomposers of a hot-reload run. When one stays in an error state that no
 * specimen recovery cleared (for example an error in Studio's own code), it records a
 * [HotReloadProblem.Kind.Composition] problem so [HotReloadProblemWindow] can offer Retry and Restart
 * from a separate window that still updates.
 */
@Composable
fun HotReloadCompositionWatchdog(supervisor: HotReloadSupervisor, pollMillis: Long = 500L) {
    HotReloadCompositionWatchdog(remember(supervisor) { CompositionErrorPoller(supervisor) }, pollMillis)
}

@Composable
internal fun HotReloadCompositionWatchdog(poller: CompositionErrorPoller, pollMillis: Long = 500L) {
    LaunchedEffect(poller) {
        while (true) {
            delay(pollMillis)
            poller.poll()
        }
    }
}

/** One step of [HotReloadCompositionWatchdog], apart from its timer so tests can drive it. */
internal class CompositionErrorPoller(
    private val supervisor: HotReloadSupervisor,
    private val currentError: () -> Throwable? = CurrentCompositionError,
    private val recoverSpecimens: () -> Boolean = OnScreenSpecimenRecovery,
) {
    private var previous: Throwable? = null

    fun poll() {
        var current = currentError()
        // A specimen that threw inside its own recomposition: swap in its error card first.
        if (current != null && recoverSpecimens()) current = currentError()
        // Report an error only once it survived a full poll, so specimen recovery can clear it first.
        // The supervisor opens each error once, so a dismissed error stays closed while it persists.
        if (current == null || current === previous) supervisor.onCompositionErrorPolled(current)
        previous = current
    }

    private object CurrentCompositionError : () -> Throwable? {
        override fun invoke(): Throwable? = HotReloadCompositionRecovery.currentErrors().firstOrNull()
    }

    private object OnScreenSpecimenRecovery : () -> Boolean {
        override fun invoke(): Boolean = StudioHotReload.recoverOnScreenSpecimenFailures()
    }
}

/**
 * Separate Jewel window for a composition error that stopped the Studio window from updating, where
 * the in-window banner cannot appear. It belongs to the application composition, which keeps running.
 *
 * It also opens when a save before exit failed (see [StudioSafeExit]). It then says why the deck was
 * not saved and offers to save a recovery copy (the default), or to exit without saving.
 */
@Composable
internal fun HotReloadProblemWindow(
    supervisor: HotReloadSupervisor,
    safeExit: StudioSafeExit?,
    isDark: Boolean,
    onRetry: () -> Unit,
    onRestart: () -> Unit,
) {
    val problem = supervisor.problem?.takeIf { it.kind == HotReloadProblem.Kind.Composition }
    val saveFailure = safeExit?.saveFailure
    if (problem == null && saveFailure == null) return
    val scope = rememberCoroutineScope()
    CiacolaJewelWindow(
        onCloseRequest = {
            supervisor.dismissProblem()
            safeExit?.cancelHeldExit()
        },
        state = rememberWindowState(width = 720.dp, height = 360.dp),
        title = "Hot reload problem",
    ) {
        CiacolaJewelTheme(isDark = isDark) {
            Column(
                // The window paints nothing itself: fill it with the theme's panel colour.
                modifier = Modifier
                    .fillMaxSize()
                    .background(JewelTheme.globalColors.panelBackground)
                    .padding(8.dp)
                    .testTag(HotReloadUiTestTags.PROBLEM_WINDOW),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (problem != null) {
                    // Retry and Restart App are the banner's links. The banner and its stack trace
                    // scroll, so the save failure and its two choices below stay in the window.
                    VerticallyScrollableContainer(modifier = Modifier.weight(1f, fill = false)) {
                        HotReloadProblemBanner(
                            problem = problem,
                            restartDescription = StudioHotReload.restartDescription,
                            onRetry = onRetry,
                            onRestart = onRestart,
                            onDismiss = supervisor::dismissProblem,
                            initiallyExpanded = true,
                        )
                    }
                }
                if (safeExit != null && saveFailure != null) {
                    UnsavedDeckNotice(safeExit, saveFailure, onSaveCopy = { safeExit.saveCopyThenExit(scope) })
                }
            }
        }
    }
}

/** Why the deck was not saved before exit, with the two ways to finish the exit anyway. */
@Composable
internal fun UnsavedDeckNotice(safeExit: StudioSafeExit, reason: String, onSaveCopy: () -> Unit) {
    val verb = if (safeExit.heldExitIsRestart) "Restart" else "Quit"
    Column(
        modifier = Modifier.fillMaxWidth().testTag(HotReloadUiTestTags.SAVE_FAILURE),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val problem = when {
            safeExit.isHeldForNotes -> "Your speaker notes could not be saved"
            else -> safeExit.heldSaveTitle ?: "The deck could not be saved"
        }
        // After some problems the edits are in the deck file already, and an exit loses nothing.
        val isSaved = !safeExit.isHeldForNotes && safeExit.isEveryEditInFile
        Text("$problem, so Studio did not ${verb.lowercase()}.", color = JewelTheme.globalColors.text.error)
        Text(reason, color = JewelTheme.globalColors.text.info)
        val whatToDo = "Fix the cause and try again, or choose one of these:"
        Text(
            if (isSaved) whatToDo else "Your unsaved edits are still in Studio. $whatToDo",
            color = JewelTheme.globalColors.text.info,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // The copy keeps the edits, so it is the default choice.
            val copy = if (safeExit.isHeldForNotes) "Copy Notes" else "Save a Recovery Copy"
            DefaultButton(onClick = onSaveCopy, enabled = !safeExit.isSaving) { Text("$copy and $verb") }
            OutlinedButton(onClick = safeExit::exitWithoutSaving, enabled = !safeExit.isSaving) {
                Text(if (isSaved) verb else "$verb Without Saving")
            }
        }
    }
}
