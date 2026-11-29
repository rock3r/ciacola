package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val CURRENT_VERDICT_CACHE_FORMAT_VERSION: Int = 1

/**
 * Composite cache key for disk-backed verdict storage under
 * `CiacolaAppPaths.cacheDir/insights-verdicts/`.
 */
@Serializable
data class VerdictCacheKey(
    val contentHash: String,
    val checkId: String,
    val model: String,
    val calibrationHash: String,
) {
    fun compositeHash(): String = InsightsHashing.sha256Hex(
        contentHash,
        checkId,
        model,
        calibrationHash,
    )
}

/**
 * Disk-serialized verdict cache record.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CachedVerdictEntry(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_VERDICT_CACHE_FORMAT_VERSION,
    val key: VerdictCacheKey,
    val verdict: Verdict,
    val meanTrueProbability: Double,
    val defectScore: Double,
    val sampleProbabilities: List<Double>,
    val resolvedModel: String? = null,
    val cachedAtEpochMs: Long = System.currentTimeMillis(),
) {
    fun toCalibratedVerdict(): CalibratedVerdict = CalibratedVerdict(
        checkId = key.checkId,
        verdict = verdict,
        meanTrueProbability = meanTrueProbability,
        defectScore = defectScore,
        sampleProbabilities = sampleProbabilities,
        model = key.model,
        resolvedModel = resolvedModel,
        contentHash = key.contentHash,
        calibrationHash = key.calibrationHash,
        fromCache = true,
    )
}

/**
 * Length-prefixed SHA-256 hashing utility so multi-part keys never collide on delimiters.
 */
object InsightsHashing {
    fun sha256Hex(parts: List<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            val bytes = part.toByteArray(StandardCharsets.UTF_8)
            val prefix = "${bytes.size}:".toByteArray(StandardCharsets.UTF_8)
            digest.update(prefix)
            digest.update(bytes)
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(vararg parts: String): String = sha256Hex(parts.toList())
}

/**
 * Persistent disk-backed verdict cache in `CiacolaAppPaths.cacheDir/insights-verdicts/`
 * keyed by `(contentHash, checkId, model, calibrationHash)`.
 */
class InsightsVerdictCache(
    val cacheDir: Path = defaultCacheDir(),
) {
    constructor(appPaths: CiacolaAppPaths) : this(
        cacheDir = appPaths.cacheDir.resolve(INSIGHTS_VERDICT_CACHE_DIR_NAME),
    )

    private val normalizedDir: Path = cacheDir.toAbsolutePath().normalize()

    @OptIn(ExperimentalSerializationApi::class)
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
    }

    fun get(key: VerdictCacheKey): CachedVerdictEntry? {
        val file = entryFileFor(key)
        return synchronized(lockFor(file)) {
            if (!Files.isRegularFile(file)) return@synchronized null
            val raw = runCatching { Files.readString(file, StandardCharsets.UTF_8) }.getOrNull()
                ?: return@synchronized null
            val entry = runCatching { json.decodeFromString(CachedVerdictEntry.serializer(), raw) }
                .getOrNull()
                ?: return@synchronized null
            if (entry.format != CURRENT_VERDICT_CACHE_FORMAT_VERSION) return@synchronized null
            if (entry.key != key) return@synchronized null
            entry
        }
    }

    fun put(entry: CachedVerdictEntry): Boolean {
        val file = entryFileFor(entry.key)
        return synchronized(lockFor(file)) {
            try {
                val content = json.encodeToString(CachedVerdictEntry.serializer(), entry) + "\n"
                writeAtomically(file, content)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun clear(): Int {
        if (!Files.isDirectory(normalizedDir)) return 0
        var deleted = 0
        Files.list(normalizedDir).use { stream ->
            stream.forEach { path ->
                if (Files.isRegularFile(path) && path.fileName.toString().endsWith(".json")) {
                    val file = path.toAbsolutePath().normalize()
                    synchronized(lockFor(file)) {
                        if (runCatching { Files.deleteIfExists(file) }.getOrDefault(false)) {
                            deleted++
                        }
                    }
                }
            }
        }
        return deleted
    }

    fun entryCount(): Int {
        if (!Files.isDirectory(normalizedDir)) return 0
        Files.list(normalizedDir).use { stream ->
            return stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.count().toInt()
        }
    }

    internal fun entryFileFor(key: VerdictCacheKey): Path =
        normalizedDir.resolve("${key.compositeHash()}.json")

    private fun writeAtomically(targetFile: Path, content: String) {
        Files.createDirectories(normalizedDir)
        val tmp = Files.createTempFile(normalizedDir, ".${targetFile.fileName}.", ".tmp")
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8)
            try {
                Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    companion object {
        private val fileLocks = ConcurrentHashMap<Path, Any>()

        private fun lockFor(file: Path): Any =
            fileLocks.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

        fun defaultCacheDir(appPaths: CiacolaAppPaths = CiacolaAppPaths.current()): Path =
            appPaths.cacheDir.resolve(INSIGHTS_VERDICT_CACHE_DIR_NAME)
    }
}
