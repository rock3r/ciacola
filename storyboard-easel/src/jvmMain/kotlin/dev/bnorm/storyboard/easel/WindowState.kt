package dev.bnorm.storyboard.easel

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import dev.bnorm.storyboard.easel.export.writeExportFile
import dev.bnorm.storyboard.easel.internal.WindowStateSerializer
import dev.bnorm.storyboard.easel.internal.connectedScreenBounds
import dev.bnorm.storyboard.easel.internal.fitWindowToScreens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.StringFormat
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText

/** First-run size of the Story window: 16:9, matching the stage. */
val DefaultStoryWindowSize: DpSize = DpSize(1280.dp, 720.dp)

/** First-run size of windows that have no better default (Compose's own `WindowState()` size). */
val DefaultWindowSize: DpSize = DpSize(800.dp, 600.dp)

@Composable
fun rememberWindowState(
    fileName: String,
    format: StringFormat = Json,
    defaultSize: DpSize = DefaultWindowSize,
    persist: Boolean = true,
): WindowState? {
    return rememberWindowState(rememberWindowStatePath(fileName), format, defaultSize, persist)
}

@Composable
internal fun rememberWindowStatePath(fileName: String): Path {
    val explicitStoryboardDir = LocalStoryboardDir.current
    return remember(fileName, explicitStoryboardDir) {
        (explicitStoryboardDir ?: resolveDefaultStoryboardDir()).resolve("${fileName.lowercase()}.json")
    }
}

/**
 * Loads the window state persisted at [path], or a fresh state of [defaultSize] on first run.
 *
 * Changes are written back while [persist] is `true`, or once the file exists (it was loaded or
 * written before). Pass `persist = false` for a window that has never been shown, so merely
 * declaring a window does not create its state file.
 *
 * Full screen is never written or restored: while the window is full screen the file keeps the
 * last floating bounds, so quitting while presenting full screen relaunches a normal window.
 */
@Composable
fun rememberWindowState(
    path: Path,
    format: StringFormat = Json,
    defaultSize: DpSize = DefaultWindowSize,
    persist: Boolean = true,
): WindowState? = rememberWindowState(path, format, defaultSize, persist, placeIsTemporary = { false })

/**
 * As the public [rememberWindowState], but nothing is written while [placeIsTemporary]. Presenting
 * moves the Story window to the audience's screen just before it goes full screen there, and a quit
 * during the show must not leave that place on disk. The place it has afterwards is written then.
 */
@Composable
internal fun rememberWindowState(
    path: Path,
    format: StringFormat,
    defaultSize: DpSize,
    persist: Boolean,
    placeIsTemporary: () -> Boolean,
): WindowState? {
    var state by remember { mutableStateOf<WindowState?>(null) }
    // Whether a state file exists for this window (loaded on start or written since).
    var hasStateFile by remember(path) { mutableStateOf(false) }

    LaunchedEffect(path, format) {
        state = try {
            runInterruptible(Dispatchers.IO) {
                if (path.exists()) {
                    hasStateFile = true
                    val text = path.readText()
                    runCatching { format.decodeFromString(WindowStateSerializer, text) }
                        .getOrElse { WindowState(size = defaultSize) }
                } else {
                    path.createParentDirectories()
                    WindowState(size = defaultSize)
                }
            }
        } catch (e: IOException) {
            EaselLog.warn("Could not read the window state at {}: {}", path, e.toString())
            WindowState(size = defaultSize)
        } catch (e: SecurityException) {
            EaselLog.warn("Permission denied reading the window state at {}: {}", path, e.toString())
            WindowState(size = defaultSize)
        }
    }

    // Launch writer in a separate composable so *this* composable does not rerun each time.
    LaunchedStateWriter(state.takeIf { persist || hasStateFile }, path, format, placeIsTemporary) { hasStateFile = true }

    return state
}

@Composable
private fun LaunchedStateWriter(
    state: WindowState?,
    path: Path,
    format: StringFormat,
    placeIsTemporary: () -> Boolean,
    onWritten: () -> Unit,
) {
    state ?: return
    // Full screen bounds are the screen's, not the window's: keep the floating bounds on disk.
    val temporary = placeIsTemporary()
    val keepsFile = temporary || state.placement == WindowPlacement.Fullscreen
    // A maximized window is saved with the bounds it goes back to. This is first composed before the window opens, so
    // the state still has the bounds from the file.
    var floating by remember(state) { mutableStateOf(FloatingBounds(state.position, state.size)) }
    LaunchedEffect(state, state.placement, state.position, state.size, temporary) {
        if (temporary || state.placement != WindowPlacement.Floating) return@LaunchedEffect
        // While a window is being maximized, it can have its new place or size before its new placement.
        delay(FLOATING_BOUNDS_SETTLE_MS)
        floating = FloatingBounds(state.position, state.size)
    }
    // Read here, not when the write starts. By then a window that is opening can have another size for a moment. That
    // size would stay on disk, because nothing starts a new write when the window goes back to this one.
    val text = if (keepsFile) null else format.encodeToString(WindowStateSerializer, state.withBoundsToSave(floating))
    LaunchedEffect(text, path) {
        if (text == null) return@LaunchedEffect
        try {
            runInterruptible(Dispatchers.IO) {
                path.createParentDirectories()
                // Replaces the file in one step. Emptying it first loses the bounds when the app stops
                // before the write ends, and lets a save that a newer one cancelled mix with it.
                writeExportFile(path, text.encodeToByteArray())
            }
            onWritten()
        } catch (e: IOException) {
            EaselLog.warn("Could not save the window state to {}: {}", path, e.toString())
        } catch (e: SecurityException) {
            EaselLog.warn("Permission denied saving the window state to {}: {}", path, e.toString())
        }
    }
}

/**
 * Call this where a window opens, before the window itself. The state of a closed window lives on
 * while the app runs, and its screen can go away in the meantime. So each time the window opens, its
 * place is checked once by the rule of a launch ([fitWindowToScreens]). An open window is left alone.
 */
@Composable
internal fun OpenOnConnectedScreens(
    state: WindowState,
    screenBounds: () -> List<Rect> = ::connectedScreenBounds,
) {
    // Not in an effect: the window is created with the place that this composition gives it.
    remember(state) {
        val (position, size) = fitWindowToScreens(state.position, state.size, screenBounds())
        if (position != state.position) state.position = position
        if (size != state.size) state.size = size
    }
}

/** The place and size of a window that is not maximized and not full screen. */
internal data class FloatingBounds(val position: WindowPosition, val size: DpSize)

/**
 * This state as it goes to disk. A maximized window gets the bounds of [floating], so that it can still go back to them
 * after a restart. If it was maximized on another screen, they move to the middle of that screen, because the window
 * opens on the screen that has its saved place.
 */
internal fun WindowState.withBoundsToSave(floating: FloatingBounds): WindowState {
    if (placement != WindowPlacement.Maximized) return this
    val (place, size) = floating
    val isOnSameScreen = !position.isSpecified || !place.isSpecified ||
        (place.x + size.width / 2 in position.x..position.x + this.size.width &&
            place.y + size.height / 2 in position.y..position.y + this.size.height)
    if (isOnSameScreen) return WindowState(placement, isMinimized, place, size)
    val fitted = DpSize(minOf(size.width, this.size.width), minOf(size.height, this.size.height))
    val middle = WindowPosition(
        x = position.x + (this.size.width - fitted.width) / 2,
        y = position.y + (this.size.height - fitted.height) / 2,
    )
    return WindowState(placement, isMinimized, middle, fitted)
}

private const val FLOATING_BOUNDS_SETTLE_MS = 500L
