package dev.sebastiano.ciacola.document

/** The names that `DeckTypography.roleStyle` knows, which ignores their letter case. */
private val BUILT_IN_TEXT_STYLES = setOf(
    "hero", "title", "heading", "headline", "subtitle", "subheading", "body", "bodyemphasis", "callout", "eyebrow",
    "code", "codeemphasis", "codecompact", "stamp", "cardtitle", "cardbody", "caption", "label",
)

/** Whether every theme has the text style [name], also a theme that sets nothing for it. */
internal fun isBuiltInTextStyle(name: String): Boolean = name.lowercase() in BUILT_IN_TEXT_STYLES

/**
 * What this theme typography sets for a text with [style], or `null`. The letter case of a built-in
 * style does not matter, as in `DeckTypography.roleStyle`. The name of a theme's own style is exact.
 */
fun Map<String, TextStyleOverride>.forStyle(style: String?): TextStyleOverride? {
    if (style == null) return null
    return this[styleKey(style)]
}

/**
 * The name under which this theme typography holds [style], in the letter case of the deck file, or
 * [style] when it holds none. An edit must write this name: a second spelling of a built-in style would
 * hide the values of the first one.
 */
fun Map<String, TextStyleOverride>.styleKey(style: String): String =
    if (style in this) style else keys.firstOrNull { namesStyle(it, style) } ?: style

/** This theme typography with nothing set for [style], in any spelling that [forStyle] finds. */
fun Map<String, TextStyleOverride>.withoutStyle(style: String): Map<String, TextStyleOverride> = filterKeys { !namesStyle(it, style) }

private fun namesStyle(key: String, style: String): Boolean =
    key == style || (isBuiltInTextStyle(style) && key.equals(style, ignoreCase = true))
