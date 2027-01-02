package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontAxisLint
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.document.render.documentFontDirectories
import java.nio.file.Path

/** The font checks that need the deck's files: missing font files, font axes, then characters that no font has. */
internal fun deckFontIssues(document: DeckDocument, deckDir: Path?, assetsDir: Path? = null): List<DocumentIssue> =
    missingFontFileIssues(document, deckDir, assetsDir) + fontAxisIssues(document, lintFontsDir(deckDir, assetsDir)) +
        missingLetterIssues(document, lintFontsDir(deckDir, assetsDir))

/**
 * A warning for each declared face whose `src` the renderer cannot find: not bundled with the app,
 * and not in the deck's assets folder or the deck folder. Text in that family falls back to the default
 * family. Skipped for a deck that is not a file on disk.
 */
internal fun missingFontFileIssues(document: DeckDocument, deckDir: Path?, assetsDir: Path? = null): List<DocumentIssue> {
    if (deckDir == null) return emptyList()
    val dir = deckDir.toAbsolutePath().normalize()
    val loader = ClasspathFontResourceLoader(fallbackDirectories = documentFontDirectories(document.id, (assetsDir ?: dir).toString()))
    return document.fonts.mapNotNull { face ->
        val src = face.src?.takeIf { face.isBundled && it.isNotBlank() } ?: return@mapNotNull null
        if (loader.exists(src)) return@mapNotNull null
        DocumentIssue(
            severity = IssueSeverity.LintWarning,
            code = "FONT_FILE_NOT_FOUND",
            address = "<root>/fonts/${face.family}",
            message = "Font file '$src' for '${face.family}' was not found in ${assetsDir ?: dir.resolve("${document.id}.assets")} " +
                "or $dir. Text in this family uses the default font.",
        )
    }
}

/**
 * Checks static `axes`, and the axis effects builds play, against the `fvar` axes of the faces they
 * resolve to, using the same shared font resolver the renderer uses for [fontsDir].
 */
internal fun fontAxisIssues(document: DeckDocument, fontsDir: Path?): List<DocumentIssue> {
    val declaresAxes = DeckFontAxisLint.declaresAxes(document)
    val usesAxisEffects = DeckFontAxisLint.usesAxisEffects(document)
    if (!declaresAxes && !usesAxisEffects) return emptyList()
    val resolver = createDocumentFontResolver(document, fontsDir?.toAbsolutePath()?.toString())
    return buildList {
        if (declaresAxes) addAll(DeckFontAxisLint.validate(document, resolver))
        // Axis effects on static fonts still play, so this is only a gentle warning.
        if (usesAxisEffects) addAll(DeckFontAxisLint.validateAxisEffects(document, resolver))
    }
}
