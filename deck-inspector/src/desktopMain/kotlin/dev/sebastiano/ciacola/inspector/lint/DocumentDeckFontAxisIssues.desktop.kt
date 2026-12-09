package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontAxisLint
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import java.nio.file.Path

/**
 * Checks static `axes`, and the axis effects builds play, against the `fvar` axes of the faces they
 * resolve to, using the same shared font resolver the renderer uses for [deckDir].
 */
internal fun fontAxisIssues(document: DeckDocument, deckDir: Path?): List<DocumentIssue> {
    val declaresAxes = DeckFontAxisLint.declaresAxes(document)
    val usesAxisEffects = DeckFontAxisLint.usesAxisEffects(document)
    if (!declaresAxes && !usesAxisEffects) return emptyList()
    val resolver = createDocumentFontResolver(document, deckDir?.toAbsolutePath()?.toString())
    return buildList {
        if (declaresAxes) addAll(DeckFontAxisLint.validate(document, resolver))
        // Axis effects on static fonts still play, so this is only a gentle warning.
        if (usesAxisEffects) addAll(DeckFontAxisLint.validateAxisEffects(document, resolver))
    }
}
