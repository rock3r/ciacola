package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.FontTableInspector
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * The deck that fonts are embedded into: the folder that holds the `.deck.json`, the deck id, and the
 * assets folder in [deckDir] that the deck already has, if any. A renamed deck's folder is not named
 * after its id.
 */
data class GoogleFontsDeckLocation(val deckDir: Path, val deckId: String, val existingAssetsDir: Path? = null) {
    internal val assetsDirName: String
        get() = existingAssetsDir?.fileName?.toString() ?: "${GoogleFontsPathGuard.requireDeckId(deckId)}.assets"

    /**
     * The deck's assets folder, or `<deckDir>/<deckId>.assets` when it has none yet. A declared `src`
     * such as `fonts/bitter/Bitter[wght].ttf` resolves there.
     */
    val assetsDir: Path
        get() = deckDir.resolve(assetsDirName)
}

/** One family in the deck's assets folder: its folder and the declarations built from its font files. */
data class EmbeddedGoogleFont(val family: GoogleFontFamily, val dir: Path, val declarations: List<DeckFontDeclaration>, val fromNetwork: Boolean)

/** The result of [GoogleFontEmbedder.embed]. [committed] is `false` when the deck already had exactly these fonts and roles. */
data class GoogleFontEmbedResult(val fonts: List<EmbeddedGoogleFont>, val committed: Boolean)

/**
 * Embeds Google Fonts families in a deck.
 *
 * For each family, the embedder gets the files from [cache] (downloading them only when the cache
 * has no good copy), copies the unmodified `.ttf` files and the license file to
 * `<deckId>.assets/fonts/<slug>/`, and builds one [DeckFontDeclaration] per file from the font
 * bytes. Then it adds the declarations, and the optional Display, Body and Code role mapping, to the
 * deck in one [DeckDocumentStore] edit, so one undo removes them. Undo leaves the copied files in
 * place, so redo needs no download.
 *
 * Fonts are never subset or changed, and a font folder that is already in the deck is never changed
 * or deleted, so undo always finds the files that the earlier document names. When any step fails,
 * the embedder removes the folders it created, so the deck is as it was.
 */
class GoogleFontEmbedder(private val cache: GoogleFontsCache) {
    /**
     * Embeds [families] in the deck at [location] and commits them to [store] in one edit named
     * [label]: [prepare], then [PreparedGoogleFonts.commit]. [roles] maps each role to one of the
     * families (or to a family the deck already declares) in the theme [themeName], which defaults
     * to the deck's default theme.
     *
     * Blocks while it downloads and copies. A UI caller runs [prepare] off the UI thread and
     * [PreparedGoogleFonts.commit] on it instead. Throws [GoogleFontsException] with a message for
     * the author when it fails.
     */
    fun embed(
        store: DeckDocumentStore,
        location: GoogleFontsDeckLocation,
        families: List<GoogleFontFamily>,
        roles: Map<FontRole, String> = emptyMap(),
        themeName: String? = null,
        label: String = defaultLabel(families),
        onProgress: (GoogleFontsProgress) -> Unit = {},
    ): GoogleFontEmbedResult = prepare(location, families, onProgress).commit(store, roles, themeName, label)

    /**
     * Gets [families] from the cache (downloading what it lacks) and copies them into the deck at
     * [location], without changing the document. Blocks: call it off the UI thread. On failure,
     * nothing is left in the deck folder.
     */
    fun prepare(
        location: GoogleFontsDeckLocation,
        families: List<GoogleFontFamily>,
        onProgress: (GoogleFontsProgress) -> Unit = {},
    ): PreparedGoogleFonts {
        require(families.isNotEmpty()) { "Pick at least one font family to embed." }
        val installs = mutableListOf<Install>()
        try {
            for (family in families.distinctBy { it.slug }) {
                val cached = cache.fetch(family, onProgress)
                installs += install(cached, location)
            }
        } catch (error: Throwable) {
            installs.asReversed().forEach { it.rollBack() }
            throw error
        }
        return PreparedGoogleFonts(installs)
    }

    /**
     * Families copied into a deck by [prepare] but not yet in its document. Call [commit] to add
     * them in one undoable edit, or [discard] to remove the copied files.
     */
    class PreparedGoogleFonts internal constructor(private val installs: List<Install>) {
        val fonts: List<EmbeddedGoogleFont>
            get() = installs.map { it.font }

        /**
         * Adds the fonts, and the [roles] mapping in the theme [themeName], to [store] in one edit
         * named [label]. [then] changes the document further in the same edit, so a caller that
         * embeds a family to use it (such as a Font cycle list) needs one undo step, not two. Call it
         * on the thread that owns [store]. When the deck refuses the edit, the copied files are
         * removed and [GoogleFontsException] is thrown.
         */
        fun commit(
            store: DeckDocumentStore,
            roles: Map<FontRole, String> = emptyMap(),
            themeName: String? = null,
            label: String = defaultLabel(fonts.map { it.family }),
            then: (DeckDocument) -> DeckDocument = { it },
        ): GoogleFontEmbedResult {
            try {
                val declarations = fonts.associate { it.family.family to it.declarations }
                val edit = { document: DeckDocument -> then(GoogleFontDeckEdit.apply(document, declarations, roles, themeName)) }
                val before = store.committedDocument
                val after = try {
                    edit(before)
                } catch (error: IllegalArgumentException) {
                    throw GoogleFontsException(GoogleFontsException.Reason.Rejected, error.message ?: "The fonts cannot be applied to this deck.", error)
                }
                if (after == before) {
                    return GoogleFontEmbedResult(fonts, committed = false)
                }
                if (!store.edit(label, edit)) {
                    val reason = store.lastRejectedEditErrors.firstOrNull()?.message ?: "the deck is read-only or the result would not load"
                    throw GoogleFontsException(GoogleFontsException.Reason.Rejected, "The deck did not accept the fonts: $reason")
                }
                return GoogleFontEmbedResult(fonts, committed = true)
            } catch (error: Throwable) {
                discard()
                throw error
            }
        }

        /** Removes the folders [prepare] created. Folders that were already there are left as they were. */
        fun discard() {
            installs.asReversed().forEach { it.rollBack() }
        }
    }

    /**
     * Copies the files of [cached] to `<deckId>.assets/fonts/<slug>/` and builds the declarations.
     *
     * A folder that already holds exactly these files is reused. The embedder never changes or
     * deletes a folder that is already there, because the deck's undo history can still point at its
     * files. When `<slug>/` holds other files, the family goes to the first free folder of
     * `<slug>-<revision>/`, `<slug>-<revision>-2/`, and so on.
     */
    @OptIn(ExperimentalPathApi::class)
    private fun install(cached: CachedGoogleFont, location: GoogleFontsDeckLocation): Install {
        val slug = GoogleFontsPathGuard.requireSlug(cached.family.slug)
        val deckDir = createDirectories(location.deckDir)
        val assets = GoogleFontsPathGuard.resolveInside(deckDir, location.assetsDirName)
        // The innermost folder comes first, so it is empty when the one around it is removed.
        val missingRoots = listOf(assets.resolve(FONTS_DIR_NAME), assets).filterNot { Files.exists(it) }
        val fontsRoot = GoogleFontsPathGuard.resolveInside(createDirectories(assets), FONTS_DIR_NAME)
        createDirectories(fontsRoot)
        val wanted = cached.manifest.fonts + cached.manifest.license
        fun holdsExactly(dir: Path) = wanted.all { entry ->
            runCatching { verifyFile(GoogleFontsPathGuard.resolveInside(dir, entry.name), entry, isFont = entry != cached.manifest.license) }
                .getOrDefault(false)
        }

        val revision = cached.manifest.revision.take(REVISION_SUFFIX_LENGTH)
        val candidates = sequenceOf(slug, "$slug-$revision") + (2..MAX_FOLDER_ATTEMPTS).asSequence().map { "$slug-$revision-$it" }
        var folder: String? = null
        for (name in candidates) {
            val dir = GoogleFontsPathGuard.resolveInside(fontsRoot, name)
            if (Files.isDirectory(dir) && holdsExactly(dir)) {
                return Install(EmbeddedGoogleFont(cached.family, dir, declarationsFor(cached, name), cached.fromNetwork), created = null, createdRoots = emptyList())
            }
            if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                folder = name
                break
            }
        }
        folder ?: throw GoogleFontsException(
            GoogleFontsException.Reason.Disk,
            "Could not find a free folder for ${cached.family.family} in the deck. Remove unused font folders and try again.",
        )
        val target = GoogleFontsPathGuard.resolveInside(fontsRoot, folder)

        val staging = GoogleFontsPathGuard.resolveInside(fontsRoot, ".$folder.partial-${UUID.randomUUID()}")
        try {
            createDirectories(staging)
            for (entry in wanted) {
                val copy = staging.resolve(GoogleFontsPathGuard.requireFileName(entry.name))
                try {
                    Files.copy(cached.dir.resolve(entry.name), copy)
                } catch (error: IOException) {
                    throw diskError("Could not copy ${entry.name} into the deck.", error)
                }
                if (!verifyFile(copy, entry, isFont = entry != cached.manifest.license)) {
                    throw GoogleFontsException(GoogleFontsException.Reason.Integrity, "The copy of ${entry.name} in the deck does not match the downloaded file.")
                }
            }
            try {
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (error: IOException) {
                throw diskError("Could not move the new font files into the deck.", error)
            }
            return Install(EmbeddedGoogleFont(cached.family, target, declarationsFor(cached, folder), cached.fromNetwork), created = target, createdRoots = missingRoots)
        } catch (error: Throwable) {
            runCatching { staging.deleteRecursively() }
            deleteEmpty(missingRoots)
            throw error
        }
    }

    /** One declaration per font file of [cached], built from the font bytes, with `src` in `fonts/<folder>/`. */
    private fun declarationsFor(cached: CachedGoogleFont, folder: String): List<DeckFontDeclaration> =
        cached.manifest.fonts.map { entry ->
            val bytes = Files.readAllBytes(cached.dir.resolve(entry.name))
            declarationFor(cached.family.family, "$FONTS_DIR_NAME/$folder/${entry.name}", bytes, cached.manifest.faces[entry.name])
        }

    /**
     * A folder this embed put in the deck ([created]), or `null` when it reused one, until the edit is done.
     * [createdRoots] are the folders around it that it had to make, innermost first.
     */
    @OptIn(ExperimentalPathApi::class)
    internal class Install(val font: EmbeddedGoogleFont, private val created: Path?, private val createdRoots: List<Path>) {
        fun rollBack() {
            created?.let { runCatching { it.deleteRecursively() } }
            deleteEmpty(createdRoots)
        }
    }

    companion object {
        /** The folder inside `<deckId>.assets/` that holds one folder per family. */
        const val FONTS_DIR_NAME: String = "fonts"

        /** Deletes [folders] in order. One that holds something by now stays. */
        private fun deleteEmpty(folders: List<Path>) = folders.forEach { runCatching { Files.deleteIfExists(it) } }

        private const val REVISION_SUFFIX_LENGTH = 8
        private const val MAX_FOLDER_ATTEMPTS = 50

        /** An embedder that downloads with [HttpGoogleFontsTransport] at [catalog]'s revision into the app cache. */
        fun forCatalog(catalog: GoogleFontsCatalog, transport: GoogleFontsTransport = HttpGoogleFontsTransport()): GoogleFontEmbedder =
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, revisionOf(catalog))))

        /**
         * The revision to download from: the commit the catalog was generated from, so the files
         * match the catalog's metadata. A catalog without a recorded commit uses `main`.
         */
        fun revisionOf(catalog: GoogleFontsCatalog): String = catalog.source?.revision?.takeIf { it.isNotBlank() } ?: "main"

        fun defaultLabel(families: List<GoogleFontFamily>): String =
            if (families.size == 1) "Embed font “${families.single().family}”" else "Embed ${families.size} fonts"

        /**
         * The declaration for one font file. A font with a `wght` axis is `variable`; any other
         * font has the static weight from its `OS/2` table, except for some light fonts ([staticWeight]).
         * The italic flag comes from the font's `OS/2` table, then from `METADATA.pb`.
         */
        fun declarationFor(family: String, src: String, bytes: ByteArray, face: GoogleFontFaceInfo? = null): DeckFontDeclaration {
            val inspection = FontTableInspector.inspect(bytes)
            val italic = inspection.os2IsItalic ?: (face?.style == "italic")
            return if (inspection.weightAxis != null) {
                DeckFontDeclaration(family = family, src = src, italic = italic, variable = true)
            } else {
                val weight = staticWeight(inspection.os2WeightClass, face?.weight).coerceIn(1, 1000)
                DeckFontDeclaration(family = family, src = src, weight = weight, italic = italic)
            }
        }

        /**
         * The weight of a static font whose `OS/2` table has [os2] and whose `METADATA.pb` entry has [published].
         * Many older Google Fonts files, such as Prompt, have 250 for Thin and 275 for ExtraLight in the table, to
         * avoid false bold text on old Windows versions. Text of weight 200 would then draw with Thin. So the
         * published weight wins when both are lighter than Regular.
         */
        private fun staticWeight(os2: Int?, published: Int?): Int = when {
            os2 == null -> published ?: REGULAR_WEIGHT
            published != null && os2 < REGULAR_WEIGHT && published < REGULAR_WEIGHT -> published
            else -> os2
        }

        private const val REGULAR_WEIGHT = 400
    }
}
