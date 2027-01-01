package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.openReadOnlyResourceDeckStore
import dev.sebastiano.ciacola.decks.resolveAppDataRecoveryRoot
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentException
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.ciacolaAppVersion
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.document.setAsideOldEdits
import dev.sebastiano.ciacola.isSameFile
import dev.sebastiano.ciacola.readDeckIdAndTitle
import dev.sebastiano.ciacola.sanitizeDeckId
import dev.sebastiano.ciacola.studio.DECK_FILE_SUFFIX
import dev.sebastiano.ciacola.studio.deckFileStem
import dev.sebastiano.ciacola.studio.systemFileDialog
import java.awt.FileDialog
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** Why a deck file could not be opened or created, as the end of a sentence for the user. */
internal class DeckFileException(message: String) : IOException(message)

/** What the user chose in the save dialog: a [folder], and the [name] as the dialog gave it. */
internal data class NewDeckChoice(val folder: Path, val name: String)

/** Asks for the name and the place of a new deck with the system's save dialog, which starts in [startFolder]. */
internal fun pickNewDeckFile(startFolder: Path): NewDeckChoice? {
    val dialog = systemFileDialog("New Deck", FileDialog.SAVE)
    dialog.directory = startFolder.toString()
    dialog.file = "Untitled${CiacolaDocumentFormat.EXTENSION}"
    dialog.isVisible = true
    val folder = dialog.directory ?: return null
    val name = dialog.file ?: return null
    return NewDeckChoice(Path.of(folder), name)
}

/**
 * The file name for a deck that the user called [typed], or `null` when nothing is left for a name. A new deck is a
 * `.ciacola` document. Only a name that ends in `.deck.json` or `.json` gives a deck file with its folders beside it.
 */
internal fun newDeckFileName(typed: String): String? {
    val name = typed.trim()
    val looseEnding = listOf(DECK_FILE_SUFFIX, ".json").firstOrNull { name.endsWith(it, ignoreCase = true) }
    val ending = looseEnding ?: listOf(CiacolaDocumentFormat.EXTENSION, ".deck").firstOrNull { name.endsWith(it, ignoreCase = true) }
    val stem = name.dropLast(ending?.length ?: 0).trim()
    if (stem.all { it == '.' }) return null
    return stem + if (looseEnding != null) DECK_FILE_SUFFIX else CiacolaDocumentFormat.EXTENSION
}

/**
 * A deck id made from [title] that is not in [taken]. Accents go, other characters become dashes. A
 * title with no letter or digit that an id can hold, such as one in Japanese, gets a random id, so
 * that two such decks still differ.
 */
internal fun newDeckId(
    title: String,
    taken: Set<String>,
    randomPart: () -> String = { UUID.randomUUID().toString().take(RANDOM_ID_LENGTH) },
): String {
    val plain = Normalizer.normalize(title, Normalizer.Form.NFD).replace(CombiningMarks, "").lowercase(Locale.ROOT)
    val takenIds = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
    val base = sanitizeDeckId(plain, fallback = "").take(MAX_ID_BASE_LENGTH).trimEnd('-', '.', '_')
    if (base.isEmpty()) return generateSequence { "deck-${randomPart()}" }.first { it !in takenIds }
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in takenIds }
}

/**
 * The content of a new deck: the dark and light themes of [template] with the fonts that they name, and a title
 * slide. Without the fonts, the first font that the author adds would make every other font of the themes an error:
 * the deck check looks at font names as soon as a deck declares a font.
 */
internal fun newDeckDocument(id: String, title: String, template: DeckDocument = newDeckTemplate()): DeckDocument =
    DeckDocument(
        id = id,
        title = title,
        fonts = template.fonts,
        themes = template.themes,
        defaultTheme = "dark".takeIf { it in template.themes } ?: template.themes.keys.firstOrNull(),
        slides = listOf(
            SlideSpec(
                id = "slide-1",
                title = "Title",
                nodes = listOf(
                    // The name can be long, so it shrinks to fit. It stands on the subtitle.
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 128.0, y = 200.0, w = 1664.0, h = 480.0),
                        text = TextPayload(
                            value = RichTextValue.Plain(title),
                            style = "title",
                            color = "foreground",
                            verticalAlign = TextVerticalAligns.BOTTOM,
                            autofit = true,
                        ),
                    ),
                    NodeSpec(
                        id = "subtitle",
                        frame = FrameSpec(x = 128.0, y = 712.0, w = 1664.0, h = 96.0),
                        text = TextPayload(value = RichTextValue.Plain("Subtitle"), style = "subheading", color = "muted"),
                    ),
                ),
            ),
        ),
    )

/** The built-in Foundation deck. Its themes set every text style for a slide of 1920 by 1080, and its fonts come with Ciacola. */
internal fun newDeckTemplate(): DeckDocument {
    val foundation = AllDocumentDecks.foundation
    val store = openReadOnlyResourceDeckStore(
        DeckEntry(foundation.id, foundation.title, foundation.resourcePath, foundation.specimens),
    )
    check(store.load == DeckLoadState.Loaded) { "The themes for a new deck could not be read." }
    return store.document
}

/**
 * Creates the deck that [choice] asks for and returns its file. Throws [DeckFileException] with the
 * reason when it cannot. Reads and writes files: never call it on the UI thread.
 *
 * A file that is already there is replaced only when the save dialog asked about exactly that file:
 * [dialogConfirms] says that this system's dialog asks, and the name must be the one it returned.
 *
 * @param knownIds Ids that other decks have. The ids in the chosen folder and of the examples count too.
 * @param openFile The deck file that Studio has open. It is never replaced. When it was deleted, no new deck takes its
 *   place either: Studio would see the new deck as a change of the open one.
 * @param dataDir Where Studio keeps its unpacked documents. Edits there of an older document with the same path go to
 *   [recoveryRootDir], so that the new deck does not open with them.
 */
internal fun createNewDeck(
    choice: NewDeckChoice,
    knownIds: Set<String> = emptySet(),
    openFile: Path? = null,
    dialogConfirms: Boolean = saveDialogAsksBeforeReplacing(),
    dataDir: Path = CiacolaAppPaths.current().dataDir,
    recoveryRootDir: Path = resolveAppDataRecoveryRoot(),
): Path {
    val fileName = newDeckFileName(choice.name) ?: throw DeckFileException("the name is empty.")
    val folder = choice.folder.toAbsolutePath().normalize()
    val target = folder.resolve(fileName)
    if (openFile != null && isPlaceOf(openFile, target)) throw DeckFileException("this deck is open. Choose another name.")
    val exists = Files.exists(target)
    if (exists) {
        val confirmed = dialogConfirms && fileName == choice.name && Files.isRegularFile(target)
        if (!confirmed) throw DeckFileException("a file with this name already exists. Choose another name.")
    }
    val title = deckFileStem(fileName) ?: fileName
    try {
        val taken = knownIds + AllDocumentDecks.entries.map { it.id } + deckIdsIn(folder, except = target)
        val text = CanonicalJson.print(newDeckDocument(newDeckId(title, taken), title))
        if (isCiacolaDocument(target)) {
            CiacolaDocumentWriter().write(
                target,
                CiacolaDocumentManifest(writtenBy = ciacolaAppVersion()),
                listOf(CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, text.toByteArray(StandardCharsets.UTF_8))),
                overwrite = exists,
            )
            setAsideOldEdits(target, dataDir, recoveryRootDir)
        } else {
            writeNewDeck(target, text, replace = exists)
        }
    } catch (e: IOException) {
        throw DeckFileException(newDeckFailureReason(e, folder)).apply { initCause(e) }
    }
    return target
}

/** Whether [target] is the place of [openFile], also when [openFile] is not there any more. */
private fun isPlaceOf(openFile: Path, target: Path): Boolean {
    if (Files.exists(openFile)) return isSameFile(openFile, target)
    val open = openFile.toAbsolutePath().normalize()
    // Without the file, nothing says whether the disk ignores upper and lower case.
    return isSameFile(open.parent ?: return false, target.parent) &&
        open.fileName.toString().equals(target.fileName.toString(), ignoreCase = true)
}

/**
 * Whether the save dialog of this system asks before it returns the name of an existing file. The
 * dialogs of macOS and Windows do. On Linux it depends on the desktop, so there the answer is no.
 */
internal fun saveDialogAsksBeforeReplacing(osName: String? = System.getProperty("os.name")): Boolean =
    CiacolaAppPaths.HostOs.fromOsName(osName) != CiacolaAppPaths.HostOs.Linux

private fun deckIdsIn(folder: Path, except: Path): Set<String> = runCatching {
    Files.newDirectoryStream(folder) { deckFileStem(it.fileName.toString()) != null }.use { files ->
        files.filter { it != except && Files.isRegularFile(it) }.mapNotNullTo(HashSet()) { readDeckIdAndTitle(it).first }
    }
}.getOrDefault(emptySet())

/** Writes the whole file under another name first, so a deck is never seen half written. */
private fun writeNewDeck(target: Path, text: String, replace: Boolean) {
    // Not Files.createTempFile: it makes a file that only its owner can read, and the deck would stay so.
    val temporary = target.resolveSibling(".${UUID.randomUUID()}.tmp")
    try {
        Files.writeString(temporary, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        if (!replace) {
            Files.move(temporary, target)
        } else {
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    } finally {
        runCatching { Files.deleteIfExists(temporary) }
    }
}

private fun newDeckFailureReason(error: IOException, folder: Path): String = when {
    error is CiacolaDocumentException && error.reason == CiacolaDocumentException.Reason.NewerVersion ->
        "a newer version of Ciacola wrote the file with this name. Choose another name."
    error is FileAlreadyExistsException ||
        (error is CiacolaDocumentException && error.reason == CiacolaDocumentException.Reason.AlreadyExists) ->
        "a file with this name already exists. Choose another name."
    error is NoSuchFileException || !Files.isDirectory(folder) -> "the folder “${folder.fileName ?: folder}” is not there."
    error is AccessDeniedException || !Files.isWritable(folder) ->
        "you cannot write to the folder “${folder.fileName ?: folder}”. Choose another folder."
    else -> "the file could not be written (${error::class.simpleName})."
}

private val CombiningMarks = Regex("\\p{M}+")
private const val RANDOM_ID_LENGTH = 8

/** Leaves room for a number after the name: an id has at most 128 characters. */
private const val MAX_ID_BASE_LENGTH = 100
