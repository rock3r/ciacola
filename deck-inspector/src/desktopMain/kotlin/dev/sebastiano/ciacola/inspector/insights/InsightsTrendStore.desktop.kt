package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureStore
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.io.path.name
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Current `insights-history` snapshot format version. */
const val CURRENT_INSIGHTS_TREND_FORMAT_VERSION: Int = 1

/** Directory under `CiacolaAppPaths.dataDir` holding per-deck Insights trend snapshots. */
const val INSIGHTS_HISTORY_DIR_NAME: String = "insights-history"

/** Snapshots kept per deck; older ones are pruned on every write, except the newest of each kind of check. */
const val DEFAULT_INSIGHTS_TREND_RETENTION: Int = 30

/** One open finding as recorded in a snapshot: enough to diff runs and count by category. */
@Serializable
data class InsightsTrendFinding(
    val id: String,
    val code: String,
    val severity: String,
    val source: String,
    val slideId: String,
)

/**
 * A compact record of one full-deck check: when it ran, what the deck looked like (per-slide
 * content hashes) and which findings were open. Snapshots only compare with earlier ones of the
 * same [origin], [level] and [themes], so a CLI run never diffs against a Studio run and a
 * light-theme check never reads as fixing dark-theme findings.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class InsightsTrendSnapshot(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_INSIGHTS_TREND_FORMAT_VERSION,
    val deckId: String,
    val recordedAtMillis: Long,
    /** `studio` or `cli`. */
    val origin: String,
    /** Insights level the check ran at (`structure` or `all`). */
    val level: String,
    /** Themes the check audited, sorted. */
    val themes: List<String> = emptyList(),
    val deckFingerprint: String,
    /** Content hash of every slide, keyed by slide ID, in deck order. */
    val slideHashes: Map<String, String>,
    val findings: List<InsightsTrendFinding>,
    /** IDs of the findings that the check found too, but that the author has hidden. They are not in [findings]. */
    val hiddenIds: List<String> = emptyList(),
) {
    /** Open finding counts keyed by `severity/source`, e.g. `insight/CopyInsight`. */
    val openByCategory: Map<String, Int>
        get() = findings.groupingBy { "${it.severity}/${it.source}" }.eachCount().toSortedMap()
}

/** What changed between a snapshot and the previous comparable one. */
@Serializable
data class InsightsTrendDelta(
    val previousRecordedAtMillis: Long,
    val resolvedCount: Int,
    val newCount: Int,
    val openCount: Int,
    val unchangedSlideCount: Int,
    val changedSlideCount: Int,
    /** Resolved finding counts keyed by `severity/source`. */
    val resolvedByCategory: Map<String, Int>,
)

object InsightsTrend {
    const val ORIGIN_STUDIO: String = "studio"
    const val ORIGIN_CLI: String = "cli"

    private val slideJson = Json { encodeDefaults = true }

    /** Finding sources produced by opt-in runs, never part of a snapshot. */
    private val OPTIONAL_RUN_SOURCES = setOf(DocumentLintSource.VisualInsight, DocumentLintSource.PlaybackPerformance)

    /** Content hash of one slide's full spec. */
    fun slideHash(slide: SlideSpec): String =
        InsightsHashing.sha256Hex(listOf(slideJson.encodeToString(SlideSpec.serializer(), slide))).take(24)

    /**
     * Builds a snapshot of [issues] for [document]. Visual critique and playback performance findings
     * are left out: they come from separate, optional runs, so including them would show them as
     * resolved whenever a later check skipped that run. [hiddenIssues] are the findings that the author
     * has hidden: Hide does not resolve a finding, and Unhide does not make a new one.
     */
    fun snapshot(
        document: DeckDocument,
        issues: List<DocumentLintIssue>,
        origin: String,
        level: InsightsLevel,
        themeNames: Collection<String>,
        recordedAtMillis: Long = System.currentTimeMillis(),
        hiddenIssues: List<DocumentLintIssue> = emptyList(),
    ): InsightsTrendSnapshot {
        val slideHashes = LinkedHashMap<String, String>()
        for (slide in document.slides) slideHashes[slide.id] = slideHash(slide)
        val findings = issues
            .filter { it.source !in OPTIONAL_RUN_SOURCES }
            .distinctBy { it.id }
            .sortedBy { it.id }
            .map {
                InsightsTrendFinding(
                    id = it.id,
                    code = it.code,
                    severity = it.severity.name.lowercase(),
                    source = it.source.name,
                    slideId = it.slideId,
                )
            }
        return InsightsTrendSnapshot(
            deckId = document.id,
            recordedAtMillis = recordedAtMillis,
            origin = origin,
            level = level.name.lowercase(),
            themes = themeNames.distinct().sorted(),
            deckFingerprint = InsightsHashing.sha256Hex(slideHashes.map { (id, hash) -> "$id=$hash" }).take(24),
            slideHashes = slideHashes,
            findings = findings,
            hiddenIds = hiddenIssues.filter { it.source !in OPTIONAL_RUN_SOURCES }.map { it.id }.distinct().sorted(),
        )
    }

    fun delta(previous: InsightsTrendSnapshot, current: InsightsTrendSnapshot): InsightsTrendDelta {
        val currentIds = current.findings.mapTo(HashSet(current.hiddenIds)) { it.id }
        val previousIds = previous.findings.mapTo(HashSet(previous.hiddenIds)) { it.id }
        val resolved = previous.findings.filter { it.id !in currentIds }
        val unchanged = current.slideHashes.count { (id, hash) -> previous.slideHashes[id] == hash }
        return InsightsTrendDelta(
            previousRecordedAtMillis = previous.recordedAtMillis,
            resolvedCount = resolved.size,
            newCount = current.findings.count { it.id !in previousIds },
            openCount = current.findings.size,
            unchangedSlideCount = unchanged,
            changedSlideCount = current.slideHashes.size - unchanged,
            resolvedByCategory = resolved.groupingBy { "${it.severity}/${it.source}" }.eachCount().toSortedMap(),
        )
    }

    /** Short plain-English summary for the Insights popup, e.g. `3 resolved · 1 new since last check`. */
    fun summary(delta: InsightsTrendDelta): String {
        val parts = buildList {
            if (delta.resolvedCount > 0) add("${delta.resolvedCount} resolved")
            if (delta.newCount > 0) add("${delta.newCount} new")
        }
        return if (parts.isEmpty()) "No change since last check" else parts.joinToString(" · ") + " since last check"
    }
}

/**
 * Per-deck snapshot history under `CiacolaAppPaths.dataDir/insights-history/<deckId>/`, one JSON
 * file per check, keeping the newest [retention] files. The newest snapshot of each kind of check
 * (origin, level and themes) also stays, so many runs of one kind never remove the only snapshot
 * that the next check of another kind compares with.
 */
class InsightsTrendStore(
    private val rootDir: Path,
    private val retention: Int = DEFAULT_INSIGHTS_TREND_RETENTION,
) {
    constructor(appPaths: CiacolaAppPaths, retention: Int = DEFAULT_INSIGHTS_TREND_RETENTION) :
        this(appPaths.dataDir.resolve(INSIGHTS_HISTORY_DIR_NAME), retention)

    init {
        require(retention >= 1) { "Retention must keep at least one snapshot." }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
    }

    private val lock = Any()

    fun deckDir(deckId: String): Path = rootDir.resolve(VisualCaptureStore.safeName(deckId))

    /** Snapshots for [deckId], oldest first. Unreadable or newer-format files are skipped. */
    fun list(deckId: String): List<InsightsTrendSnapshot> = synchronized(lock) {
        snapshotFiles(deckId).mapNotNull { file ->
            read(file)?.takeIf { it.format == CURRENT_INSIGHTS_TREND_FORMAT_VERSION && it.deckId == deckId }
        }
    }

    private fun read(file: Path): InsightsTrendSnapshot? =
        runCatching { json.decodeFromString(InsightsTrendSnapshot.serializer(), Files.readString(file)) }.getOrNull()

    /** The newest earlier snapshot with the same origin, level and themes as [snapshot], if any. */
    fun previousComparable(snapshot: InsightsTrendSnapshot): InsightsTrendSnapshot? =
        list(snapshot.deckId).lastOrNull {
            it.origin == snapshot.origin && it.level == snapshot.level && it.themes == snapshot.themes &&
                it.recordedAtMillis <= snapshot.recordedAtMillis
        }

    /**
     * Writes [snapshot] (atomically), prunes the deck's history (see [InsightsTrendStore]) and returns
     * the delta against the previous comparable snapshot, or `null` for the first one.
     */
    fun record(snapshot: InsightsTrendSnapshot): InsightsTrendDelta? = synchronized(lock) {
        val previous = previousComparable(snapshot)
        val dir = deckDir(snapshot.deckId)
        Files.createDirectories(dir)
        val name = String.format(Locale.ROOT, "%013d-%s-%s.json", snapshot.recordedAtMillis, snapshot.origin, snapshot.level)
        val target = dir.resolve(name)
        val tmp = Files.createTempFile(dir, ".snapshot-", ".tmp")
        try {
            Files.writeString(tmp, json.encodeToString(InsightsTrendSnapshot.serializer(), snapshot), StandardCharsets.UTF_8)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
        prune(snapshot.deckId)
        previous?.let { InsightsTrend.delta(it, snapshot) }
    }

    private fun prune(deckId: String) {
        // Two decks can share a folder: ids in a non-Latin script all become underscores. The other
        // deck's history does not count here, and it is not deleted.
        val files = snapshotFiles(deckId).takeIf { it.size > retention }.orEmpty()
            .map { file -> file to read(file) }
            .filter { (_, snapshot) -> snapshot == null || snapshot.deckId == deckId }
        if (files.size <= retention) return
        // Oldest first, so the last file of each kind of check wins.
        val newestOfEachKind = files
            .mapNotNull { (file, snapshot) -> snapshot?.let { Triple(it.origin, it.level, it.themes) to file } }
            .toMap().values.toSet()
        files.take(files.size - retention).map { it.first }
            .filter { it !in newestOfEachKind }
            .forEach { runCatching { Files.deleteIfExists(it) } }
    }

    /** Snapshot files, oldest first (names start with a zero-padded timestamp). */
    private fun snapshotFiles(deckId: String): List<Path> {
        val dir = deckDir(deckId)
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.name.endsWith(".json") }.toList()
        }.sortedBy { it.name }
    }
}
