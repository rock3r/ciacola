package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

/** Why the display stays awake. The system shows it in its list of such requests. */
internal const val AWAKE_REASON = "Ciacola is presenting slides"

/** Asks the system to keep the display awake. */
internal fun interface DisplayAwakeLauncher {
    /** Returns the running request, which ends on `close()`, or null when this system has none. It may block. */
    fun start(): AutoCloseable?
}

/**
 * Keeps the display awake, and the screen saver away, while [workspace] shows its stage to an audience:
 * in [StudioMode.Present] or in full screen ([StudioWorkspaceController.isStageShownToAudience]).
 *
 * A blanked stage or an open Presenter View does not change it, and neither does a deck switch during
 * the show. Ending the show or closing Studio ends the request.
 */
@Composable
internal fun KeepDisplayAwakeDuringShow(
    workspace: StudioWorkspaceController,
    launcher: DisplayAwakeLauncher = systemDisplayAwakeLauncher,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val showRunning = workspace.isStageShownToAudience
    LaunchedEffect(showRunning) {
        if (showRunning) keepDisplayAwake(launcher, dispatcher)
    }
}

/**
 * Holds one request from [launcher] until the caller is cancelled. It starts and ends the request on
 * [dispatcher], never on the UI thread. Nothing can cancel between the start and the `try`, so a show
 * that ends while the request starts still ends it. A failure is logged and changes nothing else.
 */
internal suspend fun keepDisplayAwake(launcher: DisplayAwakeLauncher, dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    withContext(dispatcher) {
        val request = runCatching { launcher.start() }
            .onFailure { CiacolaLoggers.Present.warn("Could not keep the display awake: {}", it.toString()) }
            .getOrNull() ?: return@withContext
        try {
            awaitCancellation()
        } finally {
            runCatching { request.close() }
                .onFailure { CiacolaLoggers.Present.warn("Could not let the display sleep again: {}", it.toString()) }
        }
    }
}

/** The launcher for the system that Studio runs on. */
private val systemDisplayAwakeLauncher: DisplayAwakeLauncher = displayAwakeLauncher(
    osName = System.getProperty("os.name").orEmpty(),
    environment = System.getenv(),
)

/**
 * The launcher for [osName]. All of them do the same: they keep the display and the computer awake, and
 * their request ends with the app, also after a crash.
 *
 * The tests that start the real app set `CIACOLA_KEEP_DISPLAY_AWAKE` to `false` in [environment]. Then,
 * and on an unknown system, the launcher does nothing.
 */
internal fun displayAwakeLauncher(osName: String, environment: Map<String, String>): DisplayAwakeLauncher = when {
    environment["CIACOLA_KEEP_DISPLAY_AWAKE"].equals("false", ignoreCase = true) -> DisplayAwakeLauncher { null }
    osName.startsWith("Mac", ignoreCase = true) || osName.startsWith("Darwin", ignoreCase = true) -> CaffeinateLauncher
    osName.startsWith("Windows", ignoreCase = true) -> WindowsDisplayAwakeLauncher
    osName.startsWith("Linux", ignoreCase = true) -> LinuxDisplayAwakeLauncher(environment)
    else -> DisplayAwakeLauncher { null }
}

/** Runs the macOS `caffeinate` tool. */
internal object CaffeinateLauncher : DisplayAwakeLauncher {
    override fun start(): AutoCloseable {
        val process = ProcessBuilder(caffeinateCommand(ProcessHandle.current().pid()))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        return AutoCloseable { process.destroy() }
    }
}

/**
 * Keeps the display (`-d`) and the system (`-i`) awake. `-w` ends it with the process [pid], so a crash or
 * a killed app cannot leave it running.
 */
internal fun caffeinateCommand(pid: Long): List<String> =
    listOf("/usr/bin/caffeinate", "-d", "-i", "-w", pid.toString())
