package dev.sebastiano.ciacola.inspector.visual

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

/** Directory under `CiacolaAppPaths.cacheDir` holding per-deck visual capture stills. */
const val VISUAL_CAPTURE_CACHE_DIR_NAME: String = "visual-critique"

/**
 * Disk store for one deck's captured stills and their [VisualCaptureManifest], under
 * `CiacolaAppPaths.cacheDir/visual-critique/<deckId>/`.
 *
 * PNGs are written to a temp file and moved into place before the manifest references them, and
 * the manifest itself is replaced atomically, so a cancelled or crashed capture never leaves the
 * manifest pointing at a partial file.
 */
class VisualCaptureStore(
    val deckDir: Path,
) {
    constructor(appPaths: CiacolaAppPaths, deckId: String) : this(
        deckDir = appPaths.cacheDir.resolve(VISUAL_CAPTURE_CACHE_DIR_NAME).resolve(safeName(deckId)),
    )

    private val lock = Any()
    private val normalizedDir: Path = deckDir.toAbsolutePath().normalize()
    private val manifestFile: Path = normalizedDir.resolve(MANIFEST_FILE_NAME)

    @OptIn(ExperimentalSerializationApi::class)
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
    }

    /** Loads the manifest, or `null` when it is missing, unreadable, or from another format. */
    fun load(): VisualCaptureManifest? = synchronized(lock) {
        if (!Files.isRegularFile(manifestFile)) return@synchronized null
        val raw = runCatching { Files.readString(manifestFile, StandardCharsets.UTF_8) }.getOrNull()
            ?: return@synchronized null
        val manifest = runCatching { json.decodeFromString(VisualCaptureManifest.serializer(), raw) }.getOrNull()
        manifest?.takeIf { it.format == CURRENT_VISUAL_CAPTURE_FORMAT_VERSION }
    }

    fun save(manifest: VisualCaptureManifest): Unit = synchronized(lock) {
        val text = json.encodeToString(VisualCaptureManifest.serializer(), manifest) + "\n"
        writeAtomically(manifestFile, text.toByteArray(StandardCharsets.UTF_8))
    }

    fun pngPath(fileName: String): Path = normalizedDir.resolve(fileName)

    fun pngExists(entry: VisualCaptureEntry): Boolean = Files.isRegularFile(pngPath(entry.png))

    /** Writes [pngBytes] for [target] and returns the file name to record in the manifest. */
    fun writePng(target: VisualCaptureTarget, pngBytes: ByteArray): String = synchronized(lock) {
        val name = pngFileName(target)
        writeAtomically(pngPath(name), pngBytes)
        name
    }

    /** Deletes PNGs in the deck directory that [manifest] no longer references. Returns the count. */
    fun pruneUnreferenced(manifest: VisualCaptureManifest): Int = synchronized(lock) {
        if (!Files.isDirectory(normalizedDir)) return@synchronized 0
        val keep = manifest.entries.mapTo(HashSet()) { it.png }
        var deleted = 0
        Files.list(normalizedDir).use { stream ->
            stream.forEach { path ->
                val name = path.fileName.toString()
                if (name.endsWith(".png") && name !in keep && Files.isRegularFile(path)) {
                    if (runCatching { Files.deleteIfExists(path) }.getOrDefault(false)) deleted++
                }
            }
        }
        deleted
    }

    private fun writeAtomically(target: Path, bytes: ByteArray) {
        Files.createDirectories(normalizedDir)
        val tmp = Files.createTempFile(normalizedDir, ".${target.fileName}.", ".tmp")
        try {
            Files.write(tmp, bytes)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    companion object {
        const val MANIFEST_FILE_NAME: String = "manifest.json"

        private val UNSAFE = Regex("""[^A-Za-z0-9._-]""")

        internal fun safeName(raw: String): String = raw.replace(UNSAFE, "_").ifBlank { "_" }

        internal fun pngFileName(target: VisualCaptureTarget): String =
            "${safeName(target.key.slideId)}-b${target.key.beatIndex}-${safeName(target.key.themeName)}-" +
                "${target.contentHash.take(16)}.png"
    }
}
