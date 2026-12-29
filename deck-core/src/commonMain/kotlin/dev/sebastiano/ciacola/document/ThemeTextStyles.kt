package dev.sebastiano.ciacola.document

/** The names that `DeckTypography.roleStyle` knows, which ignores their letter case. */
private val BUILT_IN_TEXT_STYLES = setOf(
    "hero", "title", "heading", "headline", "subtitle", "subheading", "body", "bodyemphasis", "callout", "eyebrow",
    "code", "codeemphasis", "codecompact", "stamp", "cardtitle", "cardbody", "caption", "label",
)

/**
 * What this theme typography sets for a text with [style], or `null`. The letter case of a built-in
 * style does not matter, as in `DeckTypography.roleStyle`. The name of a theme's own style is exact.
 */
fun Map<String, TextStyleOverride>.forStyle(style: String?): TextStyleOverride? {
    if (style == null) return null
    this[style]?.let { return it }
    if (style.lowercase() !in BUILT_IN_TEXT_STYLES) return null
    return entries.firstOrNull { it.key.equals(style, ignoreCase = true) }?.value
}
