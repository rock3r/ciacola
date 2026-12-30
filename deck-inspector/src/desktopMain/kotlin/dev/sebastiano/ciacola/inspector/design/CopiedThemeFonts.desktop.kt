package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsDeckLocation
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPathGuard
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontReferences
import dev.sebastiano.ciacola.document.DeckFontRename
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.render.documentFontFile
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The fonts that the themes of [source] need in [target], for *Copy themes from another deck*, or that one
 * of its slides needs there, for *Paste Slide*.
 *
 * [prepare] copies the font files next to the target deck and collects the declarations to add. A
 * family that [target] declares is left alone. A family that cannot be added whole, with its files
 * and its fallback, is not added at all: [notCopied] names it. Undo leaves the copied files in
 * place, so redo finds them.
 *
 * [sourceDir] is where the source deck's fonts load from. [targetDir] is the folder of the target
 * deck, and [targetAssetsDir] is its assets folder, if it has one.
 */
internal class CopiedThemeFonts(
    private val source: DeckDocument,
    private val sourceDir: Path?,
    private val target: DeckDocument,
    private val targetDir: Path?,
    private val targetAssetsDir: Path? = null,
) {
    private val added = mutableListOf<DeckFontDeclaration>()
    private val created = mutableListOf<Path>()

    /** The families that the themes name but that could not be added. */
    val notCopied = linkedSetOf<String>()

    /** Copies the files for [families], which are the ones that the source themes name unless the caller names others. */
    fun prepare(families: List<String> = themeFamilies()): CopiedThemeFonts = apply {
        // With no fonts in either deck, the themes draw here as they do in their own deck.
        if (source.fonts.isEmpty() && target.fonts.isEmpty()) return@apply
        families.distinct().forEach { if (!declare(it, emptySet())) notCopied += it }
    }

    private fun themeFamilies(): List<String> = source.themes.values.flatMap { it.typography.values }.mapNotNull { it.font }

    /** [fonts] with the new declarations after them. */
    fun addTo(fonts: List<DeckFontDeclaration>): List<DeckFontDeclaration> {
        val declared = DeckFontFamilyChoices.declaredFamilies(fonts)
        val all = fonts + added.filter { !DeckFontFamilyChoices.isDeclared(it.family, declared) }
        return fonts + all.drop(fonts.size).map { it.copy(fallback = it.fallback?.let { name -> spelled(name, all) }) }
    }

    /** [theme] with its fonts spelled as [fonts] declares them, because the deck check compares names exactly. */
    fun respell(theme: DeckThemeSpec, fonts: List<DeckFontDeclaration>): DeckThemeSpec =
        theme.copy(typography = theme.typography.mapValues { (_, style) -> style.copy(font = style.font?.let { spelled(it, fonts) }) })

    /** [document] with every font name in its themes and slides spelled as [fonts] declares it (see the other [respell]). */
    fun respell(document: DeckDocument, fonts: List<DeckFontDeclaration>): DeckDocument =
        DeckFontRename.apply(document) { spelled(it, fonts) }

    /** What the author needs to know about the fonts of [document], the deck after the copy; empty when all is well. */
    fun statusNote(document: DeckDocument): String = buildString {
        if (notCopied.isNotEmpty()) {
            append(" These fonts could not be copied: ${notCopied.joinToString(", ")}. Add them to this deck, or pick other fonts.")
        }
        // The deck check skips fonts until a deck declares one, so older missing names show up now.
        if (target.fonts.isEmpty() && document.fonts.isNotEmpty()) {
            val declared = DeckFontFamilyChoices.declaredFamilies(document.fonts)
            val undeclared = DeckFontReferences.of(document).map { it.family }.distinct() - declared.toSet() - notCopied
            if (undeclared.isNotEmpty()) append(" This deck also names fonts that it does not declare: ${undeclared.joinToString(", ")}.")
        }
    }

    /** Removes the files that [prepare] copied, when the deck did not take the edit. */
    fun discard() = discardFrom(0)

    private fun discardFrom(index: Int) {
        while (created.size > index) created.removeAt(created.lastIndex).let { runCatching { Files.deleteIfExists(it) } }
    }

    /** Adds [family] and its fallbacks, unless a deck font covers it. Returns `false` when it cannot. */
    private fun declare(family: String, parents: Set<String>): Boolean {
        if (DeckFontFamilyChoices.isDeclared(family, DeckFontFamilyChoices.declaredFamilies(target.fonts + added))) return true
        if (parents.any { DeckFontFamilyChoices.sameFamily(it, family) }) return false
        val faces = facesOf(family)
        if (faces.isEmpty() || faces.any { it.system && it.fallback.isNullOrBlank() }) return false
        val firstCreated = created.size
        val firstAdded = added.size
        val copied = faces.mapNotNull { if (it.system) it else withFile(it) }
        val complete = copied.size == faces.size &&
            faces.mapNotNull { it.fallback }.filter { it.isNotBlank() }.distinct().all { declare(it, parents + family) }
        if (!complete) {
            discardFrom(firstCreated)
            // A fallback that went well before another one failed goes too: its files are gone.
            while (added.size > firstAdded) added.removeAt(added.lastIndex)
            return false
        }
        // The themes use it as a text font. As the emoji font it would also change the deck's other text.
        added += copied.map { it.copy(role = null) }
        return true
    }

    /** The faces of [family] in the source deck, or the built-in ones when that deck does not declare it. */
    private fun facesOf(family: String): List<DeckFontDeclaration> =
        listOf(source.fonts, BundledFontCatalog.AllBundled).firstNotNullOfOrNull { fonts ->
            val name = spelled(family, fonts)
            fonts.filter { it.family == name }.ifEmpty { null }
        }.orEmpty()

    /** [face] with a `src` that loads the same file in the target deck, or `null` when there is none. */
    private fun withFile(face: DeckFontDeclaration): DeckFontDeclaration? {
        val src = face.src?.trim()?.removePrefix("/")?.takeIf { it.isNotEmpty() } ?: return null
        val file = documentFontFile(source, sourceDir?.toString(), src)?.toPath()
            ?: return face.takeIf { BundledFontCatalog.AllBundled.any { it.src == src } || ClasspathFontResourceLoader().exists(src) }
        return try {
            targetPaths(src).firstOrNull { candidate ->
                val present = documentFontFile(target, (targetAssetsDir ?: targetDir)?.toString(), candidate)?.toPath()
                when {
                    present != null -> Files.mismatch(present, file) == -1L
                    // A font of the deck whose file is missing must not start to draw with this one.
                    target.fonts.any { it.src?.trim()?.removePrefix("/").equals(candidate, ignoreCase = true) } -> false
                    else -> copyIntoDeck(file, candidate)
                }
            }?.let { face.copy(src = it) }
        } catch (error: IOException) {
            null
        }
    }

    /**
     * The places to try for a copy of [src]. A font that is not at its own path is looked up by its
     * file name at the top of the deck's folders. So a copy never goes there, where other fonts would
     * find it, and a second place has another file name too.
     */
    private fun targetPaths(src: String): Sequence<String> {
        val parts = src.split('/').filter { it.isNotEmpty() && it != "." }
        val name = parts.lastOrNull() ?: return emptySequence()
        val folder = parts.dropLast(1).joinToString("/").ifEmpty { "fonts" }
        val stem = name.substringBeforeLast('.')
        val extension = name.removePrefix(stem)
        return sequenceOf("$folder/$name") + (2..MAX_PLACES).asSequence().map { "$folder-$it/$stem-$it$extension" }
    }

    /** Copies [file], and the license next to it, to [src] in the target deck's assets folder. */
    private fun copyIntoDeck(file: Path, src: String): Boolean {
        val location = GoogleFontsDeckLocation(targetDir ?: throw IOException("The deck has no folder."), target.id, targetAssetsDir)
        val copy = GoogleFontsPathGuard.resolveInside(location.deckDir, location.assetsDir.fileName.toString(), *src.split('/').toTypedArray())
        Files.createDirectories(copy.parent)
        copyNew(file, copy)
        for (name in DeckFontLicense.LICENSE_FILES) {
            val license = file.resolveSibling(name)
            val licenseCopy = copy.resolveSibling(name)
            if (Files.isRegularFile(license) && !Files.exists(licenseCopy)) copyNew(license, licenseCopy)
        }
        return true
    }

    /** Copies [from] to [to], and never replaces a file. */
    private fun copyNew(from: Path, to: Path) {
        try {
            Files.copy(from, to)
        } catch (error: FileAlreadyExistsException) {
            throw error
        } catch (error: IOException) {
            // A full disk can leave a part of the file.
            runCatching { Files.deleteIfExists(to) }
            throw error
        }
        created.add(to) // `+=` would add the parts of the path.
    }

    private companion object {
        const val MAX_PLACES = 50

        /** [family] as [fonts] spells it, or as it is when [fonts] does not declare it. */
        fun spelled(family: String, fonts: List<DeckFontDeclaration>): String {
            val declared = DeckFontFamilyChoices.declaredFamilies(fonts)
            return if (family in declared) family else DeckFontFamilyChoices.declaredName(family, declared) ?: family
        }
    }
}
