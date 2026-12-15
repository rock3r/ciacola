package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.FontMetricsExtractor
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogSource
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
 * Arguments: `--revision <commit|main>`, `--output <file>`, `--popularity live|reuse|none`,
 * `--cache-dir <dir>`, `--parallelism <n>`, `--limit <n>` (first n families, for trial runs).
 */
fun main(args: Array<String>) {
    val options = GeneratorOptions.parse(args.toList())
    val generator = GoogleFontsCatalogGenerator(options)
    val ok = generator.run()
    if (!ok) exitProcess(1)
}

data class GeneratorOptions(
    val revision: String,
    val output: File,
    val popularity: String,
    val cacheDir: File?,
    val parallelism: Int,
    val limit: Int?,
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
                limit = map["limit"]?.toInt(),
            )
        }
    }
}

class GoogleFontsCatalogGenerator(private val options: GeneratorOptions) {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(30))
        .build()
    private val downloadedBytes = AtomicLong()

    private fun log(message: String) = println("[google-fonts-catalog] $message")

    fun run(): Boolean {
        val revision = resolveRevision(options.revision)
        log("Reading google/fonts at $revision")
        val tree = fetchTree(revision)
        val familyDirs = tree.keys.filter { it.endsWith("/METADATA.pb") }.map { it.removeSuffix("/METADATA.pb") }
            .filter { it.count { c -> c == '/' } == 1 }
            .sorted()
            .let { dirs -> options.limit?.let { dirs.take(it) } ?: dirs }
        log("Found ${familyDirs.size} family folders")

        val ranks = loadRanks()
        val problems = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(options.parallelism)
        val inputs = try {
            pool.invokeAll(
                familyDirs.map { dir ->
                    Callable {
                        val input = runCatching { collect(revision, dir, tree, problems) }
                            .onFailure { problems += "$dir: ${it.message}" }
                            .getOrNull()
                        val count = done.incrementAndGet()
                        if (count % 100 == 0) log("$count/${familyDirs.size} families, ${downloadedBytes.get() / 1_000_000} MB")
                        input
                    }
                },
            ).mapNotNull { it.get() }
        } finally {
            pool.shutdownNow()
        }

        val source = GoogleFontsCatalogSource(
            repository = "https://github.com/google/fonts",
            revision = revision,
            popularitySource = ranks.second,
            popularityDate = ranks.third,
        )
        val text = CatalogBuilder.build(source, inputs, ranks.first)
        options.output.parentFile?.mkdirs()
        options.output.writeText(text)
        log("Wrote ${inputs.size} families (${text.length} bytes) to ${options.output}")
        log("Downloaded ${downloadedBytes.get() / 1_000_000} MB")
        if (problems.isNotEmpty()) {
            log("${problems.size} problems:")
            problems.sorted().forEach { log("  $it") }
        }
        return inputs.isNotEmpty()
    }

    /** Returns (ranks, source, date). Reuse reads the ranks of the current output file. */
    private fun loadRanks(): Triple<Map<String, Int>, String?, String?> = when (options.popularity) {
        "none" -> Triple(emptyMap(), null, null)
        "reuse" -> {
            val existing = options.output.takeIf { it.isFile }?.readText()
            if (existing == null) {
                log("No existing catalog to reuse popularity from; the catalog will have no ranks.")
                Triple(emptyMap(), null, null)
            } else {
                val header = existing.lineSequence().firstOrNull { it.startsWith("@popularity\t") }?.split('\t')
                Triple(CatalogBuilder.ranksFromCatalog(existing), header?.getOrNull(1), header?.getOrNull(2))
            }
        }
        else -> {
            val url = "https://fonts.google.com/metadata/fonts"
            val ranks = CatalogBuilder.parsePopularity(get(url).decodeToString())
            log("Read ${ranks.size} popularity ranks")
            Triple(ranks, url, LocalDate.now(ZoneOffset.UTC).toString())
        }
    }

    private fun collect(
        revision: String,
        dir: String,
        tree: Map<String, Long>,
        problems: MutableCollection<String>,
    ): FamilyInput {
        val metadata = FamilyMetadata.parse(dir, get(rawUrl(revision, "$dir/METADATA.pb")).decodeToString())
        val face = metadata.representative
        if (face == null) {
            problems += "$dir: METADATA.pb lists no font files"
            return FamilyInput(metadata, null)
        }
        val path = "$dir/${face.filename}"
        if (path !in tree) {
            problems += "$dir: ${face.filename} is not in the repository"
            return FamilyInput(metadata, null)
        }
        val metrics = FontMetricsExtractor.extract(fontBytes(revision, path))
        if (metrics == null) problems += "$dir: ${face.filename} is not an SFNT font"
        return FamilyInput(metadata, metrics)
    }

    private fun fontBytes(revision: String, path: String): ByteArray {
        val cache = options.cacheDir?.let { File(it, "$revision/$path") }
        if (cache != null && cache.isFile) return cache.readBytes()
        val bytes = get(rawUrl(revision, path))
        if (cache != null) {
            cache.parentFile.mkdirs()
            cache.writeBytes(bytes)
        }
        return bytes
    }

    private fun resolveRevision(revision: String): String {
        if (Regex("[0-9a-f]{40}").matches(revision)) return revision
        val json = Json.parseToJsonElement(get("https://api.github.com/repos/google/fonts/commits/$revision").decodeToString())
        return (json as JsonObject)["sha"]!!.jsonPrimitive.content
    }

    /** Returns path to size for every file of the repository at [revision]. */
    private fun fetchTree(revision: String): Map<String, Long> {
        val json = Json.parseToJsonElement(
            get("https://api.github.com/repos/google/fonts/git/trees/$revision?recursive=1").decodeToString(),
        ) as JsonObject
        check(json["truncated"]?.jsonPrimitive?.contentOrNull != "true") { "The GitHub tree listing is truncated." }
        return (json["tree"] as JsonArray).associate { entry ->
            val obj = entry as JsonObject
            obj["path"]!!.jsonPrimitive.content to (obj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L)
        }
    }

    private fun rawUrl(revision: String, path: String): String =
        URI("https", "raw.githubusercontent.com", "/google/fonts/$revision/$path", null).toASCIIString()

    private fun get(url: String): ByteArray {
        var lastError: Exception? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            try {
                val request = HttpRequest.newBuilder(URI(url))
                    .timeout(Duration.ofMinutes(3))
                    .header("User-Agent", "font-catalog-generator")
                    .GET()
                    .build()
                val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
                when {
                    response.statusCode() == 200 -> {
                        downloadedBytes.addAndGet(response.body().size.toLong())
                        return response.body()
                    }
                    response.statusCode() == 429 || response.statusCode() >= 500 ->
                        lastError = IOException("HTTP ${response.statusCode()} for $url")
                    else -> throw IOException("HTTP ${response.statusCode()} for $url")
                }
            } catch (error: IOException) {
                if (error.message?.startsWith("HTTP 4") == true && !error.message!!.startsWith("HTTP 429")) throw error
                lastError = error
            }
            Thread.sleep(1_000L shl attempt)
        }
        throw IOException("Giving up on $url", lastError)
    }

    private companion object {
        const val MAX_ATTEMPTS = 4
    }
}
