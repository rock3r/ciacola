package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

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
    launcher: DisplayAwakeLauncher = CaffeinateLauncher,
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

/** Runs the macOS `caffeinate` tool. It does nothing on other systems. */
private object CaffeinateLauncher : DisplayAwakeLauncher {
    override fun start(): AutoCloseable? {
        val command = displayAwakeCommand(
            osName = System.getProperty("os.name").orEmpty(),
            pid = ProcessHandle.current().pid(),
            setting = System.getenv("CIACOLA_KEEP_DISPLAY_AWAKE"),
        ) ?: return null
        val process = ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        return AutoCloseable { process.destroy() }
    }
}

/**
 * The command that keeps the display (`-d`) and the system (`-i`) awake, or null when there is none for
 * [osName]. `-w` ends it with the process [pid], so a crash or a killed app cannot leave it running.
 *
 * [setting] is the `CIACOLA_KEEP_DISPLAY_AWAKE` environment variable. The tests that start the real app
 * set it to `false`.
 */
internal fun displayAwakeCommand(osName: String, pid: Long, setting: String?): List<String>? {
    val mac = osName.contains("mac", ignoreCase = true) || osName.contains("darwin", ignoreCase = true)
    if (!mac || setting.equals("false", ignoreCase = true)) return null
    return listOf("/usr/bin/caffeinate", "-d", "-i", "-w", pid.toString())
}
