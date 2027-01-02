package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.core.diskErrorReason
import dev.sebastiano.ciacola.inspector.element.NewImage
import dev.sebastiano.ciacola.inspector.element.StageMediaHost
import dev.sebastiano.ciacola.inspector.element.refusePasteOnReturnSlide
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.ui.CopiedElementsMarker
import dev.sebastiano.ciacola.ui.StudioClipboard
import java.awt.Image
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.awt.image.BufferedImage
import java.awt.image.MultiResolutionImage
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import javax.imageio.ImageIO
import javax.swing.ImageIcon
import javax.swing.JFrame
import javax.swing.JMenu
import javax.swing.event.MenuEvent
import javax.swing.event.MenuListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What a drag or the clipboard holds for a slide: [files], or a [picture] that is no file. With
 * [isUnreadableWebPicture] it holds neither, because Java could not read the picture that a browser offered.
 */
internal data class StageMedia(
    val files: List<Path> = emptyList(),
    val picture: Image? = null,
    val isUnreadableWebPicture: Boolean = false,
)

/** Whether data of these kinds can hold files or a picture. */
internal fun hasStageMedia(flavors: List<DataFlavor>): Boolean =
    DataFlavor.javaFileListFlavor in flavors || DataFlavor.imageFlavor in flavors

/** Takes the media out of [transferable], or `null` when it has none that can be read. Files win over a picture. */
internal fun readStageMedia(transferable: Transferable): StageMedia? {
    fun <T> read(flavor: DataFlavor, convert: (Any?) -> T?): T? =
        if (transferable.isDataFlavorSupported(flavor)) runCatching { convert(transferable.getTransferData(flavor)) }.getOrNull() else null

    val files = read(DataFlavor.javaFileListFlavor) { data -> (data as? List<*>)?.filterIsInstance<File>()?.map { it.toPath() } }
        ?.ifEmpty { null }
        ?: read(FILE_ADDRESSES) { data -> (data as? String)?.let(::filesInAddresses) }
    if (!files.isNullOrEmpty()) return StageMedia(files = files)
    return read(DataFlavor.imageFlavor) { it as? Image }?.let { StageMedia(picture = it) }
}

/** Whether [transferable] is a picture dragged out of a web page. Browsers add its HTML to the drag. */
internal fun isWebPicture(transferable: Transferable): Boolean = transferable.transferDataFlavors
    .firstOrNull { it.isMimeTypeEqual("text/html") && it.representationClass == String::class.java }
    ?.let { html -> runCatching { transferable.getTransferData(html) as? String }.getOrNull() }
    ?.contains("<img", ignoreCase = true) == true

/** The addresses of files as text, one on each line. Linux file managers offer them this way. */
private val FILE_ADDRESSES = DataFlavor("text/uri-list;class=java.lang.String")

/**
 * The files in [addresses]. Java refuses the whole list for one address that it cannot read, and some file
 * managers, such as PCManFM, end the list with a zero byte. Here such a byte ends the text, and other addresses
 * that are no files are left out.
 */
private fun filesInAddresses(addresses: String): List<Path> =
    addresses.substringBefore('\u0000').lines().filter { it.isNotBlank() }.mapNotNull { runCatching { File(URI(it.trim())).toPath() }.getOrNull() }

/**
 * Adds the files and pictures that the user drops on the slide or pastes there, and decides whether Paste means
 * them or the elements copied in Studio. The import is that of Insert ▸ Image.
 */
internal class StudioMediaImport(private val workspace: StudioWorkspaceController) : StageMediaHost {
    /** The app sets the system's clipboard. Everything else, such as a test, starts without one. */
    var clipboard: StudioClipboard = StudioClipboard.None

    /**
     * What [isMediaCopiedLast] said at the last [refresh], for the Edit menu: it is composed all the time, so it
     * must not ask the clipboard itself.
     */
    var isMediaOnClipboard: Boolean by mutableStateOf(false)
        private set

    /** Elements were copied, but the clipboard did not take the marker. What it holds is older than they are. */
    private var isMarkerMissing = false

    /** Whether the stage takes media now. A return slide does not, but it says so, see [refusePasteOnReturnSlide]. */
    val canTakeMedia: Boolean
        get() = workspace.mode == StudioMode.Edit && !workspace.store.isReadOnly && !workspace.isStageCoveredByOverview &&
            !workspace.isFullscreenPresenting && workspace.noUsableDeck == null && workspace.elementController.activeSlide() != null

    /** Whether a drop now adds something, so the slide can show that. */
    val showsDropHighlight: Boolean
        get() = canTakeMedia && workspace.elementController.activeSlide()?.reprise == null

    override fun onElementsCopied() {
        isMarkerMissing = !clipboard.write(CopiedElementsMarker(UUID.randomUUID().toString()))
        refresh()
    }

    override fun isMediaCopiedLast(): Boolean {
        if (isMarkerMissing) return false
        val flavors = clipboard.flavors()
        return CopiedElementsMarker.flavor !in flavors && hasStageMedia(flavors)
    }

    /** Looks at the clipboard again. [returned] says that the user comes back from another app, and can have copied there. */
    fun refresh(returned: Boolean = false) {
        if (returned) isMarkerMissing = false
        isMediaOnClipboard = isMediaCopiedLast()
    }

    override fun pasteMedia(targetStagePoint: Offset?): Boolean {
        val source = clipboard
        return add(targetStagePoint, pictureName = "pasted-image.png") { source.contents()?.let(::readStageMedia) }
    }

    /** Adds [media], dropped at [stagePoint]. Returns `false` when the stage takes none now. */
    fun dropMedia(media: StageMedia, stagePoint: Offset): Boolean =
        add(stagePoint, pictureName = "dropped-image.png") { media }

    /** Reads and copies the media off the UI thread, and then adds it to the slide that is active now. */
    private fun add(stagePoint: Offset?, pictureName: String, read: () -> StageMedia?): Boolean {
        if (!canTakeMedia) return false
        val elements = workspace.elementController
        if (elements.refusePasteOnReturnSlide()) return false
        val scope = workspace.ioScope ?: return false
        elements.saveOpenTextEdits()
        workspace.pendingTextEdits.flushAll()
        workspace.clearImageImportError()
        val slideId = elements.activeSlide()?.id ?: return false
        val store = workspace.store
        val deckId = store.document.id
        val deckDir = workspace.lintController.deckDir
        val assetsDir = workspace.lintController.assetsDir
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                importStageMedia(read(), pictureName) { file -> importImageAssetWithResult(file, deckId, deckDir, assetsDir) }
            }
            // Another deck is open now.
            if (workspace.store !== store) return@launch
            result.message?.let { workspace.imageImportError = it }
            if (result.images.isNotEmpty()) workspace.insertImportedImages(result.images, store, slideId, stagePoint)
        }
        return true
    }
}

/** The images that are in the deck's folder now, and what to say about the rest. */
internal class StageMediaImportResult(val images: List<NewImage>, val message: String?)

/** Imports each file of [media], or its picture as a new file called [pictureName]. Reads and writes files. */
internal fun importStageMedia(
    media: StageMedia?,
    pictureName: String,
    importFile: (Path) -> ImageImportOutcome,
): StageMediaImportResult {
    val picture = media?.picture
    if (media == null || (media.files.isEmpty() && picture == null)) {
        val message = if (media?.isUnreadableWebPicture == true) {
            "Could not add the picture from the browser. Copy it there, then paste it here."
        } else {
            "Could not read the file or picture. Try again."
        }
        return StageMediaImportResult(emptyList(), message)
    }
    if (media.files.isEmpty() && picture != null) {
        val outcome = importPicture(picture, pictureName, importFile)
        return StageMediaImportResult(listOfNotNull(outcome.image), outcome.errorMessage)
    }
    val (supported, unsupported) = media.files.partition { isSupportedImageFile(it) }
    val outcomes = supported.map(importFile)
    val messages = listOfNotNull(unsupportedFilesMessage(unsupported.map { it.fileName?.toString() ?: it.toString() })) +
        shortened(outcomes.mapNotNull { it.errorMessage })
    return StageMediaImportResult(outcomes.mapNotNull { it.image }, messages.joinToString(" ").ifEmpty { null })
}

private fun isSupportedImageFile(file: Path): Boolean =
    file.fileName?.toString().orEmpty().substringAfterLast('.', "").lowercase() in SUPPORTED_IMAGE_EXTENSIONS && !Files.isDirectory(file)

/** What Studio says about files that no slide can show, such as a video or a folder; `null` without [names]. */
internal fun unsupportedFilesMessage(names: List<String>): String? {
    if (names.isEmpty()) return null
    val shown = names.take(MAX_NAMED_FILES).map { "'$it'" }
    val rest = (names.size - shown.size).takeIf { it > 0 }?.let { if (it == 1) "1 more file" else "$it more files" }
    return "Could not add ${joinWithAnd(shown + listOfNotNull(rest))}. " +
        "Slides can show only ${joinWithAnd(SUPPORTED_IMAGE_EXTENSIONS.sorted())} files."
}

private fun shortened(messages: List<String>): List<String> {
    val rest = messages.size - MAX_NAMED_FILES
    if (rest <= 0) return messages
    return messages.take(MAX_NAMED_FILES) + if (rest == 1) "Could not add 1 more file." else "Could not add $rest more files."
}

private fun joinWithAnd(items: List<String>): String =
    if (items.size < 2) items.joinToString() else "${items.dropLast(1).joinToString()} and ${items.last()}"

/** Saves [picture] in a folder for temporary files first, because the import copies a file. */
private fun importPicture(picture: Image, name: String, importFile: (Path) -> ImageImportOutcome): ImageImportOutcome {
    // A picture of another app can fail in any way while it is decoded.
    val pixels = runCatching { picture.toArgb() }.getOrNull()
        ?: return ImageImportOutcome(errorMessage = "Could not read the picture.")
    return try {
        val folder = Files.createTempDirectory("ciacola-picture")
        val file = folder.resolve(name)
        try {
            ImageIO.write(pixels, "png", file.toFile())
            importFile(file)
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(folder)
        }
    } catch (e: IOException) {
        ImageImportOutcome(errorMessage = "Could not save the picture. ${diskErrorReason(e)}")
    }
}

/** All pixels of this picture with their transparency, at its largest size, or `null` when it has none. */
private fun Image.toArgb(): BufferedImage? {
    val largest = if (this is MultiResolutionImage) resolutionVariants.maxByOrNull { it.getWidth(null) } ?: this else this
    // The icon waits until the whole picture is loaded.
    val loaded = if (largest is BufferedImage) largest else ImageIcon(largest).image
    val width = loaded.getWidth(null)
    val height = loaded.getHeight(null)
    if (width <= 0 || height <= 0) return null
    return BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).also { copy ->
        val graphics = copy.createGraphics()
        graphics.drawImage(loaded, 0, 0, null)
        graphics.dispose()
    }
}

/** How many files one message names. */
private const val MAX_NAMED_FILES = 3

/**
 * Keeps Edit ▸ Paste right without polling: Studio looks at the kinds of data on the clipboard when [window] gets
 * the keyboard back from another app, and when its Edit menu opens.
 */
@Composable
internal fun RefreshPasteOnFocusAndMenu(window: Window, media: StudioMediaImport) {
    DisposableEffect(window, media) {
        val menuListener = object : MenuListener {
            override fun menuSelected(e: MenuEvent) = media.refresh()

            override fun menuDeselected(e: MenuEvent) = Unit

            override fun menuCanceled(e: MenuEvent) = Unit
        }
        var editMenu: JMenu? = null

        // The menu bar can be made after this effect runs, or be replaced.
        fun followEditMenu() {
            val bar = (window as? JFrame)?.jMenuBar
            val current = bar?.let { (0 until it.menuCount).mapNotNull(it::getMenu).firstOrNull { menu -> menu.text == "Edit" } }
            if (current === editMenu) return
            editMenu?.removeMenuListener(menuListener)
            current?.addMenuListener(menuListener)
            editMenu = current
        }

        val focusListener = object : WindowFocusListener {
            override fun windowGainedFocus(e: WindowEvent) {
                followEditMenu()
                // Without an opposite window, the keyboard was in another app.
                media.refresh(returned = e.oppositeWindow == null)
            }

            override fun windowLostFocus(e: WindowEvent) = Unit
        }
        followEditMenu()
        window.addWindowFocusListener(focusListener)
        onDispose {
            window.removeWindowFocusListener(focusListener)
            editMenu?.removeMenuListener(menuListener)
        }
    }
}
