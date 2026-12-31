package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsDeckLocation
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.effectiveRecoveryDir
import dev.sebastiano.ciacola.core.paths.existingDeckAssetsFolder
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.decodeDeckBytes
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.document.restoreDeckFile
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

const val DECKS_DIR_SYSTEM_PROPERTY: String = "ciacola.decks.dir"
const val RECOVERY_DIR_SYSTEM_PROPERTY: String = CiacolaAppPaths.RECOVERY_DIR_PROPERTY

/**
 * Location from which a `<deckId>.deck.json` document is opened:
 * - [File]: writable tracked `<deckId>.deck.json` under `-Dciacola.decks.dir` (authoring enabled via `DeckFileSync`).
 * - [Resource]: packaged classpath `decks/<deckId>.deck.json` (strictly read-only; edits rejected).
 */
@Immutable
sealed interface DeckSource {
    @Immutable
    data class File(
        /** The deck file that Studio edits. For a deck from a [document], it is the unpacked file. */
        val file: Path,
        /** The folder of the images and fonts. In an open deck session it stays the same, and it may not exist yet. */
        val assetsDir: Path?,
        /** The `.ciacola` document that the deck comes from, or `null` for a deck file of its own. */
        val document: Path? = null,
        /** Whether [file] is a temporary copy of a [document] that can only be viewed. What is written beside it is lost. */
        val isView: Boolean = false,
    ) : DeckSource {
        /** Where the deck is for the user. Show and store this path, never the one of an unpacked file. */
        val place: Path get() = document ?: file
    }

    @Immutable
    data class Resource(
        val resourcePath: String,
        val assetsResourceDir: String,
    ) : DeckSource
}

/**
 * Resolves the [DeckSource] for [entry]:
 * - When [DeckEntry.externalFilePath] is set (for arbitrary external `.deck.json` files or newly
 *   discovered non-built-in decks), opens [DeckSource.File] on that path alongside its sibling
 *   `<stem>.assets` (or `<id>.assets`) directory. For a `.ciacola` document, the file is the document itself:
 *   `openDocumentSession` unpacks it.
 * - Otherwise, when `-Dciacola.decks.dir` is set and `<dir>/<deckId>.deck.json` exists and is
 *   writable, opens [DeckSource.File] on that file; else opens [DeckSource.Resource] read-only.
 */
fun resolveDeckSource(
    entry: DeckEntry,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
    fileOps: AtomicFileOps = NativeAtomicFileOps,
): DeckSource {
    val externalPathRaw = entry.externalFilePath?.trim()?.takeIf { it.isNotEmpty() }
    if (externalPathRaw != null) {
        val normalized = Path.of(externalPathRaw).toAbsolutePath().normalize()
        // Unpacking takes time, so only opening the deck does it.
        if (isCiacolaDocument(normalized)) return DeckSource.File(normalized, assetsDir = null, document = normalized)
        return DeckSource.File(file = normalized, assetsDir = existingDeckAssetsFolder(normalized, entry.id))
    }
    val rawDir = decksDirProperty?.trim()?.takeIf { it.isNotEmpty() }
    if (rawDir != null) {
        val candidate = runCatching { Path.of(rawDir).resolve("${entry.id}.deck.json") }.getOrNull()
        // Without this, a save that did not end would open the deck that comes with the app instead.
        if (candidate != null && !Files.isRegularFile(candidate)) restoreDeckFile(candidate, fileOps, waitMs = 200L)
        if (candidate != null && Files.isRegularFile(candidate) && Files.isWritable(candidate)) {
            val normalized = candidate.toAbsolutePath().normalize()
            return DeckSource.File(file = normalized, assetsDir = existingDeckAssetsFolder(normalized, entry.id))
        }
    }
    return DeckSource.Resource(
        resourcePath = entry.resourcePath,
        assetsResourceDir = entry.assetsResourceDir,
    )
}

/** Where Google fonts are added to the deck [deckId] in this file: the assets folder that its images use. */
internal fun DeckSource.File.googleFontsLocation(deckId: String): GoogleFontsDeckLocation =
    GoogleFontsDeckLocation(file.toAbsolutePath().normalize().parent, deckId, assetsDir)

/**
 * Resolves the configured decks directory from `-Dciacola.decks.dir`, or the repository's default
 * `deck/src/desktopMain/resources/decks` directory when running from the workspace.
 */
fun resolveDefaultDecksDirectory(
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
): Path? {
    val explicit = decksDirProperty?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) {
        val p = Path.of(explicit).toAbsolutePath().normalize()
        if (Files.isDirectory(p)) return p
    }
    val repoCandidate = Path.of("deck/src/desktopMain/resources/decks")
    if (Files.isDirectory(repoCandidate)) return repoCandidate.toAbsolutePath().normalize()
    val moduleCandidate = Path.of("src/desktopMain/resources/decks")
    if (Files.isDirectory(moduleCandidate)) return moduleCandidate.toAbsolutePath().normalize()
    return null
}

/**
 * The decks folder in which a command line tool looks up a deck id: [dirArg] (`--dir`), or the
 * default one when it is blank. A named folder that does not exist is an error. Falling back to the
 * repository decks there would read, or change, another deck than the one the command names.
 */
internal fun requestedDecksDirectory(dirArg: String?): Path? {
    val explicit = dirArg?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it).toAbsolutePath().normalize() }
    require(explicit == null || Files.isDirectory(explicit)) { "Decks folder not found: $explicit" }
    return explicit ?: resolveDefaultDecksDirectory(dirArg)
}

/**
 * Resolves the app-scoped recovery root directory outside `.storyboard/`.
 *
 * An explicit [overrideProperty] (`-Dciacola.recovery.dir`) wins; otherwise this delegates to
 * [CiacolaAppPaths.recoveryDir] (`<dataDir>/recovery`, honouring `-Dciacola.home.dir` and
 * `-Dciacola.data.dir`), falling back to a pre-existing legacy recovery root from earlier releases
 * while the new location has not been created yet.
 */
fun resolveAppDataRecoveryRoot(
    overrideProperty: String? = System.getProperty(RECOVERY_DIR_SYSTEM_PROPERTY),
    appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
    isDirectory: (Path) -> Boolean = Files::isDirectory,
): Path {
    val explicit = overrideProperty?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) {
        return Path.of(explicit).toAbsolutePath().normalize()
    }
    return appPaths.effectiveRecoveryDir(isDirectory)
}

/**
 * Loads and decodes a classpath [DeckDocument] for [entry].
 */
fun loadClasspathDeckDecodeResult(
    entry: DeckEntry,
    classLoader: ClassLoader = AllDocumentDecks::class.java.classLoader,
): DeckDecodeResult {
    val stream = classLoader.getResourceAsStream(entry.resourcePath)
        ?: return DeckDecodeResult.Failure(
            listOf(
                dev.sebastiano.ciacola.document.DocumentIssue(
                    severity = dev.sebastiano.ciacola.document.IssueSeverity.LoadError,
                    code = "RESOURCE_NOT_FOUND",
                    address = entry.resourcePath,
                    message = "Classpath deck resource not found: ${entry.resourcePath}",
                ),
            ),
        )
    val rawText = stream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
    return DeckDocumentCodec.decode(
        rawText = rawText,
        specimens = entry.specimens,
        migrations = DeckMigrations.Default,
    )
}

/**
 * Loads a [DeckDocument] from the classpath, throwing if the bundled resource is missing or invalid.
 */
fun loadClasspathDeckDocument(entry: DeckEntry): DeckDocument =
    when (val decoded = loadClasspathDeckDecodeResult(entry)) {
        is DeckDecodeResult.Success -> decoded.document
        is DeckDecodeResult.Failure -> error(
            "Bundled deck resource '${entry.resourcePath}' failed validation: ${decoded.errors}",
        )
        is DeckDecodeResult.ReadOnlyNewerFormat -> error(
            "Bundled deck resource '${entry.resourcePath}' has unsupported format v${decoded.foundVersion}",
        )
    }

/**
 * Creates a read-only [DeckDocumentStore] backed by [DeckSource.Resource].
 */
fun openReadOnlyResourceDeckStore(entry: DeckEntry): DeckDocumentStore {
    val store = DeckDocumentStore(specimens = entry.specimens)
    when (val decoded = loadClasspathDeckDecodeResult(entry)) {
        is DeckDecodeResult.Success -> {
            store.loadInitial(
                doc = decoded.document,
                readOnlyReason = "Opened from packaged classpath resource (${entry.resourcePath}); set -Dciacola.decks.dir to edit.",
                issues = decoded.lintIssues,
            )
        }
        is DeckDecodeResult.ReadOnlyNewerFormat -> {
            store.markReadOnlyNewerFormat(
                foundVersion = decoded.foundVersion,
                supportedVersion = decoded.supportedVersion,
                message = decoded.message,
            )
        }
        is DeckDecodeResult.Failure -> {
            store.markLoadInvalid(decoded.errors)
        }
    }
    return store
}

/**
 * Creates a read-only [DeckDocumentStore] backed by a non-writable [DeckSource.File].
 */
fun openReadOnlyFileDeckStore(
    entry: DeckEntry,
    file: Path,
    assetsDir: Path? = null,
): DeckDocumentStore {
    val deckDir = file.toAbsolutePath().normalize().parent
    val assetExists: (String) -> Boolean = { src ->
        val norm = src.trim().removePrefix("/")
        if (norm.isEmpty()) {
            false
        } else {
            fun existsInside(baseDir: Path?): Boolean {
                if (baseDir == null) return false
                val base = baseDir.toAbsolutePath().normalize()
                val resolved = runCatching { base.resolve(norm).normalize() }.getOrNull() ?: return false
                return resolved.startsWith(base) && Files.isRegularFile(resolved)
            }
            existsInside(assetsDir) ||
                existsInside(deckDir?.resolve("${entry.id}.assets")) ||
                existsInside(deckDir)
        }
    }
    val store = DeckDocumentStore(
        specimens = entry.specimens,
        assetExists = assetExists,
    )
    val bytes = runCatching { Files.readAllBytes(file) }.getOrElse { err ->
        store.markLoadInvalid(
            listOf(
                dev.sebastiano.ciacola.document.DocumentIssue(
                    severity = dev.sebastiano.ciacola.document.IssueSeverity.LoadError,
                    code = "FILE_READ_ERROR",
                    address = file.toString(),
                    message = err.message ?: "Unable to read ${file.fileName}",
                ),
            ),
        )
        return store
    }
    val decoded = decodeDeckBytes(
        bytes = bytes,
        specimens = entry.specimens,
        migrations = DeckMigrations.Default,
        assetExists = assetExists,
    )
    when (decoded) {
        is DeckDecodeResult.Success -> {
            store.loadInitial(
                doc = decoded.document,
                readOnlyReason = "Read-only file: $file",
                issues = decoded.lintIssues,
            )
        }
        is DeckDecodeResult.ReadOnlyNewerFormat -> {
            store.markReadOnlyNewerFormat(
                foundVersion = decoded.foundVersion,
                supportedVersion = decoded.supportedVersion,
                message = decoded.message,
            )
        }
        is DeckDecodeResult.Failure -> {
            store.markLoadInvalid(decoded.errors)
        }
    }
    return store
}

/**
 * Resolves the [dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore] sidecar matching
 * this [DeckSource], preserving file stem and packaged classpath semantics.
 */
fun DeckSource.resolveInsightsIgnoreStore(): dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore =
    when (this) {
        is DeckSource.File ->
            dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore.forDeckFile(file, isReadOnly = isView)
        is DeckSource.Resource ->
            dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore.forClasspathDeck(resourcePath)
    }
