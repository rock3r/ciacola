package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Append-only diagnostic logger writing calibration reports, abstained verdicts, and non-secret
 * transport failures to `CiacolaAppPaths.logDir/insights.log`.
 *
 * Credentials and `Authorization` headers are never logged; any bearer-like patterns passed in error
 * strings are redacted defensively.
 *
 * Other tools read `insights.log`, so it keeps its format. The app log (`ciacola.log`) gets a short
 * pointer for each calibration and warning instead of the full text, because these messages can
 * carry model output: the step that failed, the outcome, and this file's path.
 */
class InsightsLogger(
    val logFile: Path = defaultLogFile(),
    private val clock: () -> Instant = Instant::now,
    private val maxLogBytes: Long = DEFAULT_MAX_LOG_BYTES,
) {
    constructor(
        appPaths: CiacolaAppPaths,
        clock: () -> Instant = Instant::now,
        maxLogBytes: Long = DEFAULT_MAX_LOG_BYTES,
    ) : this(
        logFile = appPaths.logDir.resolve(INSIGHTS_LOG_FILE_NAME),
        clock = clock,
        maxLogBytes = maxLogBytes,
    )

    private val normalizedFile: Path = logFile.toAbsolutePath().normalize()

    fun info(message: String) {
        appendLine("INFO", message)
        CiacolaLoggers.Insights.debug("Insights: {} (details in {})", summary(message), normalizedFile)
    }

    fun warn(message: String) {
        appendLine("WARN", message)
        CiacolaLoggers.Insights.warn("Insights: {} (details in {})", summary(message), normalizedFile)
    }

    fun logCalibration(result: CalibrationResult) {
        val status = if (result.passed) "PASS" else "FAIL"
        val sb = StringBuilder(1024)
        sb.appendLine(
            "CALIBRATION $status endpoint=${result.endpoint} model=${result.configuredModel.ifBlank { "<default>" }} " +
                "resolved=${result.resolvedModel ?: "<unknown>"} " +
                "accuracy=${formatPct(result.accuracy)} (${result.correctCount}/${result.totalCount}, " +
                "pass=${result.passCorrect}/${result.passTotal}, fail=${result.failCorrect}/${result.failTotal}, " +
                "abstained=${result.abstainedCount}, errors=${result.erroredCount}, " +
                "floor=${formatPct(result.minAccuracyFloor)}, " +
                "abstainBand=${formatScore(result.abstainLow)}..${formatScore(result.abstainHigh)}, " +
                "samplesPerItem=${result.samplesPerItem}, " +
                "calibrationHash=${result.calibrationHash.take(12)})",
        )
        result.failureReason?.let { reason ->
            sb.appendLine("  reason=$reason")
        }
        if (!result.passed) {
            sb.appendLine("  missed: ${result.describeMissedItems(maxListedItems = Int.MAX_VALUE)}")
        }
        for ((checkId, stats) in result.perCheckStats.toSortedMap()) {
            sb.appendLine(
                "  check=$checkId accuracy=${formatPct(stats.accuracy)} " +
                    "(${stats.correctCount}/${stats.totalCount}, " +
                    "pass=${stats.passCorrect}/${stats.passTotal}, " +
                    "fail=${stats.failCorrect}/${stats.failTotal}, " +
                    "abstained=${stats.abstainedCount}, errors=${stats.erroredCount})",
            )
        }
        for (item in result.itemResults) {
            val error = item.error
            if (error != null) {
                val tag = when (error.kind) {
                    CalibrationItemErrorKind.Timeout -> "TIMEOUT"
                    CalibrationItemErrorKind.InvalidResponse -> "INVALID_RESPONSE"
                    CalibrationItemErrorKind.HttpError -> "HTTP_ERROR"
                }
                sb.appendLine(
                    "  item=${item.itemId} check=${item.checkId} category=${item.category} " +
                        "expected=${item.expected.name.lowercase()} actual=<none> [$tag] error=${error.message}",
                )
                continue
            }
            val tag = if (item.matched) "OK" else if (item.actual == Verdict.Abstain) "ABSTAIN" else "MISMATCH"
            sb.appendLine(
                "  item=${item.itemId} check=${item.checkId} category=${item.category} " +
                    "expected=${item.expected.name.lowercase()} actual=${item.actual.name.lowercase()} " +
                    "pTrue=${formatScore(item.meanTrueProbability)} defect=${formatScore(item.defectScore)} [$tag]",
            )
        }
        appendRawBlock(if (result.passed) "INFO" else "WARN", sb.toString().trimEnd())
        val appLog = CiacolaLoggers.Insights
        val line = "Insights calibration {} for model {}: accuracy {} ({}/{}), details in {}"
        val args = arrayOf<Any?>(
            status,
            result.resolvedModel ?: result.configuredModel.ifBlank { "<default>" },
            formatPct(result.accuracy),
            result.correctCount,
            result.totalCount,
            normalizedFile,
        )
        if (result.passed) appLog.info(line, *args) else appLog.warn(line, *args)
    }

    fun logAbstain(verdict: CalibratedVerdict, slideId: String? = null) {
        val slideTag = slideId?.takeIf { it.isNotBlank() }?.let { " slide=$it" }.orEmpty()
        val samplesText = verdict.sampleProbabilities.joinToString(",") { formatScore(it) }
        appendLine(
            "INFO",
            "ABSTAIN check=${verdict.checkId}$slideTag model=${verdict.model} " +
                "meanTrue=${formatScore(verdict.meanTrueProbability)} " +
                "defect=${formatScore(verdict.defectScore)} samples=[$samplesText] " +
                "contentHash=${verdict.contentHash.take(12)}",
        )
    }

    private fun appendLine(level: String, message: String) {
        appendRawBlock(level, message)
    }

    private fun appendRawBlock(level: String, text: String) {
        val sanitized = redactSecrets(text)
        val ts = clock().toString()
        val formatted = sanitized.lineSequence()
            .joinToString("\n") { line -> "$ts [$level] $line" } + "\n"

        synchronized(lockFor(normalizedFile)) {
            runCatching {
                val parent = normalizedFile.parent ?: Path.of(".")
                Files.createDirectories(parent)
                if (maxLogBytes > 0L && Files.isRegularFile(normalizedFile)) {
                    val size = Files.size(normalizedFile)
                    if (size >= maxLogBytes) {
                        val rotated = normalizedFile.resolveSibling("${normalizedFile.fileName}.1")
                        Files.move(normalizedFile, rotated, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                Files.writeString(
                    normalizedFile,
                    formatted,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                )
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_LOG_BYTES: Long = 5L * 1024L * 1024L

        private val fileLocks = ConcurrentHashMap<Path, Any>()
        private val BEARER_REDACT_REGEX = Regex("""(?i)\b(Bearer\s+)[^\s,;]+""")

        private fun lockFor(file: Path): Any =
            fileLocks.computeIfAbsent(file.toAbsolutePath().normalize()) { Any() }

        fun defaultLogFile(appPaths: CiacolaAppPaths = CiacolaAppPaths.current()): Path =
            appPaths.logDir.resolve(INSIGHTS_LOG_FILE_NAME)

        /** The text before the first colon, which names what happened but leaves out details. */
        private fun summary(message: String): String = message.substringBefore(':').take(160)

        internal fun redactSecrets(text: String): String =
            BEARER_REDACT_REGEX.replace(text, "$1<redacted>")

        private fun formatPct(value: Double): String =
            String.format(Locale.US, "%.1f%%", value * 100.0)

        private fun formatScore(value: Double): String =
            String.format(Locale.US, "%.4f", value)
    }
}
