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
    const val SAMPLE_BODY: String = "Body text has to read well from the back of the room."
    const val SAMPLE_CODE: String = "val pairing = fonts.pair()"

    // The sample's body and code sizes as a share of the stage height, and their line height.
    private const val SAMPLE_BODY_SIZE = 0.085
    private const val SAMPLE_CODE_SIZE = 0.08
    private const val SAMPLE_LINE_HEIGHT = 1.3

    /**
     * The slide [slideId] of [document] (the first slide when there is no such slide), with each role
     * in [roles] set to its font in the theme [themeName]. When that slide does not show text in all
     * three roles, the audition is the [sample] slide instead, so the author always sees Display, Body
     * and Code text. A role whose font the deck does not declare and [faces] does not hold keeps the
     * deck's font, so a font that is still loading never breaks the render. Returns `null` when the
     * fonts cannot be set in that theme, so the sheet never shows a preview in the wrong fonts.
     */
    fun audition(
        document: DeckDocument,
        slideId: String?,
        roles: Map<FontRole, String>,
        faces: Map<String, List<DeckFontDeclaration>>,
        themeName: String?,
    ): DeckDocument? {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: document.slides.firstOrNull()
        if (slide == null || !showsAllRoles(slide)) return sample(document, roles, faces, themeName)
        return withRoles(document.copy(slides = listOf(slide)), roles, faces, themeName)
    }

    /**
     * Whether [slide] shows text in the Display, Body and Code roles: a text node in a style of each
     * role that does not set its own font, or a code node for Code.
     */
    fun showsAllRoles(slide: SlideSpec): Boolean {
        val shown = mutableSetOf<FontRole>()
        fun visit(node: NodeSpec) {
            val text = node.text
            if (text != null && text.font == null) {
                GoogleFontDeckEdit.ROLE_STYLES.entries.firstOrNull { text.style in it.value }?.let { shown += it.key }
            }
            if (node.code != null) shown += FontRole.Code
            listOfNotNull(node.stack, node.row, node.column).forEach { container -> container.children.forEach(::visit) }
        }
        slide.nodes.forEach(::visit)
        return shown.containsAll(FontRole.entries)
    }

    /**
     * [document]'s theme and fonts with one sample slide that shows a title, body text and code. The
     * body and code lines are set larger than a slide's usual text, so that small thumbnails still
     * show the shapes of their fonts. Returns `null` when the fonts cannot be set in the theme
     * [themeName], which must exist in [document].
     */
    fun sample(
        document: DeckDocument,
        roles: Map<FontRole, String>,
        faces: Map<String, List<DeckFontDeclaration>>,
        themeName: String?,
    ): DeckDocument? {
        val w = document.stage.width.toDouble()
        val h = document.stage.height.toDouble()
        val margin = w * 0.08
        fun text(id: String, value: String, style: String, y: Double, height: Double, size: Double? = null) = NodeSpec(
            id = id,
            frame = FrameSpec(x = margin, y = h * y, w = w - 2 * margin, h = h * height),
            text = TextPayload(value = RichTextValue.Plain(value), style = style, size = size, lineHeight = size?.times(SAMPLE_LINE_HEIGHT)),
        )
        val slide = SlideSpec(
            id = SAMPLE_SLIDE_ID,
            title = "Sample",
            beats = listOf(BeatSpec()),
            nodes = listOf(
                text("$SAMPLE_SLIDE_ID-title", SAMPLE_TITLE, "title", 0.14, 0.26),
                text("$SAMPLE_SLIDE_ID-body", SAMPLE_BODY, "body", 0.42, 0.28, size = h * SAMPLE_BODY_SIZE),
                text("$SAMPLE_SLIDE_ID-code", SAMPLE_CODE, "code", 0.74, 0.14, size = h * SAMPLE_CODE_SIZE),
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
    ): DeckDocument? {
        val declared = DeckFontFamilyChoices.declaredFamilies(document.fonts)
        // [faces] holds a declared family only when its own files do not load, so its faces replace the declaration.
        val needed = faces.filterKeys { family -> roles.values.any { DeckFontFamilyChoices.sameFamily(it, family) } }
        val known = needed.keys.toList() + declared
        val usable = roles.mapNotNull { (role, family) ->
            val name = DeckFontFamilyChoices.declaredName(family, known) ?: return@mapNotNull null
            role to name
        }.toMap()
        // A deck the fonts cannot be set in gets no preview, never a preview in its old fonts.
        return try {
            GoogleFontDeckEdit.apply(document, needed, usable, themeName)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
