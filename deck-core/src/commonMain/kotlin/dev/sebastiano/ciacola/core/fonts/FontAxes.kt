package dev.sebastiano.ciacola.core.fonts

import androidx.compose.runtime.Immutable

/**
 * Helpers for static OpenType variable font axis coordinates declared as `axes` on `.deck.json`
 * typography roles, text nodes, and inline text runs.
 *
 * Coordinates resolve per tag: theme typography role, then text node, then text run. A later
 * level replaces an earlier level's value for the same tag and keeps every other tag.
 */
object FontAxes {

    /**
     * `true` iff [tag] is a well-formed OpenType axis tag: exactly four printable ASCII characters
     * (`0x20..0x7E`), not starting with a space, with spaces only as trailing padding.
     */
    fun isValidTag(tag: String): Boolean {
        if (tag.length != 4) return false
        if (tag[0] == ' ') return false
        var seenSpace = false
        for (ch in tag) {
            if (ch.code !in 0x20..0x7E) return false
            if (ch == ' ') {
                seenSpace = true
            } else if (seenSpace) {
                return false
            }
        }
        return true
    }

    /** Merges [override] over [base] per tag. */
    fun merge(base: Map<String, Double>, override: Map<String, Double>): Map<String, Double> = when {
        override.isEmpty() -> base
        base.isEmpty() -> override
        else -> base + override
    }

    /**
     * Resolves [requested] coordinates against the `fvar` axes a face declares.
     *
     * Invalid tags and non-finite values are dropped, tags the face does not declare are reported
     * in [AxisResolution.unsupported], and values outside `[min, max]` are clamped and reported in
     * [AxisResolution.clamped]. The applied coordinates are sorted by tag so equal requests always
     * produce equal results.
     */
    fun resolve(requested: Map<String, Double>, available: List<VariationAxisRange>): AxisResolution {
        if (requested.isEmpty()) return AxisResolution.Empty
        val byTag = available.associateBy { it.tag }
        val applied = LinkedHashMap<String, Float>()
        val unsupported = LinkedHashSet<String>()
        val invalid = LinkedHashSet<String>()
        val clamped = mutableListOf<ClampedAxis>()
        for ((tag, value) in requested.entries.sortedBy { it.key }) {
            if (!isValidTag(tag) || !value.isFinite()) {
                invalid += tag
                continue
            }
            val axis = byTag[tag]
            if (axis == null) {
                unsupported += tag
                continue
            }
            val lo = minOf(axis.minValue, axis.maxValue).toDouble()
            val hi = maxOf(axis.minValue, axis.maxValue).toDouble()
            val coerced = value.coerceIn(lo, hi)
            if (coerced != value) {
                clamped += ClampedAxis(tag, value, coerced, lo, hi)
            }
            applied[tag] = coerced.toFloat()
        }
        return AxisResolution(
            applied = applied,
            unsupported = unsupported,
            invalid = invalid,
            clamped = clamped,
        )
    }

    /**
     * Human-readable label for [axis] in editing UIs. Registered OpenType axes use their
     * conventional English names (the `fvar` spec recommends this over the font's own string);
     * other axes use the font's `name` table string, then a known name, then the raw tag.
     */
    fun displayName(axis: VariationAxisRange): String =
        REGISTERED_AXIS_NAMES[axis.tag]
            ?: axis.name?.takeIf { it.isNotBlank() }
            ?: KNOWN_AXIS_NAMES[axis.tag]
            ?: axis.tag.trimEnd()

    /** Axes an editing UI should offer: everything the font does not flag as hidden, in `fvar` order. */
    fun editableAxes(axes: List<VariationAxisRange>): List<VariationAxisRange> = axes.filterNot { it.isHidden }

    /** Names for the registered axis tags in the OpenType design-variation axis registry. */
    private val REGISTERED_AXIS_NAMES: Map<String, String> = mapOf(
        "ital" to "Italic",
        "opsz" to "Optical size",
        "slnt" to "Slant",
        "wdth" to "Width",
        "wght" to "Weight",
    )

    /** Fallbacks for common foundry axes, used only when the font's `name` table has no string. */
    private val KNOWN_AXIS_NAMES: Map<String, String> = mapOf(
        "GRAD" to "Grade",
    )

    /** Stable textual key for [coordinates], used in font identities and cache keys. */
    fun cacheKey(coordinates: Map<String, Float>): String =
        coordinates.entries.sortedBy { it.key }.joinToString(",") { (tag, value) -> "$tag=$value" }
}

/**
 * Looks up the `fvar` axes of a deck font family, for editing UIs that only show controls for the
 * axes a face actually has.
 */
fun interface FontAxisCatalog {
    /** Axes of [familyName]'s face for [italic], or an empty list for static or unknown fonts. */
    fun axesFor(familyName: String?, italic: Boolean): List<VariationAxisRange>

    companion object {
        val Empty: FontAxisCatalog = FontAxisCatalog { _, _ -> emptyList() }
    }
}

/** A requested axis value that fell outside the face's `fvar` range and was clamped. */
@Immutable
data class ClampedAxis(
    val tag: String,
    val requested: Double,
    val applied: Double,
    val min: Double,
    val max: Double,
)

/** Result of resolving requested axis coordinates against a face's `fvar` axes. */
@Immutable
data class AxisResolution(
    /** Coordinates to apply, sorted by tag, already clamped to each axis range. */
    val applied: Map<String, Float>,
    /** Well-formed tags that the face does not declare in `fvar`. They are ignored. */
    val unsupported: Set<String>,
    /** Malformed tags or non-finite values. They are ignored. */
    val invalid: Set<String>,
    /** Values clamped into their axis range. */
    val clamped: List<ClampedAxis>,
) {
    companion object {
        val Empty: AxisResolution = AxisResolution(emptyMap(), emptySet(), emptySet(), emptyList())
    }
}
