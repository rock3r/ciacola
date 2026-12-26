package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DeckFontFiles
import dev.sebastiano.ciacola.document.DeckDocument

/**
 * Counts the times that Studio put back font files that the open deck already names. The document can stay
 * the same then, so the font resolver of a composition also looks at this count.
 */
object DocumentFontFilesRevision {
    var current: Int by mutableIntStateOf(0)
        private set

    /** Makes the compositions load the deck's fonts again. Call it on the UI thread. */
    fun filesChanged() {
        current++
    }
}

/**
 * Which families of [document] need font files, by the rules of the renderer: see [createDocumentFontResolver]
 * for the places that a file loads from. It can read the font files, so call it off the UI thread. The resolver
 * is the shared one, so this is quick when the stage already draws the deck.
 */
fun documentFontFiles(document: DeckDocument, fontsDir: String?): DeckFontFiles {
    val fonts = document.fonts.filter { it.family.isNotBlank() }
    val resolver = createDocumentFontResolver(document, fontsDir) ?: return DeckFontFiles.Complete
    val loader = ClasspathFontResourceLoader(fallbackDirectories = documentFontDirectories(document.id, fontsDir))

    /** [face] with the weights that it draws, or `null` when its file does not load. */
    fun loading(face: DeckFontDeclaration): DeckFontFiles.LoadingFace? {
        val src = face.src?.takeIf { face.isBundled && loader.exists(it) } ?: return null
        val drawn = resolver.families[face.family]?.faces.orEmpty().filter { it.src == src && it.italic == face.italic }
        // A table that Studio cannot parse is not always a broken font, so the renderer decides.
        if (drawn.any { it.inspection?.parseError != null && resolver.renderingTypeface(it) == null }) return null
        val declared = if (face.variable || face.weight != null) face else face.copy(weight = drawn.firstOrNull()?.weight)
        return DeckFontFiles.LoadingFace(declared, drawn.mapTo(mutableSetOf()) { it.weight })
    }

    val names = DeckFontFamilyChoices.declaredFamilies(fonts)
    val incomplete = LinkedHashMap<String, List<DeckFontFiles.LoadingFace>>()
    for ((family, faces) in fonts.groupBy { DeckFontFamilyChoices.declaredName(it.family, names) ?: it.family }) {
        // A family with files draws from them, also when the deck declares it as a system font too.
        val withFiles = faces.filter { it.isBundled }
        val loaded = withFiles.mapNotNull(::loading)
        if (withFiles.isEmpty() || loaded.size < withFiles.size) incomplete[family] = loaded
    }
    return DeckFontFiles(incomplete)
}
