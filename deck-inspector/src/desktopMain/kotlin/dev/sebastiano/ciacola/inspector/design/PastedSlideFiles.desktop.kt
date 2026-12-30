package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPathGuard
import dev.sebastiano.ciacola.document.AdaptedSlide
import dev.sebastiano.ciacola.document.CopiedSlide
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontReferences
import dev.sebastiano.ciacola.document.DeckSlidePaste
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.imageSources
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Where the files of a deck are: the folder of the deck and its assets folder. Both are `null` for a built-in deck. */
data class DeckFolders(val deckDir: Path?, val assetsDir: Path?)

/**
 * The images, clips and fonts of the slides that go from one deck to another, for *Paste Slide*. [copied] has
 * the slides that were copied together, all from one deck. A file that several of them show is copied once.
 *
 * [prepare] copies the files into the assets folder of [target]. It reads and writes files, so call it off
 * the UI thread. Then [pasteInto] makes the edit, which touches no file. When the deck does not take the edit,
 * [discard] removes the copied files again. Undo leaves them in place, so redo finds them.
 *
 * A file is never replaced. A file with the same name and the same content is used as it is. With other
 * content, the copy gets a free name, and the slides name that one.
 *
 * [sourceDocument] is the `.ciacola` document of the source deck, if it has one. A document that opened read-only
 * loses its unpacked files when it closes. The files then come from the document itself.
 */
class PastedSlideFiles(
    private val copied: List<CopiedSlide>,
    private var sourceFolders: DeckFolders,
    private val target: DeckDocument,
    private val targetFolders: DeckFolders,
    private val targetThemeName: String? = null,
    private val sourceDocument: Path? = null,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
) {
    init {
        require(copied.isNotEmpty()) { "There is no slide to paste." }
    }

    private val sourceDeck: DeckDocument = copied.first().document
    private val slides: List<SlideSpec> = DeckSlidePaste.detached(copied, specimens)
    private val renamed = HashMap<String, String>()
    private val created = mutableListOf<Path>()

    /** The [locations] of the images that the target deck names, also of those that only a return slide shows. */
    private val namedInTarget: Set<String> by lazy {
        ZoomNavigation.resolveReprises(target).slides.flatMapTo(HashSet()) { it.imageSources() }.flatMapTo(HashSet(), ::locations)
    }

    /** Made on first use: [prepare] can point [sourceFolders] at the unpacked document before. */
    private val fonts by lazy {
        CopiedThemeFonts(
            source = sourceDeck,
            sourceDir = sourceFolders.assetsDir ?: sourceFolders.deckDir,
            target = target,
            targetDir = targetFolders.deckDir,
            targetAssetsDir = targetFolders.assetsDir,
        )
    }

    /** How many images and clips could not be found or copied. The slides still name them. */
    var missingFiles: Int = 0
        private set

    /** The font families that could not be copied. */
    val missingFonts: Set<String> get() = fonts.notCopied

    fun prepare(): PastedSlideFiles = apply {
        unpackedAgain().use { unpacked ->
            if (unpacked != null) sourceFolders = DeckFolders(deckDir = unpacked.assetsDir.parent, assetsDir = unpacked.assetsDir)
            copyFiles()
        }
    }

    /** The source document, unpacked again when its first files are gone, or `null` when that is not needed or fails. */
    private fun unpackedAgain(): ThemeSourceDocument? {
        val document = sourceDocument?.takeIf(::isCiacolaDocument) ?: return null
        if (sourceFolders.deckDir?.let { Files.isDirectory(it) } == true) return null
        return try {
            ThemeSourceDocument.open(document, withImages = true)
        } catch (_: IOException) {
            null
        }
    }

    private fun copyFiles() {
        // A return slide that stays one can show other images on the elements of its hub.
        val byId = slides.associateBy { it.id }
        val sources = slides.flatMapTo(LinkedHashSet()) { ZoomNavigation.resolveReprise(it, byId).imageSources() }
        val missing = sources.filter { src ->
            val copy = original(src)?.let { copyOf(src, it) }
            if (copy != null) renamed[src] = copy
            copy == null
        }
        missingFiles = missing.size
        // Under its old name, a missing file could show an unrelated picture of this deck. The names come after all
        // copies, and each one is used once, so it cannot show another picture of these slides either.
        val used = HashSet<String>()
        for (src in missing) renamed[src] = freeName(src, used).also { used += locations(it) }
        val known = DeckFontFamilyChoices.declaredFamilies(sourceDeck.fonts + BundledFontCatalog.AllBundled)
        val families = DeckFontReferences.of(fontSample(adapted(slides, target, targetThemeName))).map { it.family }
        // A family that the source deck does not have either is no loss.
        fonts.prepare(families.filter { DeckFontFamilyChoices.isDeclared(it, known) })
    }

    private fun adapted(slides: List<SlideSpec>, target: DeckDocument, themeName: String?): List<AdaptedSlide> =
        copied.zip(slides) { one, slide -> DeckSlidePaste.adapt(one, slide, target, themeName) }

    /** The edit: [document] with the slides after [afterSlideId], or at the end, and the ids of the new slides. */
    fun pasteInto(
        document: DeckDocument,
        afterSlideId: String?,
        reservedIds: Set<String> = emptySet(),
        themeName: String? = targetThemeName,
    ): Pair<DeckDocument, List<String>> {
        val deckFonts = fonts.addTo(document.fonts)
        val adapted = adapted(slides.map { DeckSlidePaste.withImageSources(it, renamed) }, document, themeName)
        val spelled = fonts.respell(fontSample(adapted), deckFonts)
        val styles = spelled.themes.getValue(SAMPLE).typography
        val ready = adapted.zip(spelled.slides) { one, slide -> AdaptedSlide(slide, styles, one.palettes) }
        return DeckSlidePaste.pasteInOtherDeck(document.copy(fonts = deckFonts), copied, ready, afterSlideId, reservedIds, themeName)
    }

    /** Removes the files that [prepare] copied, and the folders that it made for them. */
    fun discard() {
        fonts.discard()
        while (created.isNotEmpty()) {
            // A folder that holds something else by now is not empty, so it stays.
            created.removeAt(created.lastIndex).let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    /** A deck with only the slides and styles of [adapted], for the font functions, which work on a whole deck. */
    private fun fontSample(adapted: List<AdaptedSlide>): DeckDocument {
        val styles = adapted.fold(emptyMap<String, TextStyleOverride>()) { all, one -> all + one.styles }
        return DeckDocument(id = SAMPLE, themes = mapOf(SAMPLE to DeckThemeSpec(typography = styles)), slides = adapted.map { it.slide })
    }

    /** A file of the source deck: on disk, or in the app for a built-in deck. */
    private sealed interface Original {
        class OnDisk(val path: Path) : Original

        class InApp(val bytes: ByteArray) : Original
    }

    private fun Original.sameAs(file: Path): Boolean = when (this) {
        is Original.OnDisk -> Files.mismatch(path, file) == -1L
        is Original.InApp -> Files.size(file) == bytes.size.toLong() && Files.readAllBytes(file).contentEquals(bytes)
    }

    private fun Original.sameAs(other: ByteArray): Boolean = when (this) {
        is Original.OnDisk -> Files.size(path) == other.size.toLong() && Files.readAllBytes(path).contentEquals(other)
        is Original.InApp -> bytes.contentEquals(other)
    }

    /** The file that the source deck shows for [src], or `null` when there is none. */
    private fun original(src: String): Original? = try {
        val id = sourceDeck.id
        val inFolders = DocumentDeckLintAssets.resolveAssetPathOnDisk(id, src, sourceFolders.deckDir, sourceFolders.assetsDir)
        val file = inFolders ?: Path.of(src).takeIf { it.isAbsolute && Files.isRegularFile(it) }
        when {
            file == null -> DocumentDeckLintAssets.classpathAsset(id, src)?.let(Original::InApp)
            // A deck from somebody else must not bring other files of this computer into the target deck.
            leavesFolder(src, inFolders) && file.fileName.toString().substringAfterLast('.', "").lowercase() !in PICTURES -> null
            else -> Original.OnDisk(file)
        }
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    }

    private fun leavesFolder(src: String, inFolders: Path?): Boolean = inFolders == null || ".." in src.split('/', '\\')

    /** The `src` of a file in the target deck with the content of [original], copied there when needed, or `null`. */
    private fun copyOf(src: String, original: Original): String? = try {
        places(src).firstNotNullOfOrNull { place ->
            val present = inTarget(place)
            val inApp = if (present == null) DocumentDeckLintAssets.classpathAsset(target.id, place) else null
            when {
                present != null -> place.takeIf { original.sameAs(present) }
                inApp != null -> place.takeIf { original.sameAs(inApp) }
                // A slide of the target deck misses this file. The copy must not fill in for it.
                isNamedInTarget(place) -> null
                else -> place.takeIf { write(original, it) }
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    }

    /** [src] itself, or another name when the target deck has something under that name, or [used] has one of its [locations]. */
    private fun freeName(src: String, used: Set<String>): String = try {
        val taken = { place: String ->
            locations(place).any { it in used } || inTarget(place) != null || DocumentDeckLintAssets.classpathAsset(target.id, place) != null || isNamedInTarget(place)
        }
        if (!taken(src)) src else places(src).firstOrNull { !taken(it) } ?: src
    } catch (_: IOException) {
        src
    } catch (_: InvalidPathException) {
        src
    }

    private fun inTarget(src: String): Path? =
        DocumentDeckLintAssets.resolveAssetPathOnDisk(target.id, src, targetFolders.deckDir, targetFolders.assetsDir)

    private fun isNamedInTarget(place: String): Boolean = locations(place).any { it in namedInTarget }

    /**
     * Where the target deck looks for [src], whether a file is there or not. Two spellings of one file, such as
     * `logo.png` and `./logo.png`, share a location. So do two letter cases, which are one file on most computers.
     */
    private fun locations(src: String): Set<String> = try {
        val clean = src.trim().removePrefix("/")
        listOfNotNull(assetsRoot(), targetFolders.deckDir)
            .mapTo(HashSet()) { it.resolve(clean).toAbsolutePath().normalize().toString().lowercase() }
    } catch (_: IOException) {
        emptySet() // The id of the target deck cannot name a folder.
    } catch (_: InvalidPathException) {
        emptySet()
    }

    /**
     * The names to try for a copy of [src]: its own path, then `name-2`, `name-3` and so on in the same folder. A path
     * that leaves the deck's folder keeps only its file name. The names are spelled as on disk: `Logo.png` and
     * `logo.png` are two files on Linux, but a `.ciacola` document cannot hold both.
     */
    private fun places(src: String): Sequence<String> {
        val parts = src.trim().split('/', '\\').filter { it.isNotEmpty() && it != "." }
        val name = parts.lastOrNull()?.takeIf { it != ".." } ?: return emptySequence()
        val inside = ".." !in parts && !isAbsoluteFile(src)
        val folder = if (inside) parts.dropLast(1) else emptyList()
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val names = sequenceOf(name) + (2..MAX_PLACES).asSequence().map { "${name.take(dot)}-$it${name.drop(dot)}" }
        return names.map { spelledOnDisk(folder + it) }
    }

    /** Whether [src] is the full path of a file. A path that only starts with `/` counts from the assets folder. */
    private fun isAbsoluteFile(src: String): Boolean =
        Path.of(src).isAbsolute &&
            DocumentDeckLintAssets.resolveAssetPathOnDisk(sourceDeck.id, src, sourceFolders.deckDir, sourceFolders.assetsDir) == null &&
            Files.isRegularFile(Path.of(src))

    private fun spelledOnDisk(parts: List<String>): String {
        var folder = assetsRoot()?.takeIf { Files.isDirectory(it) }
        return parts.joinToString("/") { part ->
            val names = folder?.toFile()?.list().orEmpty()
            val spelled = if (part in names) part else names.firstOrNull { it.equals(part, ignoreCase = true) } ?: part
            folder = folder?.resolve(spelled)?.takeIf { Files.isDirectory(it) }
            spelled
        }
    }

    /** The assets folder of the target deck. A deck that has none yet gets one next to its file. */
    private fun assetsRoot(): Path? =
        targetFolders.assetsDir ?: targetFolders.deckDir?.resolve("${GoogleFontsPathGuard.requireDeckId(target.id)}.assets")

    /** Writes [original] to the new file [place] in the assets folder. Returns `false` when a file has that name by now. */
    private fun write(original: Original, place: String): Boolean {
        val root = assetsRoot() ?: throw IOException("The deck has no folder.")
        makeFolders(root)
        val file = GoogleFontsPathGuard.resolveInside(root, *place.split('/').toTypedArray())
        makeFolders(file.parent)
        try {
            when (original) {
                is Original.OnDisk -> Files.copy(original.path, file)
                is Original.InApp -> original.bytes.inputStream().use { Files.copy(it, file) }
            }
        } catch (_: FileAlreadyExistsException) {
            return false
        } catch (error: IOException) {
            // A full disk can leave a part of the file.
            runCatching { Files.deleteIfExists(file) }
            throw error
        }
        created.add(file) // `+=` would add the parts of the path.
        return true
    }

    /** Creates [folder] and the folders above it, and remembers the new ones for [discard]. */
    private fun makeFolders(folder: Path) {
        val missing = generateSequence(folder) { it.parent }.takeWhile { !Files.exists(it) }.toList().asReversed()
        Files.createDirectories(folder)
        missing.forEach { created.add(it) }
    }

    private companion object {
        const val MAX_PLACES = 1_000
        const val SAMPLE = "sample"
        val PICTURES = setOf("png", "apng", "jpg", "jpeg", "gif", "webp", "avif", "heic", "heif", "bmp", "svg")
    }
}
