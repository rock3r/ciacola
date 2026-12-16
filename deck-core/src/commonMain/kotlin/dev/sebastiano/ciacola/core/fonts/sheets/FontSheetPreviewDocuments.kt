package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload

/**
 * The decks that the font sheets draw with the deck renderer: the current slide, or a sample slide,
 * in the open deck's theme with candidate fonts in the Display, Body and Code roles. They are never
 * saved.
 */
object FontSheetPreviewDocuments {
    const val SAMPLE_SLIDE_ID: String = "font-sheet-sample"
    const val SAMPLE_TITLE: String = "Clear ideas, well set"
    const val SAMPLE_BODY: String = "Body text carries the talk: it has to read well from the back of the room."
    const val SAMPLE_CODE: String = "val pairing = fonts.pair()"

    /**
     * [document] with only the slide [slideId] (the first slide when there is no such slide), and
     * each role in [roles] set to its font in the theme [themeName]. A role whose font the deck does
     * not declare and [faces] does not hold keeps the deck's font, so a font that is still loading
     * never breaks the render.
     */
    fun audition(
        document: DeckDocument,
        slideId: String?,
        roles: Map<FontRole, String>,
        faces: Map<String, List<DeckFontDeclaration>>,
        themeName: String?,
    ): DeckDocument {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: document.slides.firstOrNull()
        val base = document.copy(slides = listOfNotNull(slide))
        return withRoles(base, roles, faces, themeName)
    }

    /** [document]'s theme and fonts with one sample slide that shows a title, body text and code. */
    fun sample(
        document: DeckDocument,
        roles: Map<FontRole, String>,
        faces: Map<String, List<DeckFontDeclaration>>,
        themeName: String?,
    ): DeckDocument {
        val w = document.stage.width.toDouble()
        val h = document.stage.height.toDouble()
        val margin = w * 0.08
        fun text(id: String, value: String, style: String, y: Double, height: Double) = NodeSpec(
            id = id,
            frame = FrameSpec(x = margin, y = h * y, w = w - 2 * margin, h = h * height),
            text = TextPayload(value = RichTextValue.Plain(value), style = style),
        )
        val slide = SlideSpec(
            id = SAMPLE_SLIDE_ID,
            title = "Sample",
            beats = listOf(BeatSpec()),
            nodes = listOf(
                text("$SAMPLE_SLIDE_ID-title", SAMPLE_TITLE, "title", 0.14, 0.26),
                text("$SAMPLE_SLIDE_ID-body", SAMPLE_BODY, "body", 0.44, 0.24),
                text("$SAMPLE_SLIDE_ID-code", SAMPLE_CODE, "code", 0.74, 0.12),
            ),
        )
        return withRoles(document.copy(slides = listOf(slide)), roles, faces, themeName)
    }

    /** Whether every font in [roles] is declared by [document] or held in [faces]. */
    fun isReady(document: DeckDocument, roles: Map<FontRole, String>, faces: Map<String, List<DeckFontDeclaration>>): Boolean {
        val declared = DeckFontFamilyChoices.declaredFamilies(document.fonts)
        return roles.values.all { DeckFontFamilyChoices.isDeclared(it, declared) || faces.keys.any { key -> DeckFontFamilyChoices.sameFamily(key, it) } }
    }

    private fun withRoles(
        document: DeckDocument,
        roles: Map<FontRole, String>,
        faces: Map<String, List<DeckFontDeclaration>>,
        themeName: String?,
    ): DeckDocument {
        val declared = DeckFontFamilyChoices.declaredFamilies(document.fonts)
        val needed = faces.filterKeys { family ->
            !DeckFontFamilyChoices.isDeclared(family, declared) && roles.values.any { DeckFontFamilyChoices.sameFamily(it, family) }
        }
        val known = declared + needed.keys
        val usable = roles.mapNotNull { (role, family) ->
            val name = known.firstOrNull { DeckFontFamilyChoices.sameFamily(it, family) } ?: return@mapNotNull null
            role to name
        }.toMap()
        // A preview never fails: a deck without a theme to edit shows its own fonts.
        return runCatching { GoogleFontDeckEdit.apply(document, needed, usable, themeName) }.getOrDefault(document)
    }
}
