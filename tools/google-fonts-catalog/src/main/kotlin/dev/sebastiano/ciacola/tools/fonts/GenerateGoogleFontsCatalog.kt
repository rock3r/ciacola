package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.FontMetricsExtractor
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogCodec
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogSource
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Generates the offline Google Fonts catalog of deck-core.
 *
 * It reads the `google/fonts` repository at one commit through public, keyless endpoints:
 * - the GitHub tree API, once, to list the family folders;
 * - `raw.githubusercontent.com`, for every `METADATA.pb` and for one upright font file per family.
 *
 * The font files are needed for the `fvar` axes and the geometric metrics. They are held in memory
 * (or in `--cache-dir`, when given) and are never written to the repository.
 *
 * Popularity ranks come from `https://fonts.google.com/metadata/fonts` (`--popularity live`), or
 * are copied from the existing catalog (`--popularity reuse`, the default) so that a rebuild at the
 * same commit gives the same file.
 *
 * The generator never shrinks the catalog by accident. When a family cannot be downloaded or its
 * `METADATA.pb` cannot be read, it stops, leaves the existing catalog untouched, and exits with an
 * error. `--allow-partial true` writes the catalog anyway and keeps the previous entry of each
 * failed family. It writes the output to a temporary file and renames it, so a crash never leaves
 * a half-written catalog.
 *
 * Arguments: `--revision <commit|main>`, `--output <file>`, `--popularity live|reuse|none`,
 * `--cache-dir <dir>`, `--parallelism <n>`, `--limit <n>` (first n families, for trial runs),
 * `--allow-partial true|false` (default `false`).
 */
fun main(args: Array<String>) {
    val report = GoogleFontsCatalogGenerator(GeneratorOptions.parse(args.toList())).run()
    if (!report.written) exitProcess(1)
}

data class GeneratorOptions(
    val revision: String,
    val output: File,
    val popularity: String = "reuse",
    val cacheDir: File? = null,
    val parallelism: Int = 8,
    val limit: Int? = null,
    val allowPartial: Boolean = false,
) {
    companion object {
        fun parse(args: List<String>): GeneratorOptions {
            val map = HashMap<String, String>()
            var i = 0
            while (i < args.size) {
                val key = args[i]
                require(key.startsWith("--") && i + 1 < args.size) { "Expected '--name value', got '$key'." }
                map[key.removePrefix("--")] = args[i + 1]
                i += 2
            }
            val popularity = map["popularity"] ?: "reuse"
            require(popularity in setOf("live", "reuse", "none")) { "--popularity must be live, reuse, or none." }
            return GeneratorOptions(
                revision = map["revision"] ?: error("--revision is required."),
                output = File(map["output"] ?: error("--output is required.")),
                popularity = popularity,
                cacheDir = map["cache-dir"]?.takeIf { it.isNotBlank() }?.let(::File),
                parallelism = map["parallelism"]?.toInt()?.coerceIn(1, 32) ?: 8,
                limit = map["limit"]?.takeIf { it.isNotBlank() }?.toInt(),
                allowPartial = map["allow-partial"]?.toBooleanStrict() ?: false,
            )
        }
    }
}

/**
 * The outcome of a run.
 *
 * @property written `true` when the output file was replaced.
 * @property failures Problems that stopped the run, or (with `--allow-partial`) families whose
 *   previous entry was kept.
 * @property warnings Families that are in the catalog but lack data, for example a font file that
 *   the metrics extractor cannot read.
 * @property removedFamilies Families of the previous catalog that the new one no longer has.
 */
data class GenerationReport(
    val written: Boolean,
    val familyCount: Int = 0,
    val failures: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val removedFamilies: List<String> = emptyList(),
)

/** Fails a run before anything is written. */
class GenerationAbortedException(message: String, cause: Throwable? = null) : Exception(message, cause)

class GoogleFontsCatalogGenerator(
    private val options: GeneratorOptions,
    private val fetcher: CatalogFetcher = HttpCatalogFetcher(),
    private val log: (String) -> Unit = { println("[google-fonts-catalog] $it") },
) {
    fun run(): GenerationReport = try {
        generate()
    } catch (error: GenerationAbortedException) {
        log("ABORTED: ${error.message}. The catalog at ${options.output} was not changed.")
        GenerationReport(written = false, failures = listOf(error.message.orEmpty()))
    }

    private fun generate(): GenerationReport {
        val existingText = options.output.takeIf { it.isFile }?.readText()
        val existing = existingText?.let { GoogleFontsCatalogCodec.decode(it).families }.orEmpty()
        val revision = resolveRevision(options.revision)
        log("Reading google/fonts at $revision")
        val tree = fetchTree(revision)
        val familyDirs = tree.keys.filter { it.endsWith("/METADATA.pb") }.map { it.removeSuffix("/METADATA.pb") }
            .filter { it.count { c -> c == '/' } == 1 }
            .sorted()
            .let { dirs -> options.limit?.let { dirs.take(it) } ?: dirs }
        if (familyDirs.isEmpty()) throw GenerationAbortedException("The repository tree lists no family folders")
        log("Found ${familyDirs.size} family folders")
        val popularity = loadPopularity(existingText)

        val failures = ConcurrentLinkedQueue<String>()
        val warnings = ConcurrentLinkedQueue<String>()
        val inputs = collectAll(revision, familyDirs, tree, failures, warnings)
        val failedDirs = familyDirs.toSet() - inputs.map { it.metadata.repoDir }.toSet()

        val carried = ArrayList<GoogleFontFamily>()
        if (failedDirs.isNotEmpty()) {
            val summary = "${failedDirs.size} families could not be collected: ${failedDirs.sorted().joinToString()}"
            if (!options.allowPartial) {
                failures.sorted().forEach { log("  $it") }
                throw GenerationAbortedException("$summary. Rerun, or pass --allow-partial true to keep their previous entries")
            }
            val previous = existing.associateBy { it.repoDir }
            for (dir in failedDirs.sorted()) {
                previous[dir]?.let { carried += it } ?: warnings.add("$dir: failed and has no previous entry, so it is left out")
            }
            log("WARNING: $summary. Kept ${carried.size} previous entries (--allow-partial).")
        }

        val source = GoogleFontsCatalogSource(
            repository = "https://github.com/google/fonts",
            revision = revision,
            popularitySource = popularity.source,
            popularityDate = popularity.date,
        )
        val families = inputs.map { CatalogBuilder.family(it, popularity.ranks) } + carried
        val text = GoogleFontsCatalogCodec.encode(source, families, CatalogBuilder.HEADER)
        writeAtomically(options.output, text)

        val newDirs = families.map { it.repoDir }.toSet()
        val removed = if (options.limit == null) existing.filter { it.repoDir !in newDirs }.map { it.repoDir }.sorted() else emptyList()
        log("Wrote ${families.size} families (${text.length} bytes) to ${options.output}")
        if (removed.isNotEmpty()) log("${removed.size} families of the previous catalog are gone upstream: ${removed.joinToString()}")
        if (warnings.isNotEmpty()) {
            log("${warnings.size} families are in the catalog with missing data:")
            warnings.sorted().forEach { log("  $it") }
        }
        return GenerationReport(true, families.size, failures.sorted(), warnings.sorted(), removed)
    }

    private fun collectAll(
        revision: String,
        familyDirs: List<String>,
        tree: Map<String, Long>,
        failures: MutableCollection<String>,
        warnings: MutableCollection<String>,
    ): List<FamilyInput> {
        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(options.parallelism)
        try {
            return pool.invokeAll(
                familyDirs.map { dir ->
                    Callable {
                        val input = runCatching { collect(revision, dir, tree, warnings) }
                            .onFailure { failures += "$dir: ${it.message ?: it::class.simpleName}" }
                            .getOrNull()
                        val count = done.incrementAndGet()
                        if (count % 100 == 0) log("$count/${familyDirs.size} families")
                        input
                    }
                },
            ).mapNotNull { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }

    private data class Popularity(val ranks: Map<String, Int>, val source: String?, val date: String?)

    private fun loadPopularity(existingText: String?): Popularity = when (options.popularity) {
        "none" -> Popularity(emptyMap(), null, null)
        "reuse" -> {
            val header = existingText?.lineSequence()?.firstOrNull { it.startsWith("@popularity\t") }?.split('\t')
            val ranks = existingText?.let(CatalogBuilder::ranksFromCatalog).orEmpty()
            if (header == null || ranks.isEmpty()) {
                throw GenerationAbortedException(
                    "--popularity reuse needs an existing catalog with popularity ranks at ${options.output}; " +
                        "use --popularity live or none",
                )
            }
            Popularity(ranks, header.getOrNull(1), header.getOrNull(2))
        }
        else -> {
            val url = POPULARITY_URL
            val ranks = try {
                CatalogBuilder.parsePopularity(fetch(url).decodeToString())
            } catch (error: Exception) {
                throw GenerationAbortedException("Could not read popularity ranks from $url: ${error.message}", error)
            }
            if (ranks.isEmpty()) throw GenerationAbortedException("$url returned no popularity ranks")
            log("Read ${ranks.size} popularity ranks")
            Popularity(ranks, url, LocalDate.now(ZoneOffset.UTC).toString())
        }
    }

    private fun collect(revision: String, dir: String, tree: Map<String, Long>, warnings: MutableCollection<String>): FamilyInput {
        val metadataText = fetch(rawUrl(revision, "$dir/METADATA.pb")).decodeToString()
        val metadata = try {
            FamilyMetadata.parse(dir, metadataText)
        } catch (error: IllegalArgumentException) {
            throw IOException("METADATA.pb cannot be read: ${error.message}", error)
        }
        val face = metadata.representative
        if (face == null) {
            warnings += "$dir: METADATA.pb lists no font files, so it has no axes or metrics"
            return FamilyInput(metadata, null)
        }
        val path = "$dir/${face.filename}"
        if (path !in tree) {
            warnings += "$dir: ${face.filename} is not in the repository, so it has no axes or metrics"
            return FamilyInput(metadata, null)
        }
        val bytes = fontBytes(revision, path)
        val metrics = runCatching { FontMetricsExtractor.extract(bytes) }.getOrNull()
        if (metrics == null) warnings += "$dir: the metrics extractor cannot read ${face.filename}, so it has no axes or metrics"
        return FamilyInput(metadata, metrics)
    }

    private fun fontBytes(revision: String, path: String): ByteArray {
        val cache = options.cacheDir?.let { File(it, "$revision/$path") }
        if (cache != null && cache.isFile) return cache.readBytes()
        val bytes = fetch(rawUrl(revision, path))
        if (cache != null) {
            cache.parentFile.mkdirs()
            cache.writeBytes(bytes)
        }
        return bytes
    }

    private fun resolveRevision(revision: String): String {
        if (Regex("[0-9a-f]{40}").matches(revision)) return revision
        return try {
            val json = Json.parseToJsonElement(fetch("$GITHUB_API/commits/$revision").decodeToString()) as JsonObject
            json["sha"]!!.jsonPrimitive.content
        } catch (error: Exception) {
            throw GenerationAbortedException("Could not resolve revision '$revision': ${error.message}", error)
        }
    }

    /** Returns path to size for every file of the repository at [revision]. */
    private fun fetchTree(revision: String): Map<String, Long> {
        val json = try {
            Json.parseToJsonElement(fetch("$GITHUB_API/git/trees/$revision?recursive=1").decodeToString()) as JsonObject
        } catch (error: Exception) {
            throw GenerationAbortedException("Could not list the repository tree: ${error.message}", error)
        }
        if (json["truncated"]?.jsonPrimitive?.contentOrNull != "false") {
            throw GenerationAbortedException("The GitHub tree listing is truncated or incomplete, so families would be missing")
        }
        val entries = json["tree"] as? JsonArray ?: throw GenerationAbortedException("The GitHub tree listing has no entries")
        return entries.associate { entry ->
            val obj = entry as JsonObject
            obj["path"]!!.jsonPrimitive.content to (obj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L)
        }
    }

    private fun fetch(url: String): ByteArray = fetcher.get(url)

    private fun rawUrl(revision: String, path: String): String =
        URI("https", "raw.githubusercontent.com", "/google/fonts/$revision/$path", null).toASCIIString()

    companion object {
        const val GITHUB_API = "https://api.github.com/repos/google/fonts"
        const val POPULARITY_URL = "https://fonts.google.com/metadata/fonts"

        /** Writes [text] to a temporary file next to [target] and renames it over [target]. */
        fun writeAtomically(target: File, text: String) {
            val dir = (target.absoluteFile.parentFile ?: File(".")).also { it.mkdirs() }
            val temp = Files.createTempFile(dir.toPath(), ".${target.name}.", ".tmp")
            try {
                Files.writeString(temp, text)
                try {
                    Files.move(temp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
    }
}
