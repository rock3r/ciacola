package dev.sebastiano.ciacola.cli

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Frame
import java.awt.Window
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.nio.file.Path

/**
 * Asks the Ciacola that has [file] open to bring its window to the front. Returns `true` when it did: this process then
 * has nothing to do. Returns `false` when no Ciacola has the file open, or when that one does not answer.
 *
 * Windows and Linux start a new process for each file that the user opens. Without this, a second Studio would show the
 * open deck read-only. macOS gives the file to the running app, see `OpenFileRequests`.
 */
internal fun showInRunningApp(
    file: Path,
    directory: Path = AppCommandRegistry.directory(),
    osName: String = System.getProperty("os.name").orEmpty(),
    isAlive: (Long) -> Boolean = { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) },
    timeouts: AppTimeouts = AppTimeouts.DEFAULT,
): Boolean {
    if (osName.startsWith("Mac")) return false
    val openFile = canonicalDeckPath(file.toString())
    val request = AppCommandRequest(type = AppCommandRequest.TYPE_SHOW, stamp = "", openFile = openFile)
    // The files of the registry can be damaged. Opening the deck must work anyway.
    val entries = runCatching { AppCommandClient.liveEntries(directory, isAlive) }.getOrDefault(emptyList())
    return entries.filter { it.openFile == openFile }.any { entry ->
        runCatching {
            if (osName.startsWith("Windows")) allowForegroundWindow(entry.pid)
            AppConnection.open(entry.socket, timeouts.connect).use { connection ->
                connection.writeLine(AppCommandProtocol.encodeRequest(request))
                connection.readEvent()?.accepted == true
            }
        }.getOrDefault(false)
    }
}

/**
 * Lets the process [pid] bring its window to the front. Windows lets only the program that the user works with do that,
 * and that is this process, because the user just started it. Without it, only the button in the taskbar would flash.
 */
private fun allowForegroundWindow(pid: Long) {
    runCatching {
        val int = ValueLayout.JAVA_INT
        val user32 = SymbolLookup.libraryLookup("user32", Arena.global())
        val allow = Linker.nativeLinker()
            .downcallHandle(user32.find("AllowSetForegroundWindow").orElseThrow(), FunctionDescriptor.of(int, int))
        allow.invokeWithArguments(pid.toInt())
    }
}

/** Brings the window with the slides to the front, also when it is minimized. Call it on the UI thread. */
internal fun bringStoryWindowToFront(): Boolean {
    val window = Window.getWindows().filterIsInstance<ComposeWindow>()
        .firstOrNull { it.isVisible && it.title.endsWith(" - Story") } ?: return false
    window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
    // This also gives the keys back to the part of the window that had them. A request for focus would take them away.
    window.toFront()
    return true
}
