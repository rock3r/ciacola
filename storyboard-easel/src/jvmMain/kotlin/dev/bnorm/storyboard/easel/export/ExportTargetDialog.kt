package dev.bnorm.storyboard.easel.export

import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.FileKitDialogParent
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.openFileSaver
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension

/** Asks where to save an export. Returns `null` when the user cancels. */
internal suspend fun chooseExportTarget(
    title: String,
    suggestedName: String,
    defaultExtension: String,
    allowedExtensions: Set<String> = setOf(defaultExtension),
): Path? {
    if (System.getProperty("os.name").orEmpty().startsWith("Linux")) {
        return askForExportTarget(suggestedName, defaultExtension, allowedExtensions) { showJavaDialog(title, it, allowedExtensions) }
    }
    val parent = mainWindowOf(KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow)
    return FileKit.openFileSaver(
        suggestedName = suggestedName,
        defaultExtension = defaultExtension,
        allowedExtensions = allowedExtensions,
        dialogSettings = FileKitDialogSettings(title = title, parent = parent?.let(FileKitDialogParent::awt)),
    )?.file?.toPath()
}

/** The window that [window] belongs to. A menu can be a window of its own, and it closes before the dialog opens. */
internal fun mainWindowOf(window: Window?): Window? = generateSequence(window) { it.owner }.firstOrNull { it is Frame }

/**
 * Asks with [show], which gets the suggested path and returns the chosen one, or `null` when the user cancels. A name
 * without an extension gets [defaultExtension]. The dialog asks before it replaces a file, but it does not know about
 * the added extension. When that gives the name of an existing file, this shows the dialog again with the full name.
 */
internal fun askForExportTarget(
    suggestedName: String,
    defaultExtension: String,
    allowedExtensions: Set<String>,
    show: (suggested: Path) -> Path?,
): Path? {
    var suggested = Path.of("$suggestedName.$defaultExtension")
    while (true) {
        val chosen = show(suggested) ?: return null
        if (allowedExtensions.any { it.equals(chosen.extension, ignoreCase = true) }) return chosen
        suggested = chosen.resolveSibling("${chosen.fileName}.$defaultExtension")
        if (!Files.exists(suggested)) return suggested
    }
}

/** Without a folder, Java's dialog starts in the folder of the app itself. */
private var lastExportFolder: Path = Path.of(System.getProperty("user.home"))

/**
 * The dialog of FileKit belongs to another program on Linux. The desktop can open it without the keyboard focus, and
 * closing it with Esc counts as an error there.
 */
private fun showJavaDialog(title: String, suggested: Path, allowedExtensions: Set<String>): Path? {
    val dialog = FileDialog(null as Frame?, title, FileDialog.SAVE)
    dialog.directory = (suggested.parent ?: lastExportFolder).toString()
    dialog.file = suggested.fileName.toString()
    dialog.setFilenameFilter { _, name -> allowedExtensions.any { name.endsWith(".$it", ignoreCase = true) } }
    dialog.isVisible = true
    val folder = dialog.directory ?: return null
    val name = dialog.file ?: return null
    lastExportFolder = Path.of(folder)
    return lastExportFolder.resolve(name)
}
