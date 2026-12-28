package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.FontTableInspector
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One file in the cache or in a deck, with the size and SHA-256 it had when it was checked. */
@Serializable
data class GoogleFontCachedFile(val name: String, val size: Long, val sha256: String)

/**
 * The record that the cache keeps in `fonts/<slug>/`[GoogleFontsCache.MANIFEST_NAME]. The cache
 * trusts a folder only when this record matches the family and revision, and every file still has
 * its size and hash.
 */
@Serializable
data class GoogleFontCacheManifest(
    val format: Int = FORMAT,
    val family: String,
    val repoDir: String,
    val revision: String,
    val fonts: List<GoogleFontCachedFile>,
    val license: GoogleFontCachedFile,
    val metadata: GoogleFontCachedFile,
    /** The style and weight that `METADATA.pb` gives each font file, by file name. */
    val faces: Map<String, GoogleFontFaceInfo> = emptyMap(),
) {
    companion object {
        const val FORMAT: Int = 1
    }
}

/** The `METADATA.pb` style and weight of one font file. */
@Serializable
data class GoogleFontFaceInfo(val style: String? = null, val weight: Int? = null)

/** A family that is checked and ready in the cache folder [dir]. */
data class CachedGoogleFont(val family: GoogleFontFamily, val dir: Path, val manifest: GoogleFontCacheManifest, val fromNetwork: Boolean) {
    /** The font files, variable files first. */
    val fontFiles: List<Path>
        get() = manifest.fonts.map { dir.resolve(it.name) }

    val licenseFile: Path
        get() = dir.resolve(manifest.license.name)
}

/** What the downloader is doing, for a progress line. [done] of [total] files are fetched. */
data class GoogleFontsProgress(val family: String, val file: String?, val done: Int, val total: Int)

/**
 * Downloads Google Fonts families with no API key and keeps them in `<cacheDir>/fonts/<slug>/`, so a
 * family that one deck embedded is embedded in the next deck with no download.
 *
 * Each family holds its `METADATA.pb`, every `.ttf` file it lists (variable files first) unchanged,
 * and its exact `OFL.txt` or `LICENSE.txt`. Files are pinned to [source]'s revision, which should be
 * the revision the catalog was generated from.
 *
 * Every downloaded file is checked before it is kept: its size against the `Content-Length` and the
 * GitHub listing, its Git blob hash when the listing is available, and, for a font, that
 * [FontTableInspector] reads it without error. A cached file is checked against the size and
 * SHA-256 recorded when it was downloaded. A download goes to a temporary folder that replaces the
 * family folder only when it is complete, so a failure never leaves a half-written family.
 */
class GoogleFontsCache(
    private val source: GoogleFontsSource,
    private val cacheDir: Path = CiacolaAppPaths.current().cacheDir,
) {
    /** The folder that holds one folder per family. */
    val fontsDir: Path
        get() = cacheDir.resolve(FONTS_DIR_NAME)

    /**
     * The cached copy of [family], downloading it first when the cache does not hold a good copy
     * of it at [source]'s revision. Blocks: call it off the UI thread.
     */
    fun fetch(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit = {}): CachedGoogleFont {
        val repoDir = GoogleFontsPathGuard.requireRepoDir(family.repoDir)
        val slug = GoogleFontsPathGuard.requireSlug(family.slug)
        val lock = locks.computeIfAbsent(slug) { Any() }
        synchronized(lock) {
            val root = createDirectories(fontsDir)
            val dir = GoogleFontsPathGuard.resolveInside(root, slug)
            cached(family, dir)?.let { return CachedGoogleFont(family, dir, it, fromNetwork = false) }
            val manifest = download(family, repoDir, root, slug, onProgress)
            return CachedGoogleFont(family, dir, manifest, fromNetwork = true)
        }
    }

    /**
     * Whether the cache holds a copy of [family] at [source]'s revision, judged from its record
     * alone. It reads one small file and checks no hashes, so a picker can call it for each row it
     * shows; [fetch] still checks every file before it uses the copy. Reads no network.
     */
    fun hasCopy(family: GoogleFontFamily): Boolean = runCatching {
        val dir = GoogleFontsPathGuard.resolveInside(fontsDir, GoogleFontsPathGuard.requireSlug(family.slug))
        val manifestFile = dir.resolve(MANIFEST_NAME)
        if (!GoogleFontsPathGuard.isPlainFile(manifestFile)) return@runCatching false
        val manifest = json.decodeFromString(GoogleFontCacheManifest.serializer(), Files.readString(manifestFile))
        manifest.format == GoogleFontCacheManifest.FORMAT && manifest.repoDir == family.repoDir &&
            manifest.revision == source.revision && manifest.fonts.isNotEmpty()
    }.getOrDefault(false)

    /** The manifest of a good cached copy of [family] in [dir], or `null`. Reads no network. */
    fun cached(family: GoogleFontFamily, dir: Path): GoogleFontCacheManifest? {
        val manifestFile = dir.resolve(MANIFEST_NAME)
        if (!GoogleFontsPathGuard.isPlainFile(manifestFile)) return null
        val manifest = runCatching { json.decodeFromString(GoogleFontCacheManifest.serializer(), Files.readString(manifestFile)) }.getOrNull()
            ?: return null
        if (manifest.format != GoogleFontCacheManifest.FORMAT || manifest.repoDir != family.repoDir || manifest.revision != source.revision) return null
        if (manifest.fonts.isEmpty()) return null
        val good = (manifest.fonts + manifest.license + manifest.metadata).all { entry ->
            runCatching {
                GoogleFontsPathGuard.requireFileName(entry.name)
                verifyFile(dir.resolve(entry.name), entry, isFont = manifest.fonts.contains(entry))
            }.getOrDefault(false)
        }
        return manifest.takeIf { good }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun download(
        family: GoogleFontFamily,
        repoDir: String,
        root: Path,
        slug: String,
        onProgress: (GoogleFontsProgress) -> Unit,
    ): GoogleFontCacheManifest {
        onProgress(GoogleFontsProgress(family.family, "METADATA.pb", 0, 0))
        val listing = source.listing(repoDir)
        fun check(name: String, isFont: Boolean): (ByteArray) -> String? = { bytes -> problemWith(name, bytes, listing?.get(name), isFont) }

        val metadataBytes = source.require(repoDir, METADATA_NAME, MAX_METADATA_BYTES, check(METADATA_NAME, isFont = false))
        val faces = GoogleFontsMetadata.faces(metadataBytes.decodeToString())
            .distinctBy { it.filename }
            .filter { it.filename.endsWith(".ttf", ignoreCase = true) }
            .sortedByDescending { it.isVariable }
        if (faces.isEmpty()) {
            throw GoogleFontsException(GoogleFontsException.Reason.Integrity, "$repoDir/$METADATA_NAME lists no .ttf files.")
        }
        faces.forEach { GoogleFontsPathGuard.requireFileName(it.filename) }

        val total = faces.size + 1
        val fonts = LinkedHashMap<String, ByteArray>()
        for ((index, face) in faces.withIndex()) {
            onProgress(GoogleFontsProgress(family.family, face.filename, index, total))
            fonts[face.filename] = source.require(repoDir, face.filename, MAX_FONT_BYTES, check(face.filename, isFont = true))
        }
        onProgress(GoogleFontsProgress(family.family, null, faces.size, total))
        val licenseNames = listing?.keys?.let { names -> GoogleFontsSource.licenseFileNames(family.license).filter { it in names } }
            ?.ifEmpty { null } ?: GoogleFontsSource.licenseFileNames(family.license)
        var license: Pair<String, ByteArray>? = null
        for (name in licenseNames) {
            val bytes = source.fetch(repoDir, name, MAX_LICENSE_BYTES, check(name, isFont = false)) ?: continue
            license = name to bytes
            break
        }
        license ?: throw GoogleFontsException(
            GoogleFontsException.Reason.Integrity,
            "$repoDir has no license file (${licenseNames.joinToString(" or ")}), so ${family.family} cannot be embedded.",
        )
        onProgress(GoogleFontsProgress(family.family, null, total, total))

        val manifest = GoogleFontCacheManifest(
            family = family.family,
            repoDir = repoDir,
            revision = source.revision,
            fonts = fonts.map { (name, bytes) -> recordOf(name, bytes) },
            license = recordOf(license.first, license.second),
            metadata = recordOf(METADATA_NAME, metadataBytes),
            faces = faces.associate { it.filename to GoogleFontFaceInfo(it.style, it.weight) },
        )
        val staging = GoogleFontsPathGuard.resolveInside(root, ".$slug.partial-${UUID.randomUUID()}")
        try {
            createDirectories(staging)
            for ((name, bytes) in fonts) writeFile(staging.resolve(name), bytes)
            writeFile(staging.resolve(license.first), license.second)
            writeFile(staging.resolve(METADATA_NAME), metadataBytes)
            writeFile(staging.resolve(MANIFEST_NAME), json.encodeToString(GoogleFontCacheManifest.serializer(), manifest).toByteArray())
            replaceDirectory(root, slug, staging)
        } finally {
            runCatching { staging.deleteRecursively() }
        }
        return manifest
    }

    /** A problem with downloaded [bytes] of [name], or `null` when they pass every check. */
    private fun problemWith(name: String, bytes: ByteArray, remote: GoogleFontRemoteFile?, isFont: Boolean): String? {
        if (bytes.isEmpty()) return "the file is empty"
        if (remote != null) {
            if (remote.size != bytes.size.toLong()) return "the file is ${bytes.size} bytes, but the repository lists ${remote.size}"
            if (remote.gitSha != null && !remote.gitSha.equals(GoogleFontsSource.gitBlobSha(bytes), ignoreCase = true)) {
                return "the file hash does not match the repository"
            }
        }
        if (isFont) {
            val error = FontTableInspector.inspect(bytes).parseError
            if (error != null) return "the file is not a usable font ($error)"
        }
        return null
    }

    companion object {
        const val FONTS_DIR_NAME: String = "fonts"
        const val MANIFEST_NAME: String = "ciacola-font.json"
        const val METADATA_NAME: String = "METADATA.pb"
        const val MAX_FONT_BYTES: Long = 64L shl 20
        const val MAX_LICENSE_BYTES: Long = 1L shl 20
        const val MAX_METADATA_BYTES: Long = 1L shl 20

        private val locks = ConcurrentHashMap<String, Any>()
        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
        }
    }
}

/** The size and SHA-256 of [bytes], recorded under [name]. */
internal fun recordOf(name: String, bytes: ByteArray): GoogleFontCachedFile =
    GoogleFontCachedFile(name = name, size = bytes.size.toLong(), sha256 = FontTableInspector.sha256Hex(bytes))

/**
 * Whether [file] is a plain file with [entry]'s size and SHA-256, and, for a font, one that
 * [FontTableInspector] reads without error.
 */
internal fun verifyFile(file: Path, entry: GoogleFontCachedFile, isFont: Boolean): Boolean {
    if (!GoogleFontsPathGuard.isPlainFile(file) || Files.size(file) != entry.size) return false
    val bytes = Files.readAllBytes(file)
    if (FontTableInspector.sha256Hex(bytes) != entry.sha256) return false
    return !isFont || FontTableInspector.inspect(bytes).parseError == null
}

internal fun createDirectories(dir: Path): Path = try {
    Files.createDirectories(dir)
} catch (error: IOException) {
    throw diskError("Could not create a folder for the fonts.", error)
}

/** Writes [bytes] to a temporary file next to [target], then renames it to [target]. */
internal fun writeFile(target: Path, bytes: ByteArray) {
    val temp = target.resolveSibling(".${target.fileName}.tmp-${UUID.randomUUID()}")
    try {
        Files.write(temp, bytes)
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (error: IOException) {
        runCatching { Files.deleteIfExists(temp) }
        throw diskError("Could not write $target.", error)
    }
}

/**
 * Puts the complete folder [staging] at `<root>/<name>`. An existing folder there is moved aside
 * first and is returned, so the caller can put it back or delete it; `null` when there was none.
 */
internal fun swapInDirectory(root: Path, name: String, staging: Path): Path? {
    val target = GoogleFontsPathGuard.resolveInside(root, name)
    val backup = if (Files.exists(target)) GoogleFontsPathGuard.resolveInside(root, ".$name.old-${UUID.randomUUID()}") else null
    try {
        if (backup != null) Files.move(target, backup, StandardCopyOption.ATOMIC_MOVE)
        try {
            Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (error: IOException) {
            if (backup != null) runCatching { Files.move(backup, target, StandardCopyOption.ATOMIC_MOVE) }
            throw error
        }
    } catch (error: IOException) {
        throw diskError("Could not move the new files into $target.", error)
    }
    return backup
}

/** [swapInDirectory], then deletes the folder it replaced. */
@OptIn(ExperimentalPathApi::class)
internal fun replaceDirectory(root: Path, name: String, staging: Path) {
    swapInDirectory(root, name, staging)?.let { runCatching { it.deleteRecursively() } }
}
