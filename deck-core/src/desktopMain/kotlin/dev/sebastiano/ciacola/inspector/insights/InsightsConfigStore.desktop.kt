package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.copyDamagedStateFile
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Outcome of decoding `insights.json`.
 */
sealed interface InsightsConfigDecodeResult {
    data class Loaded(val config: InsightsConfig) : InsightsConfigDecodeResult
    data class FallbackDefault(val reason: String) : InsightsConfigDecodeResult
}

/**
 * Codec for `CiacolaAppPaths.configDir/insights.json`.
 */
object InsightsConfigCodec {

    @OptIn(ExperimentalSerializationApi::class)
    private val decodeJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = false
        encodeDefaults = false
        explicitNulls = false
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val encodeJson: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    /**
     * Reads the settings, or says why it cannot. The reason is printed and shown, so it never
     * includes a parser message: those quote the file, and the file can hold an API key.
     */
    fun decode(rawText: String?): InsightsConfigDecodeResult {
        if (rawText == null || rawText.isBlank()) {
            return InsightsConfigDecodeResult.Loaded(InsightsConfig.Default)
        }
        val parsed = try {
            decodeJson.parseToJsonElement(rawText)
        } catch (ex: Exception) {
            return InsightsConfigDecodeResult.FallbackDefault(
                "Malformed insights config JSON (${ex::class.simpleName}).",
            )
        }
        val obj = parsed as? JsonObject
            ?: return InsightsConfigDecodeResult.FallbackDefault(
                "Insights config root must be a JSON object.",
            )
        val formatPrimitive = obj["format"] as? JsonPrimitive
        val formatVersion = formatPrimitive?.takeIf { !it.isString }?.intOrNull
        if (formatVersion != null) {
            if (formatVersion < 1) {
                return InsightsConfigDecodeResult.FallbackDefault(
                    "Insights config requires integer 'format' >= 1.",
                )
            }
            if (formatVersion > CURRENT_INSIGHTS_CONFIG_FORMAT_VERSION) {
                return InsightsConfigDecodeResult.FallbackDefault(
                    "Insights config format v$formatVersion is newer than supported v$CURRENT_INSIGHTS_CONFIG_FORMAT_VERSION.",
                )
            }
        }
        val decoded = try {
            decodeJson.decodeFromJsonElement(InsightsConfig.serializer(), obj)
        } catch (ex: SerializationException) {
            return InsightsConfigDecodeResult.FallbackDefault(
                "Invalid insights config schema (${ex::class.simpleName}).",
            )
        } catch (ex: IllegalArgumentException) {
            return InsightsConfigDecodeResult.FallbackDefault(
                "Invalid insights config schema (${ex::class.simpleName}).",
            )
        }
        return InsightsConfigDecodeResult.Loaded(decoded.normalized())
    }

    fun print(config: InsightsConfig): String =
        encodeJson.encodeToString(InsightsConfig.serializer(), config.normalized()) + "\n"
}

/**
 * Atomic, per-path locked persistence store for `CiacolaAppPaths.configDir/insights.json`.
 */
class InsightsConfigStore(
    val configFile: Path = defaultConfigFile(),
    private val warn: (String) -> Unit = System.err::println,
) {
    constructor(
        appPaths: CiacolaAppPaths,
        warn: (String) -> Unit = System.err::println,
    ) : this(
        configFile = appPaths.configDir.resolve(INSIGHTS_CONFIG_FILE_NAME),
        warn = warn,
    )

    private val normalizedFile: Path = configFile.toAbsolutePath().normalize()

    @Volatile
    var lastLoadWarning: String? = null
        private set

    /**
     * What the owner of this store last read or saved. The difference from it is the owner's own
     * change. Every other value on disk can come from another Studio.
     */
    private var lastKnown: InsightsConfig? = null

    fun load(): InsightsConfig = synchronized(lockFor(normalizedFile)) {
        loadUnlocked()
    }

    fun loadWithResult(): InsightsConfigDecodeResult = synchronized(lockFor(normalizedFile)) {
        when (val attempt = loadAttemptUnlocked()) {
            LoadAttempt.Missing -> InsightsConfigDecodeResult.Loaded(InsightsConfig.Default)
            is LoadAttempt.Loaded -> InsightsConfigDecodeResult.Loaded(attempt.config)
            is LoadAttempt.Failed -> InsightsConfigDecodeResult.FallbackDefault(attempt.reason)
        }
    }

    /**
     * Saves [config]. Values that [config] did not change since the last [load] or [save] keep what
     * is on disk now, so two open Studios do not undo each other's settings.
     */
    fun save(config: InsightsConfig): Boolean = synchronized(lockFor(normalizedFile)) {
        saveUnlocked(config)
    }

    fun update(transform: (InsightsConfig) -> InsightsConfig): InsightsConfig =
        synchronized(lockFor(normalizedFile)) {
            val current = loadUnlocked()
            val next = transform(current).normalized()
            saveUnlocked(next)
            next
        }

    private sealed interface LoadAttempt {
        data object Missing : LoadAttempt
        data class Loaded(val config: InsightsConfig) : LoadAttempt
        data class Failed(val reason: String) : LoadAttempt
    }

    private fun loadUnlocked(): InsightsConfig = when (val attempt = loadAttemptUnlocked()) {
        LoadAttempt.Missing -> InsightsConfig.Default
        is LoadAttempt.Loaded -> attempt.config
        is LoadAttempt.Failed -> InsightsConfig.Default
    }.also { lastKnown = it.normalized() }

    private fun loadAttemptUnlocked(): LoadAttempt {
        lastLoadWarning = null
        if (!Files.exists(normalizedFile)) return LoadAttempt.Missing
        if (!Files.isRegularFile(normalizedFile)) {
            val msg = "Insights config path is not a regular file: $normalizedFile"
            lastLoadWarning = msg
            warn(msg)
            return LoadAttempt.Failed(msg)
        }
        val raw = try {
            Files.readString(normalizedFile, StandardCharsets.UTF_8)
        } catch (err: Exception) {
            val msg = "Failed to read $normalizedFile: ${err.message ?: err::class.simpleName}"
            lastLoadWarning = msg
            warn(msg)
            return LoadAttempt.Failed(msg)
        }
        return when (val result = InsightsConfigCodec.decode(raw)) {
            is InsightsConfigDecodeResult.Loaded -> LoadAttempt.Loaded(result.config)
            is InsightsConfigDecodeResult.FallbackDefault -> {
                lastLoadWarning = result.reason
                warn(result.reason)
                LoadAttempt.Failed(result.reason)
            }
        }
    }

    /** Replaces the file. One that cannot be read is copied first, and stays as it is if that fails. */
    private fun saveUnlocked(config: InsightsConfig): Boolean {
        val onDisk = loadAttemptUnlocked()
        if (onDisk is LoadAttempt.Failed) {
            val copy = copyDamagedStateFile(normalizedFile)
            if (copy == null) {
                warn("Did not replace $normalizedFile: it cannot be read, and it could not be copied.")
                return false
            }
            lastLoadWarning = "The saved Insights settings could not be read. Studio kept them in " +
                "${copy.fileName} and started from the default settings."
        }
        return try {
            val base = lastKnown
            val merged = if (onDisk is LoadAttempt.Loaded && base != null) {
                mergeOntoDisk(onDisk = onDisk.config, base = base, updated = config.normalized())
            } else {
                config
            }
            writeAtomically(normalizedFile, InsightsConfigCodec.print(merged))
            lastKnown = config.normalized()
            true
        } catch (err: Exception) {
            warn("Failed to write $normalizedFile: ${err.message ?: err::class.simpleName}")
            false
        }
    }

    private fun writeAtomically(targetFile: Path, content: String) {
        val parent = targetFile.parent ?: Path.of(".")
        Files.createDirectories(parent)
        val tmp = Files.createTempFile(parent, ".${targetFile.fileName}.", ".tmp")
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

    /**
     * Applies the change from [base] to [updated] to [onDisk]. The backend values are one unit: an
     * API key must never end up next to the endpoint of another provider.
     */
    private fun mergeOntoDisk(onDisk: InsightsConfig, base: InsightsConfig, updated: InsightsConfig): InsightsConfig {
        fun <T> pick(value: (InsightsConfig) -> T): T = value(if (value(updated) != value(base)) updated else onDisk)
        fun InsightsConfig.backendOnly() = InsightsConfig(
            provider = provider,
            endpoint = endpoint,
            model = model,
            apiKey = apiKey,
            backendConfigured = backendConfigured,
        )
        val backend = pick { it.backendOnly() }
        return backend.copy(
            level = pick { it.level },
            samples = pick { it.samples },
            requestTimeoutMs = pick { it.requestTimeoutMs },
            abstainLow = pick { it.abstainLow },
            abstainHigh = pick { it.abstainHigh },
            calibrationMinAccuracy = pick { it.calibrationMinAccuracy },
        )
    }

    companion object {
        private val fileLocks = ConcurrentHashMap<Path, Any>()

        private fun lockFor(file: Path): Any =
            fileLocks.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

        fun defaultConfigFile(appPaths: CiacolaAppPaths = CiacolaAppPaths.current()): Path =
            appPaths.configDir.resolve(INSIGHTS_CONFIG_FILE_NAME)
    }
}
