package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.discoverEntries
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.forExternalFile
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDocument
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.SystemOneCalibrationException
import dev.sebastiano.ciacola.inspector.insights.SystemOneException
import dev.sebastiano.ciacola.inspector.insights.SystemOneInsightsEvaluator
import dev.sebastiano.ciacola.inspector.insights.Verdict
import dev.sebastiano.ciacola.inspector.insights.resolveInsightsConfig
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal object DeckInsightsCli {

    const val EXIT_OK = 0
    const val EXIT_FAILED = 1
    const val EXIT_ABSTAIN = 2

    @OptIn(ExperimentalSerializationApi::class)
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    internal val defaultEvaluatorFactory: (CiacolaAppPaths) -> SystemOneInsightsEvaluator = { paths ->
        SystemOneInsightsEvaluator(appPaths = paths)
    }

    internal var evaluatorFactory: (CiacolaAppPaths) -> SystemOneInsightsEvaluator = defaultEvaluatorFactory

    fun parseInsightsLevel(raw: String): InsightsLevel =
        when (raw.trim().lowercase()) {
            "off" -> InsightsLevel.Off
            "structure" -> InsightsLevel.Structure
            "all" -> InsightsLevel.All
            else -> error("Invalid --insights value '$raw' (expected off, structure, or all)")
        }

    fun parseFailOn(raw: String): LintFailThreshold =
        when (raw.trim().lowercase()) {
            "error", "errors" -> LintFailThreshold.Error
            "warning", "warnings" -> LintFailThreshold.Warning
            "insight", "insights" -> LintFailThreshold.Insight
            else -> error("Invalid --fail-on value '$raw' (expected error, warning, or insight)")
        }

    fun parseIgnoreScope(raw: String): InsightsIgnoreScope =
        when (raw.trim().lowercase()) {
            "element" -> InsightsIgnoreScope.Element
            "slide" -> InsightsIgnoreScope.Slide
            "deck" -> InsightsIgnoreScope.Deck
            else -> error("Invalid --scope value '$raw' (expected element, slide, or deck)")
        }

    fun runVerifyRewrite(
        beforeRaw: String,
        afterRaw: String,
        slideId: String?,
        jsonOutput: Boolean,
        appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
        env: (String) -> String? = System::getenv,
    ): Int {
        val beforeText = runCatching { resolveTextInput(beforeRaw, "--before") }.getOrElse { err ->
            return emitRewriteError(jsonOutput, "REWRITE_INPUT_ERROR", err.message ?: "Invalid --before input.")
        }
        val afterText = runCatching { resolveTextInput(afterRaw, "--after") }.getOrElse { err ->
            return emitRewriteError(jsonOutput, "REWRITE_INPUT_ERROR", err.message ?: "Invalid --after input.")
        }
        if (beforeText.isBlank()) {
            return emitRewriteError(jsonOutput, "REWRITE_INPUT_ERROR", "--before text must not be blank.")
        }
        if (afterText.isBlank()) {
            return emitRewriteError(jsonOutput, "REWRITE_INPUT_ERROR", "--after text must not be blank.")
        }

        val config = runCatching { resolveInsightsConfig(appPaths = appPaths, env = env) }.getOrElse { err ->
            return emitRewriteError(
                jsonOutput = jsonOutput,
                code = "INSIGHTS_CONFIG_ERROR",
                message = err.message ?: "Failed to resolve SystemOne configuration.",
            )
        }

        val verdict = try {
            runBlocking {
                evaluatorFactory(appPaths).use { evaluator ->
                    evaluator.verifyMeaningPreserved(
                        config = config,
                        beforeText = beforeText,
                        afterText = afterText,
                        slideId = slideId,
                    )
                }
            }
        } catch (cal: SystemOneCalibrationException) {
            return emitRewriteError(
                jsonOutput = jsonOutput,
                code = "SYSTEMONE_CALIBRATION_FAILED",
                message = cal.message ?: "Configured SystemOne model failed calibration.",
            )
        } catch (err: SystemOneException) {
            return emitRewriteError(
                jsonOutput = jsonOutput,
                code = "SYSTEMONE_ERROR",
                message = err.message ?: "SystemOne evaluation failed.",
            )
        } catch (err: Exception) {
            return emitRewriteError(
                jsonOutput = jsonOutput,
                code = "VERIFY_REWRITE_ERROR",
                message = err.message ?: (err::class.simpleName ?: "Rewrite verification failed."),
            )
        }

        val exitCode = when (verdict.verdict) {
            Verdict.Pass -> EXIT_OK
            Verdict.Fail -> EXIT_FAILED
            Verdict.Abstain -> EXIT_ABSTAIN
        }

        if (jsonOutput) {
            val payload = VerifyRewriteCliJsonReport(
                checkId = verdict.checkId,
                verdict = verdict.verdict.name.lowercase(),
                passed = verdict.verdict == Verdict.Pass,
                abstained = verdict.verdict == Verdict.Abstain,
                exitCode = exitCode,
                slideId = slideId,
                meanTrueProbability = verdict.meanTrueProbability,
                defectScore = verdict.defectScore,
                sampleProbabilities = verdict.sampleProbabilities,
                model = verdict.model,
                resolvedModel = verdict.resolvedModel,
                contentHash = verdict.contentHash,
                calibrationHash = verdict.calibrationHash,
                fromCache = verdict.fromCache,
            )
            println(prettyJson.encodeToString(payload))
        } else {
            val status = when (verdict.verdict) {
                Verdict.Pass -> "PASS"
                Verdict.Fail -> "FAIL"
                Verdict.Abstain -> "ABSTAIN"
            }
            val slideTag = slideId?.takeIf { it.isNotBlank() }?.let { " slide=$it" }.orEmpty()
            val cacheTag = if (verdict.fromCache) " [cached]" else ""
            println(
                "Verify rewrite ($status$cacheTag)$slideTag: " +
                    "meaning_preserved=${verdict.verdict.name.lowercase()} " +
                    "(pTrue=%.4f, model=${verdict.resolvedModel ?: verdict.model})"
                        .format(java.util.Locale.US, verdict.meanTrueProbability),
            )
        }
        return exitCode
    }

    fun runInsightsIgnoreList(
        deckArg: String,
        dirArg: String?,
        jsonOutput: Boolean,
    ): Int {
        val target = runCatching { resolveIgnoreSidecarTarget(deckArg, dirArg) }.getOrElse { err ->
            return emitIgnoreError(jsonOutput, err.message ?: "Failed to resolve deck ignore sidecar.")
        }
        val (doc, warning) = when (val loadRes = target.store.loadWithResult()) {
            is InsightsIgnoreDecodeResult.Loaded -> loadRes.document to target.store.lastLoadWarning
            is InsightsIgnoreDecodeResult.FallbackEmpty -> {
                return emitIgnoreError(
                    jsonOutput,
                    "Failed to read/decode ${target.sidecarLabel}: ${loadRes.reason}",
                )
            }
        }
        if (warning != null && !jsonOutput) {
            System.err.println("Warning: $warning")
        }
        if (jsonOutput) {
            val report = InsightsIgnoreCliJsonReport(
                deckId = target.deckId,
                sidecarFile = target.sidecarLabel,
                readOnly = target.store.isReadOnly,
                format = doc.format,
                count = doc.ignores.size,
                ignores = doc.ignores,
                warning = warning,
            )
            println(prettyJson.encodeToString(report))
        } else {
            println("Insights ignores for '${target.deckId}' (${target.sidecarLabel}): ${doc.ignores.size} entry(ies)")
            for (entry in doc.ignores) {
                val targetParts = listOfNotNull(
                    entry.slideId?.let { "slide=$it" },
                    entry.nodeId?.let { "node=$it" },
                ).joinToString(" ")
                val scopeDetail = if (targetParts.isEmpty()) entry.scope.name.lowercase() else "${entry.scope.name.lowercase()} $targetParts"
                val noteSuffix = entry.note?.let { " — $it" }.orEmpty()
                println("  - ${entry.rule} [$scopeDetail]$noteSuffix")
            }
        }
        return EXIT_OK
    }

    fun runInsightsIgnoreAdd(
        deckArg: String,
        dirArg: String?,
        rule: String,
        scope: InsightsIgnoreScope,
        slideId: String?,
        nodeId: String?,
        note: String?,
        jsonOutput: Boolean,
    ): Int {
        scopeThatDropsAnId(scope, slideId, nodeId)?.let { return emitIgnoreError(jsonOutput, it) }
        val entry = InsightsIgnoreEntry(
            rule = rule,
            scope = scope,
            slideId = slideId,
            nodeId = nodeId,
            note = note,
        ).normalized()
        if (!entry.isApplicable()) {
            val hint = when (scope) {
                InsightsIgnoreScope.Element -> "scope 'element' requires --rule, --slide, and --node"
                InsightsIgnoreScope.Slide -> "scope 'slide' requires --rule and --slide"
                InsightsIgnoreScope.Deck -> "scope 'deck' requires --rule"
            }
            return emitIgnoreError(jsonOutput, "Invalid ignore entry ($hint).")
        }
        val target = runCatching { resolveIgnoreSidecarTarget(deckArg, dirArg) }.getOrElse { err ->
            return emitIgnoreError(jsonOutput, err.message ?: "Failed to resolve deck ignore sidecar.")
        }
        target.document?.let { unknownIgnoreTarget(it, entry) }?.let { problem ->
            return emitIgnoreError(jsonOutput, problem)
        }
        // Without the deck, the ids of a slide or element ignore are saved as given.
        val warning = "The deck could not be read, so the slide and element ids were not checked."
            .takeIf { target.document == null && entry.slideId != null && !target.store.isReadOnly }
        val stored = (target.store.loadWithResult() as? InsightsIgnoreDecodeResult.Loaded)?.document?.canonicalized()
        val same = stored?.ignores?.firstOrNull { it.ignoresSameAs(entry) }
        // Adding it again without a note keeps the note it has.
        if (stored != null && same != null && (entry.note == null || entry.note == same.note)) {
            return emitAlreadyIgnored(target, stored, same, warning, jsonOutput)
        }
        var before: InsightsIgnoreDocument? = null
        val updateResult = target.store.update { current ->
            before = current
            current.copy(ignores = current.ignores + entry)
        }
        return emitIgnoreUpdateResult(
            action = "add",
            target = target,
            before = before,
            updateResult = updateResult,
            entry = entry,
            changesNote = same != null,
            warning = warning,
            jsonOutput = jsonOutput,
        )
    }

    /** Why [scope] is not the one for these ids, or `null` when it uses each id that is given. */
    private fun scopeThatDropsAnId(scope: InsightsIgnoreScope, slideId: String?, nodeId: String?): String? {
        val name = scope.name.lowercase()
        return when {
            scope != InsightsIgnoreScope.Element && !nodeId.isNullOrBlank() ->
                "scope '$name' does not use --node. For that element only, use --scope=element."
            scope == InsightsIgnoreScope.Deck && !slideId.isNullOrBlank() ->
                "scope 'deck' does not use --slide. For that slide only, use --scope=slide."
            else -> null
        }
    }

    /** Whether both entries hide the same findings, whatever their notes say. */
    private fun InsightsIgnoreEntry.ignoresSameAs(other: InsightsIgnoreEntry): Boolean =
        copy(note = null) == other.copy(note = null)

    private fun emitAlreadyIgnored(
        target: ResolvedIgnoreTarget,
        document: InsightsIgnoreDocument,
        entry: InsightsIgnoreEntry,
        warning: String?,
        jsonOutput: Boolean,
    ): Int {
        if (jsonOutput) {
            val report = InsightsIgnoreMutationCliJsonReport(
                action = "add",
                deckId = target.deckId,
                sidecarFile = target.sidecarLabel,
                changed = false,
                count = document.ignores.size,
                entry = entry,
                ignores = document.ignores,
                warning = warning,
            )
            println(prettyJson.encodeToString(report))
        } else {
            println("Already ignored: '${entry.rule}' (${entry.scope.name.lowercase()}) in ${target.sidecarLabel}")
            warning?.let { println("Warning: $it") }
        }
        return EXIT_OK
    }

    fun runInsightsIgnoreRestore(
        deckArg: String,
        dirArg: String?,
        rule: String,
        scope: InsightsIgnoreScope,
        slideId: String?,
        nodeId: String?,
        deleteWhenEmpty: Boolean,
        jsonOutput: Boolean,
    ): Int {
        scopeThatDropsAnId(scope, slideId, nodeId)?.let { return emitIgnoreError(jsonOutput, it) }
        val entry = InsightsIgnoreEntry(
            rule = rule,
            scope = scope,
            slideId = slideId,
            nodeId = nodeId,
        ).normalized()
        if (!entry.isApplicable()) {
            val hint = when (scope) {
                InsightsIgnoreScope.Element -> "scope 'element' requires --rule, --slide, and --node"
                InsightsIgnoreScope.Slide -> "scope 'slide' requires --rule and --slide"
                InsightsIgnoreScope.Deck -> "scope 'deck' requires --rule"
            }
            return emitIgnoreError(jsonOutput, "Invalid ignore entry ($hint).")
        }
        val target = runCatching { resolveIgnoreSidecarTarget(deckArg, dirArg) }.getOrElse { err ->
            return emitIgnoreError(jsonOutput, err.message ?: "Failed to resolve deck ignore sidecar.")
        }
        if (target.store.isReadOnly) {
            return emitIgnoreError(jsonOutput, "Insights ignore sidecar is read-only: ${target.sidecarLabel}")
        }
        val beforeDoc = when (val loadRes = target.store.loadWithResult()) {
            is InsightsIgnoreDecodeResult.Loaded -> loadRes.document
            is InsightsIgnoreDecodeResult.FallbackEmpty -> {
                return emitIgnoreError(
                    jsonOutput,
                    "Failed to read/decode ${target.sidecarLabel}: ${loadRes.reason}",
                )
            }
        }
        val beforeCount = beforeDoc.ignores.size
        val removed = target.store.restoreIgnore(entry, deleteWhenEmpty = deleteWhenEmpty)
        if (!removed) {
            val warnMsg = target.store.lastLoadWarning
            val msg = if (warnMsg != null) {
                "Failed to update ${target.sidecarLabel}: $warnMsg"
            } else {
                "No matching ignore entry found for ${entry.rule} (${entry.scope.name.lowercase()}) in ${target.sidecarLabel}."
            }
            return emitIgnoreError(jsonOutput, msg)
        }
        val afterDoc = target.store.load()
        if (jsonOutput) {
            val report = InsightsIgnoreMutationCliJsonReport(
                action = "restore",
                deckId = target.deckId,
                sidecarFile = target.sidecarLabel,
                changed = beforeCount != afterDoc.ignores.size,
                count = afterDoc.ignores.size,
                entry = entry,
                ignores = afterDoc.ignores,
            )
            println(prettyJson.encodeToString(report))
        } else {
            println(
                "Restored ignore '${entry.rule}' (${entry.scope.name.lowercase()}) in ${target.sidecarLabel} " +
                    "(${afterDoc.ignores.size} remaining)",
            )
        }
        return EXIT_OK
    }

    private fun emitIgnoreUpdateResult(
        action: String,
        target: ResolvedIgnoreTarget,
        before: InsightsIgnoreDocument?,
        updateResult: InsightsIgnoreUpdateResult,
        entry: InsightsIgnoreEntry,
        changesNote: Boolean,
        warning: String?,
        jsonOutput: Boolean,
    ): Int = when (updateResult) {
        is InsightsIgnoreUpdateResult.Updated -> {
            if (jsonOutput) {
                val report = InsightsIgnoreMutationCliJsonReport(
                    action = action,
                    deckId = target.deckId,
                    sidecarFile = target.sidecarLabel,
                    changed = updateResult.document != before,
                    count = updateResult.document.ignores.size,
                    entry = entry,
                    ignores = updateResult.document.ignores,
                    warning = warning,
                )
                println(prettyJson.encodeToString(report))
            } else {
                val ignore = "'${entry.rule}' (${entry.scope.name.lowercase()})"
                println(
                    if (changesNote) {
                        "Already ignored: $ignore in ${target.sidecarLabel}. Changed its note."
                    } else {
                        "Added ignore $ignore to ${target.sidecarLabel} (${updateResult.document.ignores.size} total)"
                    },
                )
                warning?.let { println("Warning: $it") }
            }
            EXIT_OK
        }
        is InsightsIgnoreUpdateResult.ReadOnly -> emitIgnoreError(jsonOutput, updateResult.reason)
        is InsightsIgnoreUpdateResult.LoadFailed -> emitIgnoreError(jsonOutput, updateResult.reason)
        is InsightsIgnoreUpdateResult.Rejected -> emitIgnoreError(jsonOutput, updateResult.reason)
        is InsightsIgnoreUpdateResult.SaveFailed -> emitIgnoreError(jsonOutput, updateResult.message)
    }

    private fun resolveTextInput(raw: String, flagName: String): String {
        if (raw.startsWith("@@")) return raw.drop(1)
        if (!raw.startsWith("@")) return raw
        val pathSpec = raw.removePrefix("@").trim()
        require(pathSpec.isNotEmpty()) { "$flagName=@<path> requires a file path." }
        val file = Path.of(pathSpec).toAbsolutePath().normalize()
        require(Files.isRegularFile(file)) { "$flagName file not found: $file. For text that starts with @, write @@." }
        return readUtf8Text(file)
    }

    private data class ResolvedIgnoreTarget(
        val deckId: String,
        val sidecarLabel: String,
        val store: InsightsIgnoreStore,
        /** The deck itself; `null` when it cannot be read, or when it is a bundled deck, whose ignores are read-only. */
        val document: DeckDocument?,
    )

    private fun resolveIgnoreSidecarTarget(deckArg: String, dirArg: String?): ResolvedIgnoreTarget {
        val deckPathCandidate = Path.of(deckArg)
        val isDirectPath = deckArg.endsWith(".deck.json") ||
            deckArg.endsWith(".json") ||
            Files.isRegularFile(deckPathCandidate)
        val decksDir = if (isDirectPath) resolveDefaultDecksDirectory(dirArg) else requestedDecksDirectory(dirArg)

        val entry = if (isDirectPath) {
            require(Files.isRegularFile(deckPathCandidate)) {
                "Deck file not found: ${deckPathCandidate.toAbsolutePath().normalize()}"
            }
            dev.sebastiano.ciacola.DeckEntry.forExternalFile(deckPathCandidate)
        } else {
            val catalog = dev.sebastiano.ciacola.DeckCatalog.discoverEntries(decksDir)
            dev.sebastiano.ciacola.DeckCatalog.byIdOrNull(deckArg, catalog)
                ?: error("Unknown deck '$deckArg'. Available: ${catalog.joinToString { it.id }}")
        }
        val source = resolveDeckSource(entry, decksDir?.toAbsolutePath()?.toString())
        // The ignores of a document are inside it. Studio never reads a file beside it.
        require(source !is DeckSource.File || !isCiacolaDocument(source.file)) {
            "$deckArg is a .ciacola document. Unpack it first, with the unpack command, and use the .deck.json file from it."
        }
        val store = source.resolveInsightsIgnoreStore()
        val label = when (val s = source) {
            is DeckSource.File -> InsightsIgnoreStore.sidecarPathForDeckFile(s.file).toString()
            is DeckSource.Resource -> "classpath:${InsightsIgnoreStore.sidecarResourcePathForDeckResource(s.resourcePath)}"
        }
        val document = (source as? DeckSource.File)?.let { file ->
            runCatching {
                DeckDocumentCodec.decode(
                    rawText = Files.readString(file.file, StandardCharsets.UTF_8),
                    specimens = entry.specimens,
                    effects = BuildEffectRegistry.Standard,
                    migrations = DeckMigrations.Default,
                )
            }.getOrNull() as? DeckDecodeResult.Success
        }?.document
        return ResolvedIgnoreTarget(
            deckId = document?.id ?: entry.id,
            sidecarLabel = label,
            store = store,
            document = document,
        )
    }

    private fun emitRewriteError(jsonOutput: Boolean, code: String, message: String): Int {
        if (jsonOutput) {
            println(
                prettyJson.encodeToString(
                    VerifyRewriteErrorJsonReport(
                        code = code,
                        message = message,
                        passed = false,
                        abstained = false,
                        exitCode = EXIT_FAILED,
                    ),
                ),
            )
        } else {
            System.err.println("Error [$code]: $message")
        }
        return EXIT_FAILED
    }

    private fun emitIgnoreError(jsonOutput: Boolean, message: String): Int {
        if (jsonOutput) {
            println(
                prettyJson.encodeToString(
                    InsightsIgnoreErrorJsonReport(
                        ok = false,
                        error = message,
                    ),
                ),
            )
        } else {
            System.err.println("Error: $message")
        }
        return EXIT_FAILED
    }
}

internal enum class LintFailThreshold {
    Error,
    Warning,
    Insight,
}

@Serializable
internal data class VerifyRewriteCliJsonReport(
    val checkId: String,
    val verdict: String,
    val passed: Boolean,
    val abstained: Boolean,
    val exitCode: Int,
    val slideId: String? = null,
    val meanTrueProbability: Double,
    val defectScore: Double,
    val sampleProbabilities: List<Double>,
    val model: String,
    val resolvedModel: String? = null,
    val contentHash: String,
    val calibrationHash: String,
    val fromCache: Boolean,
)

@Serializable
internal data class VerifyRewriteErrorJsonReport(
    val code: String,
    val message: String,
    val passed: Boolean,
    val abstained: Boolean,
    val exitCode: Int,
)

@Serializable
internal data class InsightsIgnoreCliJsonReport(
    val deckId: String,
    val sidecarFile: String,
    val readOnly: Boolean,
    val format: Int,
    val count: Int,
    val ignores: List<InsightsIgnoreEntry>,
    val warning: String? = null,
)

@Serializable
internal data class InsightsIgnoreMutationCliJsonReport(
    val action: String,
    val deckId: String,
    val sidecarFile: String,
    val changed: Boolean,
    val count: Int,
    val entry: InsightsIgnoreEntry,
    val ignores: List<InsightsIgnoreEntry>,
    val warning: String? = null,
)

@Serializable
internal data class InsightsIgnoreErrorJsonReport(
    val ok: Boolean,
    val error: String,
)
