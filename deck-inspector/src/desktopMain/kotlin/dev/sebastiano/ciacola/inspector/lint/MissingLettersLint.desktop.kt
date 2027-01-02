package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.DefaultDeckFonts
import dev.sebastiano.ciacola.core.fonts.FontOrigin
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

internal const val NO_FONT_FOR_CHARACTERS = "NO_FONT_FOR_CHARACTERS"

/**
 * A warning for each element with characters that show as empty boxes: the font of its text does not have
 * them, and no font of this computer does ([isInstalled]). This differs between computers: a deck with
 * Korean text that is fine on one computer can show boxes on another one.
 *
 * It reports the first step that has such characters. A return slide shows the texts of its hub, so only
 * the hub is checked.
 */
internal fun missingLetterIssues(
    document: DeckDocument,
    fontsDir: Path?,
    isInstalled: (codePoint: Int) -> Boolean = InstalledLetters::has,
): List<DocumentIssue> {
    val themes: List<DeckThemeSpec?> = document.themes.values.toList().ifEmpty { listOf(null) }
    // Most decks have no characters to look for, and then no font is loaded.
    val fonts by lazy { DeckLetters(createDocumentFontResolver(document, fontsDir?.toAbsolutePath()?.toString())) }
    return document.slides.filterNot { it.skipped }.flatMap { slide ->
        DocumentThemeResolver.flattenNodes(slide.nodes).mapNotNull { node ->
            for ((beat, state) in letterStates(node, slide.beats.lastIndex)) {
                val missing = themes.flatMapTo(LinkedHashSet()) { theme ->
                    state.letters(theme).flatMap { part ->
                        part.text.codePoints().toArray().filter { mayBeMissing(it) && !isInstalled(it) && !fonts.has(part, it) }
                    }
                }
                if (missing.isNotEmpty()) return@mapNotNull issue(slide.id, node.id, beat, missing)
            }
            null
        }
    }
}

private fun issue(slideId: String, nodeId: String, beat: Int, missing: Set<Int>) = DocumentIssue(
    severity = IssueSeverity.LintWarning,
    code = NO_FONT_FOR_CHARACTERS,
    address = "$slideId/$nodeId",
    message = "Some characters of '$nodeId' (${scriptNames(missing)}) show as empty boxes, because this computer has no font " +
        "for them. Use a font that has them, and embed it in the deck.",
    nodeId = nodeId,
    beat = beat,
)

/**
 * The names of the scripts of [codePoints], such as `Hangul, Thai`. The characters themselves would be empty
 * boxes in the message too.
 */
private fun scriptNames(codePoints: Set<Int>): String = codePoints.map { codePoint ->
    when (val script = Character.UnicodeScript.of(codePoint)) {
        Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED, Character.UnicodeScript.UNKNOWN -> "symbols"
        else -> script.name.split('_').joinToString(" ") { it.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercaseChar) }
    }
}.distinct().joinToString(", ")

/** Latin letters are in every font, and characters that draw nothing cannot be missing. */
private fun mayBeMissing(codePoint: Int): Boolean = codePoint >= FIRST_AFTER_LATIN && when (Character.getType(codePoint).toByte()) {
    Character.CONTROL, Character.FORMAT, Character.SURROGATE,
    Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
    -> false
    else -> codePoint !in VARIATION_SELECTORS && codePoint !in MORE_VARIATION_SELECTORS
}

private const val FIRST_AFTER_LATIN = 0x370
private val VARIATION_SELECTORS = 0xFE00..0xFE0F
private val MORE_VARIATION_SELECTORS = 0xE0100..0xE01EF

/** Some text with the name of its font, if it has one. Without one it uses [default]. */
private class Letters(val text: String, val font: String?, val default: String = DefaultDeckFonts.SANS_NAME)

/** What this element writes on the slide, with the fonts of [theme]. */
private fun NodeSpec.letters(theme: DeckThemeSpec?): List<Letters> = buildList {
    val styles = theme?.typography.orEmpty()
    text?.let { text ->
        val font = text.font ?: styles.forStyle(text.style)?.font
        val default = if (text.style?.lowercase(Locale.ROOT) in MONO_STYLES) DefaultDeckFonts.MONO_NAME else DefaultDeckFonts.SANS_NAME
        when (val value = text.value) {
            is RichTextValue.Plain -> add(Letters(value.text, font, default))
            is RichTextValue.Runs -> value.runs.forEach { add(Letters(it.text, it.font ?: font, default)) }
        }
    }
    code?.let { code ->
        val compact = if (code.fit == "compact") styles.forStyle("codeCompact")?.font else null
        add(Letters(code.value, compact ?: styles.forStyle("code")?.font, DefaultDeckFonts.MONO_NAME))
    }
    val body = styles.forStyle("body")?.font
    table?.let { table -> table.rows.forEach { row -> row.forEach { add(Letters(it, body)) } } }
    chart?.let { chart -> (chart.categories + chart.series.map { it.name }).forEach { add(Letters(it, body)) } }
}

private val MONO_STYLES = setOf("code", "codeemphasis", "codecompact")
private val LETTER_KEYS = setOf("text", "code", "table", "chart")

/** [node] as it starts and after each step that changes its text, with the step. A change that does not decode has its own error. */
private fun letterStates(node: NodeSpec, lastBeat: Int): Sequence<Pair<Int, NodeSpec>> {
    val changes = node.builds.filter { build -> build is Build.Change && build.set.keys.any { it in LETTER_KEYS } }
        .map { it.beat }.filter { it in 0..lastBeat.coerceAtLeast(0) }.distinct().sorted()
    return sequenceOf(0 to node) + changes.asSequence().mapNotNull { beat ->
        runCatching { JsonMergePatch.resolveNodeAtBeat(node, beat) }.getOrNull()?.let { beat to it }
    }
}

/** Finds characters in the fonts of a deck ([resolver]) and in the fonts that come with Ciacola. */
private class DeckLetters(private val resolver: DeckFontResolver?) {
    fun has(part: Letters, codePoint: Int): Boolean {
        val family = part.font?.let { resolver?.resolveFamily(it) }
        if (family != null) {
            if (resolver?.resolveFaceForCodePoint(family.familyName, codePoint) != null) return true
            if (resolver?.resolveFaceForCodePoint(family.resolvedFamilyName, codePoint) != null) return true
            // A font that is not there is drawn in another one.
            if (family.origin == FontOrigin.Bundled) return false
        }
        return defaultFonts.resolveFaceForCodePoint(part.default, codePoint) != null
    }

    private companion object {
        val defaultFonts by lazy {
            DeckFontResolver((BundledFontCatalog.Inter + BundledFontCatalog.JetBrainsMono).filter { it.weight == 400 && !it.italic })
        }
    }
}

/** The characters that some font of this computer has. Skia reads the list of fonts once, so the answers can be kept. */
private object InstalledLetters {
    private val known = ConcurrentHashMap<Int, Boolean>()

    fun has(codePoint: Int): Boolean = known.computeIfAbsent(codePoint) {
        FontMgr.default.matchFamilyStyleCharacter(null, FontStyle.NORMAL, null, codePoint)?.use { font ->
            // macOS answers with a font that only has boxes when no other font has the character.
            font.getUTF32Glyph(codePoint).toInt() != 0 && !font.familyName.contains("LastResort")
        } ?: false
    }
}
