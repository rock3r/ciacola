package dev.sebastiano.ciacola.inspector.design

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread

private val osName: String = System.getProperty("os.name").orEmpty().lowercase()

/** The platform's name for showing a file in its folder. */
fun revealInFileManagerLabel(): String = when {
    "mac" in osName -> "Show in Finder"
    "win" in osName -> "Show in Explorer"
    else -> "Show in Files"
}

/**
 * Shows [file] in the file manager, and selects it there. Opens only the folder when the file manager of a Linux
 * desktop cannot select a file. Does nothing when the file is not there or the system has no way to show it.
 */
fun revealInFileManager(file: Path) {
    if (!Files.exists(file)) return
    val path = file.toAbsolutePath()
    // The answer of a file manager that has to start first can take seconds.
    thread(isDaemon = true, name = "show-in-file-manager") {
        runCatching {
            when {
                "mac" in osName -> Desktop.getDesktop().browseFileDirectory(path.toFile())
                "win" in osName -> ProcessBuilder(explorerCommand(path, System.getenv("SystemRoot"))).start()
                else -> revealOnLinux(path, ::succeeds) { Desktop.getDesktop().open(it.toFile()) }
            }
        }
    }
}

/** The quotes keep a comma in the path from ending it. Java leaves an argument alone when it has quotes already. */
internal fun explorerCommand(file: Path, windowsFolder: String?): List<String> =
    listOf(windowsFolder?.let { "$it\\explorer.exe" } ?: "explorer.exe", "/select,", "\"$file\"")

internal fun revealOnLinux(file: Path, run: (List<String>) -> Boolean, openFolder: (Path) -> Unit) {
    if (!run(showItemsCommand(file))) file.parent?.let(openFolder)
}

/** Asks the file manager of the desktop, such as Files or Dolphin. `dbus-send` splits a list at each comma. */
internal fun showItemsCommand(file: Path): List<String> = listOf(
    "dbus-send",
    "--session",
    "--print-reply",
    "--dest=org.freedesktop.FileManager1",
    "/org/freedesktop/FileManager1",
    "org.freedesktop.FileManager1.ShowItems",
    "array:string:" + file.toUri().toASCIIString().replace(",", "%2C"),
    "string:",
)

private fun succeeds(command: List<String>): Boolean = runCatching {
    ProcessBuilder(command)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
        .waitFor() == 0
}.getOrDefault(false)
