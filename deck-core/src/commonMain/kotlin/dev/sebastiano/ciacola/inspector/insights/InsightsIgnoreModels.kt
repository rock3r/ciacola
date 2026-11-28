package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Current supported `<deckId>.insights-ignores.json` schema format version. */
const val CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION: Int = 1

/**
 * Scope at which an [InsightsIgnoreEntry] suppresses Insights findings.
 *
 * Precedence during matching is:
 * 1. [Element] — suppresses `(rule, slideId, nodeId)`
 * 2. [Slide] — suppresses `(rule, slideId, *)`
 * 3. [Deck] — suppresses `(rule, *, *)`
 */
@Serializable
enum class InsightsIgnoreScope {
    @SerialName("element")
    Element,

    @SerialName("slide")
    Slide,

    @SerialName("deck")
    Deck,
}

/**
 * A single suppression rule stored in `<deckId>.insights-ignores.json`.
 */
@Immutable
@Serializable
data class InsightsIgnoreEntry(
    val rule: String,
    val scope: InsightsIgnoreScope,
    val slideId: String? = null,
    val nodeId: String? = null,
    val note: String? = null,
) {
    /**
     * Returns `true` when this entry suppresses a finding identified by ([findingRule], [findingSlideId], [findingNodeId]).
     */
    fun matches(
        findingRule: String,
        findingSlideId: String?,
        findingNodeId: String?,
    ): Boolean {
        if (!isApplicable() || rule != findingRule) return false
        return when (scope) {
            InsightsIgnoreScope.Element ->
                !slideId.isNullOrBlank() &&
                    !nodeId.isNullOrBlank() &&
                    slideId == findingSlideId &&
                    nodeId == findingNodeId

            InsightsIgnoreScope.Slide ->
                !slideId.isNullOrBlank() && slideId == findingSlideId

            InsightsIgnoreScope.Deck -> true
        }
    }

    /**
     * Returns `true` when this entry has valid, non-blank fields for its [scope].
     */
    fun isApplicable(): Boolean {
        if (rule.isBlank()) return false
        return when (scope) {
            InsightsIgnoreScope.Element -> !slideId.isNullOrBlank() && !nodeId.isNullOrBlank()
            InsightsIgnoreScope.Slide -> !slideId.isNullOrBlank()
            InsightsIgnoreScope.Deck -> true
        }
    }

    /**
     * Returns a normalized copy with trimmed identifiers and blank optional fields cleared to `null`,
     * and scope-irrelevant identifiers (`slideId` for [InsightsIgnoreScope.Deck], `nodeId` for
     * [InsightsIgnoreScope.Slide] / [InsightsIgnoreScope.Deck]) cleared for canonical representation.
     */
    fun normalized(): InsightsIgnoreEntry {
        val cleanRule = rule.trim()
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        val cleanSlideId = when (scope) {
            InsightsIgnoreScope.Element, InsightsIgnoreScope.Slide ->
                slideId?.trim()?.takeIf { it.isNotEmpty() }
            InsightsIgnoreScope.Deck -> null
        }
        val cleanNodeId = when (scope) {
            InsightsIgnoreScope.Element -> nodeId?.trim()?.takeIf { it.isNotEmpty() }
            InsightsIgnoreScope.Slide, InsightsIgnoreScope.Deck -> null
        }
        return InsightsIgnoreEntry(
            rule = cleanRule,
            scope = scope,
            slideId = cleanSlideId,
            nodeId = cleanNodeId,
            note = cleanNote,
        )
    }

    /** Canonical semantic key ignoring [note] so duplicate/identical suppressions coalesce cleanly. */
    internal fun identityKey(): InsightsIgnoreKey = InsightsIgnoreKey(
        rule = rule,
        scope = scope,
        slideId = slideId,
        nodeId = nodeId,
    )
}

internal data class InsightsIgnoreKey(
    val rule: String,
    val scope: InsightsIgnoreScope,
    val slideId: String?,
    val nodeId: String?,
)

/**
 * Root document serialized to `<deckId>.insights-ignores.json` adjacent to `<deckId>.deck.json`.
 */
@OptIn(ExperimentalSerializationApi::class)
@Immutable
@Serializable
data class InsightsIgnoreDocument(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_INSIGHTS_IGNORE_FORMAT_VERSION,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val ignores: List<InsightsIgnoreEntry> = emptyList(),
) {
    /**
     * Matches `(rule, slideId, nodeId)` against [ignores] following scope precedence
     * (`element` -> `slide` -> `deck`), returning the winning [InsightsIgnoreEntry] or `null`.
     */
    fun findMatchingIgnore(
        rule: String,
        slideId: String?,
        nodeId: String?,
    ): InsightsIgnoreEntry? = InsightsIgnoreMatcher.findMatch(ignores, rule, slideId, nodeId)

    /** Returns `true` when any entry in [ignores] suppresses `(rule, slideId, nodeId)`. */
    fun isIgnored(
        rule: String,
        slideId: String?,
        nodeId: String?,
    ): Boolean = findMatchingIgnore(rule, slideId, nodeId) != null

    /**
     * Returns a canonically normalized and deterministically ordered copy of this document:
     * invalid entries for their scope are dropped, duplicate semantic keys coalesce (keeping the
     * latest entry), and entries are sorted by `(rule, scope, slideId, nodeId, note)`.
     */
    fun canonicalized(): InsightsIgnoreDocument = InsightsIgnoreDocument(
        format = format,
        ignores = InsightsIgnoreMatcher.canonicalizeEntries(ignores),
    )

    companion object {
        val Empty: InsightsIgnoreDocument = InsightsIgnoreDocument()
    }
}

/**
 * Pure matching, precedence, and canonical-ordering logic for [InsightsIgnoreEntry] lists.
 */
object InsightsIgnoreMatcher {

    private val ENTRY_COMPARATOR: Comparator<InsightsIgnoreEntry> =
        compareBy<InsightsIgnoreEntry> { it.rule }
            .thenBy { it.scope.ordinal }
            .thenBy { it.slideId.orEmpty() }
            .thenBy { it.nodeId.orEmpty() }
            .thenBy { it.note.orEmpty() }

    /**
     * Returns the highest-precedence matching [InsightsIgnoreEntry] for `(rule, slideId, nodeId)`
     * across [entries] (`Element` > `Slide` > `Deck`), or `null` if none match.
     */
    fun findMatch(
        entries: List<InsightsIgnoreEntry>,
        rule: String,
        slideId: String?,
        nodeId: String?,
    ): InsightsIgnoreEntry? {
        if (entries.isEmpty() || rule.isBlank()) return null

        var elementMatch: InsightsIgnoreEntry? = null
        var slideMatch: InsightsIgnoreEntry? = null
        var deckMatch: InsightsIgnoreEntry? = null

        for (raw in entries) {
            val entry = raw.normalized()
            if (!entry.matches(rule, slideId, nodeId)) continue
            when (entry.scope) {
                InsightsIgnoreScope.Element -> {
                    elementMatch = pickEarlier(elementMatch, entry)
                }
                InsightsIgnoreScope.Slide -> {
                    slideMatch = pickEarlier(slideMatch, entry)
                }
                InsightsIgnoreScope.Deck -> {
                    deckMatch = pickEarlier(deckMatch, entry)
                }
            }
        }
        return elementMatch ?: slideMatch ?: deckMatch
    }

    /** Returns `true` when `(rule, slideId, nodeId)` is suppressed by any entry in [entries]. */
    fun isIgnored(
        entries: List<InsightsIgnoreEntry>,
        rule: String,
        slideId: String?,
        nodeId: String?,
    ): Boolean = findMatch(entries, rule, slideId, nodeId) != null

    /**
     * Normalizes, deduplicates by semantic identity (later entries update earlier notes), and sorts
     * [entries] into deterministic canonical order.
     */
    fun canonicalizeEntries(entries: List<InsightsIgnoreEntry>): List<InsightsIgnoreEntry> {
        if (entries.isEmpty()) return emptyList()
        val deduped = LinkedHashMap<InsightsIgnoreKey, InsightsIgnoreEntry>(entries.size)
        for (raw in entries) {
            val normalized = raw.normalized()
            if (!normalized.isApplicable()) continue
            deduped[normalized.identityKey()] = normalized
        }
        return deduped.values.sortedWith(ENTRY_COMPARATOR)
    }

    private fun pickEarlier(
        current: InsightsIgnoreEntry?,
        candidate: InsightsIgnoreEntry,
    ): InsightsIgnoreEntry =
        if (current == null || ENTRY_COMPARATOR.compare(candidate, current) < 0) candidate else current
}
