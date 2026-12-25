package dev.bnorm.storyboard.easel

// A camelCase name or a slide number ("s01") after the dot marks a raw key: "node.js" and "build.gradle" are titles.
private val RAW_SPECIMEN_KEY_REGEX = Regex("^[a-z][a-z0-9_-]*\\.([a-z][A-Za-z0-9_]*[A-Z][A-Za-z0-9_]*|s[0-9]+)$")

/**
 * The title [rawTitle] of the slide at [slideIndex] (from 0) as the Overview and the Presenter View show
 * it, or `null` when nothing is left to show. It drops a "Slide N · " or "Slide N:" prefix with the
 * slide's own number, which is shown next to the title anyway, and turns a raw `prefix.camelCase` key
 * into words.
 */
fun displaySlideTitle(rawTitle: String?, slideIndex: Int): String? {
    val trimmed = rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val oneBased = slideIndex + 1
    // The number must end there: "Slide 10" and "Slide 1.5" on slide 1 are titles, not prefixes.
    val prefixRegex = Regex("^Slide\\s+0?$oneBased(?![\\p{L}\\p{N}]|[.,]\\p{N})\\s*(?:[·:\\-–—]+\\s*)?", RegexOption.IGNORE_CASE)
    val stripped = trimmed.replace(prefixRegex, "").trim()
    if (stripped.isEmpty()) return null
    val key = RAW_SPECIMEN_KEY_REGEX.matchEntire(stripped) ?: return stripped
    return key.groupValues[1]
        .replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .replace(Regex("([A-Za-z])([0-9])"), "$1 $2")
        .replace('_', ' ')
        .trim()
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}
