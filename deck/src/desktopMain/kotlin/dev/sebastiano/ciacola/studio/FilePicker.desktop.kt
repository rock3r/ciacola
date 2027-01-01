package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import java.awt.Dialog
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.lang.reflect.Method
import java.nio.file.Path

/**
 * The files that a picker offers. The Windows dialog shows [label] as their type. An ending in [endings] has no dot
 * at its start, and upper and lower case are the same.
 */
internal class PickableFiles(val label: String, val endings: List<String>) {
    fun accepts(fileName: String): Boolean = endings.any { fileName.endsWith(".$it", ignoreCase = true) }

    companion object {
        val Decks = PickableFiles("Decks", listOf(CiacolaDocumentFormat.EXTENSION, DECK_FILE_SUFFIX).map { it.removePrefix(".") })
        val Images = PickableFiles("Images", SUPPORTED_IMAGE_EXTENSIONS.toList())
        val CodeSchemes = PickableFiles("Color schemes", listOf("icls", "xml", "json", "jsonc"))
        val Markdown = PickableFiles("Markdown files", listOf("md", "markdown"))
    }
}

/** Shows the file dialog of the system for one of [files]. Returns `null` when the user cancels, or without a display. */
internal fun pickFile(title: String, files: PickableFiles): Path? {
    if (GraphicsEnvironment.isHeadless()) return null
    val dialog = systemFileDialog(title, FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> files.accepts(name) }
    if (isWindows()) runCatching { WindowsFileFilter.set(dialog, files) }
    dialog.isVisible = true
    val folder = dialog.directory ?: return null
    val name = dialog.file ?: return null
    return Path.of(folder, name)
}

/**
 * A [FileDialog] that looks like the ones of other apps. Without the property, Windows shows a much older dialog.
 * Windows also needs an owner: without one, a window of another app can come to the front when the dialog closes.
 */
internal fun systemFileDialog(title: String, mode: Int): FileDialog {
    if (!isWindows()) return FileDialog(null as Frame?, title, mode)
    System.setProperty("sun.awt.windows.useCommonItemDialog", "true")
    val active = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    return when (val owner = firstLastingWindow(active, { it.owner }, ::isLasting)) {
        is Dialog -> FileDialog(owner, title, mode)
        else -> FileDialog(owner as Frame?, title, mode)
    }
}

/** [active] or the nearest of its owners that stays. The menu that opens the dialog is a window too, and it closes. */
internal fun <T : Any> firstLastingWindow(active: T?, ownerOf: (T) -> T?, isLasting: (T) -> Boolean): T? =
    generateSequence(active, ownerOf).firstOrNull(isLasting)

/** Popups have no title bar. */
private fun isLasting(window: Window): Boolean = window is Frame || window is Dialog && !window.isUndecorated

private fun isWindows(): Boolean =
    CiacolaAppPaths.HostOs.fromOsName(System.getProperty("os.name")) == CiacolaAppPaths.HostOs.Windows

/**
 * Windows ignores [FileDialog.setFilenameFilter]. JetBrains Runtime has its own filter for the dialog, and it works
 * only with the property of [systemFileDialog]. The API jar comes with Jewel at run time only, so this uses reflection.
 */
internal object WindowsFileFilter {
    private val api: Class<*> by lazy { Class.forName("com.jetbrains.JBRFileDialog") }
    val dialogOf: Method by lazy { api.getMethod("get", FileDialog::class.java) }
    val setExtensions: Method by lazy { api.getMethod("setFileFilterExtensions", String::class.java, Array<String>::class.java) }

    /** Does nothing on another runtime. */
    fun set(dialog: FileDialog, files: PickableFiles) {
        val jbrDialog = dialogOf.invoke(null, dialog) ?: return
        setExtensions.invoke(jbrDialog, files.label, files.endings.toTypedArray())
    }
}
