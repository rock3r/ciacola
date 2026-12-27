package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DefaultDeckFonts
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One character attribute that a format edit sets or clears (#162). */
sealed interface TextFormat {
    data class Bold(val on: Boolean) : TextFormat
    data class Italic(val on: Boolean) : TextFormat
    data class Underline(val on: Boolean) : TextFormat
    data class Strike(val on: Boolean) : TextFormat

    /** A colour (a theme token or a hex value). `null` is the text style's colour, see [RichTextFormatEdits.applyToRange]. */
    data class Color(val value: String?) : TextFormat

    /** A size in document units. `null` is the text style's size, as for [Color]. */
    data class Size(val value: Double?) : TextFormat

    /** A font family name. `null` is the text style's font, as for [Color]. */
    data class Font(val value: String?) : TextFormat

    /**
     * A predefined text style of the deck theme (a typography role such as `title`). A style
     * belongs to the whole block, so it always applies to the whole text. `null` is the default style.
     */
    data class Style(val value: String?) : TextFormat
}

/** Whether a range of characters has an on/off format: none of them, all of them, or some. */
enum class FormatState { Off, On, Mixed }

/** The on/off formats, which a shortcut or a toolbar button toggles. */
enum class TextFormatToggle {
    Bold,
    Italic,
    Underline,
    Strike,
    ;

    fun format(on: Boolean): TextFormat = when (this) {
        Bold -> TextFormat.Bold(on)
        Italic -> TextFormat.Italic(on)
        Underline -> TextFormat.Underline(on)
        Strike -> TextFormat.Strike(on)
    }
}

/**
 * What a text block inherits from its theme role before its own fields apply. The weight, the slant and
 * the font decide whether text is bold or italic. [font] is `null` when the theme sets none. [axisWeight]
 * is the role's own `wght` font axis coordinate, which the text is drawn at instead of [weight] in a
 * font that has the axis. [fonts] says what weight each font really draws.
 *
 * [styleFont], [styleSize] and [styleColor] are the values that a run needs to look like the role when the
 * block sets its own. Each is `null` when no such value is known.
 *
 * [fontAxes] says which axes a font has. A new font then keeps the weight that the text shows. Without it,
 * a new font changes only the font.
 */
data class TextRoleBase(
    val weight: Int = RichTextFormatEdits.REGULAR_WEIGHT,
    val italic: Boolean = false,
    val axisWeight: Double? = null,
    val font: String? = null,
    val fonts: DrawnFontWeights = DrawnFontWeights.AsRequested,
    val styleFont: String? = null,
    val styleSize: Double? = null,
    val styleColor: String? = null,
    val fontAxes: DeckFontAxes? = null,
)

/**
 * Pure format edits on a text payload: bold, italic, underline, strike, colour, size and font,
 * on a range of characters or on the whole block.
 *
 * A range edit splits the runs at the range edges, sets the attribute on the runs inside, and
 * normalises: a run value equal to the block's value is dropped (it inherits), equal neighbours
 * merge, and a single run with no attributes turns back into plain text. A whole-block edit sets the
 * payload field and removes the same attribute from the runs. Underline and strike have no payload
 * field, so a whole-block underline or strike sets every run.
 *
 * The weight that text is drawn at comes from the closest level that sets one: the run, then the
 * block, then the role. At one level a `wght` font axis coordinate wins over a weight. So bold reads
 * both, and it writes a weight and removes the `wght` of the level that it edits. The font has the last
 * word ([TextRoleBase.fonts]): text is bold when it is drawn bold. Words whose font has no other weight
 * to go to keep what they have, and do not count next to words that can change.
 *
 * Format edits never change the plain text, so marks and manual fragment delays keep their offsets.
 */
object RichTextFormatEdits {

    const val REGULAR_WEIGHT: Int = 400
    const val BOLD_WEIGHT: Int = 700

    /** A weight at or above this reads as bold, as in common font naming (SemiBold and heavier). */
    const val BOLD_THRESHOLD: Int = 600

    /**
     * Whether every character in `[start, end)` has [toggle]. An empty range asks about the
     * character before [start] (the style that typing there continues), or the first character. An
     * empty text answers for the text typed next, which takes the style of the text deleted there.
     */
    fun isApplied(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase = TextRoleBase()): Boolean =
        decidingRuns(payload, start, end, toggle, role).all { runHas(payload, it, toggle, role) }

    /**
     * Whether [toggle] can change any character in `[start, end)`. Bold cannot when every font there draws
     * the same side of [BOLD_THRESHOLD] at any weight. An empty range asks as [isApplied] does.
     */
    fun canToggle(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase = TextRoleBase()): Boolean =
        toggle != TextFormatToggle.Bold || runsOver(payload, start, end).any { canChangeBold(payload, it, role) }

    /**
     * [payload] with only the character typed next at [caret]: what Bold at a caret acts on. [font] and
     * [italic] are the ones chosen for that character, and `null` keeps those of the text there. Both
     * decide which weights it can be drawn at. [role] is what the block inherits, for the font of the style.
     */
    fun typedAt(payload: TextPayload, caret: Int, font: TextFormat.Font?, italic: Boolean?, role: TextRoleBase = TextRoleBase()): TextPayload {
        val there = runsOver(payload, caret, caret).first()
        val inFont = if (font != null) withFont(payload, there, font, role) else there
        val typed = inFont.copy(text = "x", italic = italic ?: there.italic)
        return payload.copy(value = RichTextValue.Runs(listOf(typed)))
    }

    /** The runs that say whether `[start, end)` has [toggle]: the ones it can change, or all when it can change none. */
    private fun decidingRuns(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase): List<TextRun> {
        val runs = runsOver(payload, start, end)
        if (toggle != TextFormatToggle.Bold) return runs
        return runs.filter { canChangeBold(payload, it, role) }.ifEmpty { runs }
    }

    /** The runs over `[start, end)`. An empty range gives the run that typing there continues, also in an empty text. */
    private fun runsOver(payload: TextPayload, start: Int, end: Int): List<TextRun> {
        val runs = runsOf(payload.value)
        val length = runs.sumOf { it.text.length }
        if (length == 0) return listOf(runs.firstOrNull() ?: TextRun(text = ""))
        val first = minOf(start, end).coerceIn(0, length)
        val last = maxOf(start, end).coerceIn(0, length)
        val from = if (first == last) (first - 1).coerceAtLeast(0) else first
        val to = if (first == last) from + 1 else last
        var offset = 0
        return runs.filter { run ->
            val runStart = offset
            offset += run.text.length
            run.text.isNotEmpty() && offset > from && runStart < to
        }
    }

    /**
     * Whether the characters in `[start, end)` have [toggle]: [FormatState.On] when all of them do,
     * [FormatState.Mixed] when only some do. An empty range answers as [isApplied] does.
     */
    fun stateOf(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase = TextRoleBase()): FormatState {
        if (isApplied(payload, start, end, toggle, role)) return FormatState.On
        if (start == end) return FormatState.Off
        val any = decidingRuns(payload, start, end, toggle, role).any { runHas(payload, it, toggle, role) }
        return if (any) FormatState.Mixed else FormatState.Off
    }

    /**
     * The distinct values that [pick] reads from the runs over `[start, end)`, in text order. A run
     * that does not set the value gives what [pick] reads from a run with no attributes, so pass a
     * lambda that falls back to the block's own value. An empty range reads the whole text. An empty
     * text gives the value of the text typed next, which takes the style of the text deleted there.
     */
    fun <T> valuesOver(payload: TextPayload, start: Int, end: Int, pick: (TextRun) -> T): List<T> {
        val runs = runsOf(payload.value)
        val length = runs.sumOf { it.text.length }
        val from = minOf(start, end).coerceIn(0, length)
        val to = maxOf(start, end).coerceIn(0, length)
        val (a, b) = if (from == to) 0 to length else from to to
        val out = LinkedHashSet<T>()
        var offset = 0
        for (run in runs) {
            val runStart = offset
            offset += run.text.length
            if (run.text.isEmpty() || offset <= a || runStart >= b) continue
            out += pick(run)
        }
        if (out.isEmpty()) out += pick(runs.firstOrNull() ?: TextRun(text = ""))
        return out.toList()
    }

    /** The format that toggles [toggle] on `[start, end)`: off when every character already has it. */
    fun toggled(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase = TextRoleBase()): TextFormat =
        toggle.format(on = !isApplied(payload, start, end, toggle, role))

    /**
     * Applies [format] to the characters in `[start, end)`. A range that covers the whole text is a
     * whole-block edit ([applyToBlock]), and so is a [TextFormat.Style] on any range. An empty range
     * changes nothing.
     *
     * A colour, size or font of `null` asks for the one of the text style. When the block sets its own, a run
     * without a value takes the block's, so the run gets the style's value ([TextRoleBase.styleFont] and the
     * others) as its own. When the block sets none, the run gets none and follows the style.
     */
    fun applyToRange(payload: TextPayload, start: Int, end: Int, format: TextFormat, role: TextRoleBase = TextRoleBase()): TextPayload {
        if (format is TextFormat.Style) return applyToBlock(payload, format, role)
        val length = payload.value.plainText.length
        val from = minOf(start, end).coerceIn(0, length)
        val to = maxOf(start, end).coerceIn(0, length)
        if (from == to) return payload
        if (from == 0 && to == length) return applyToBlock(payload, format, role)
        return payload.copy(value = formatRuns(payload, from, to, format, role))
    }

    /**
     * Applies [format] to the whole block: the payload field changes and the runs drop the same attribute.
     * A font also changes the weight and the axes, see [TextFontChange].
     */
    fun applyToBlock(payload: TextPayload, format: TextFormat, role: TextRoleBase = TextRoleBase()): TextPayload {
        // A new style changes what the runs inherit, so the runs are kept as they are.
        if (format is TextFormat.Style) return payload.copy(style = format.value)
        if (format is TextFormat.Font) return TextFontChange.changed(payload, format.value, clearWords = true, role)
        val length = payload.value.plainText.length
        if (format is TextFormat.Bold && !canToggle(payload, 0, length, TextFormatToggle.Bold, role)) return payload
        val updated = when (format) {
            is TextFormat.Bold -> {
                // The block's weight reaches every word, so it is only for a block where every word can change.
                val whole = (runsOf(payload.value) + TextRun(text = "")).all { canChangeBold(payload, it, role) }
                if (whole) {
                    payload.copy(
                        weight = ownBoldWeight(format.on, role) { blockWeight(payload.withoutWeight(), it) },
                        axes = payload.axes - FontAxes.WEIGHT,
                        value = stripRuns(payload.value) { it.withoutWeight() },
                    )
                } else {
                    payload.copy(value = stripRuns(payload.value) { set(payload, it, format, role) })
                }
            }
            is TextFormat.Italic ->
                payload.copy(italic = format.on.takeIf { it != role.italic }, value = stripRuns(payload.value) { it.copy(italic = null) })
            is TextFormat.Underline, is TextFormat.Strike ->
                if (length == 0) payload else payload.copy(value = formatRuns(payload, 0, length, format, role))
            is TextFormat.Color -> payload.copy(color = format.value, value = stripRuns(payload.value) { it.copy(color = null) })
            is TextFormat.Size -> payload.copy(size = format.value, value = stripRuns(payload.value) { it.copy(size = null) })
            is TextFormat.Font, is TextFormat.Style -> payload
        }
        // The block value changed, so run values that now equal it inherit again.
        return updated.copy(value = normalize(updated, runsOf(updated.value), role))
    }

    /**
     * Applies [format] on `[start, end)` (or the whole block, see [applyToRange]) to the text node
     * [nodeId] at [beat]. Beat 0 edits the node itself; a later beat writes the change into that build
     * step's `change`. Returns [document] itself when nothing changes.
     *
     * When the style's font is one of [DefaultDeckFonts] and [format] makes a run name it, the deck also
     * gets its declaration, as when an author picks a built-in font. Without one the name draws nothing.
     *
     * A font for the whole text also reaches the later build steps that use the old one, as [formatBlockAt] says.
     */
    fun formatTextNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        start: Int,
        end: Int,
        format: TextFormat,
        role: TextRoleBase = TextRoleBase(),
        roleAt: (TextPayload) -> TextRoleBase = { role },
    ): DeckDocument {
        if (format is TextFormat.Font) {
            val length = resolvedPayload(document, slideId, nodeId, beat)?.value?.plainText?.length ?: return document
            if (isWhole(start, end, length)) return withFont(document, slideId, nodeId, beat, format, roleAt)
        }
        val edited = patchTextNode(document, slideId, nodeId, beat) { applyToRange(it, start, end, format, role) }
        val styleFont = role.styleFont
        if (format != TextFormat.Font(null) || styleFont == null) return edited
        val text = resolvedPayload(edited, slideId, nodeId, beat) ?: return edited
        return if (runsOf(text.value).any { it.font == styleFont }) declareDefaultFont(edited, styleFont) else edited
    }

    /** [document] with the faces of [family], when it is one of [DefaultDeckFonts] that a deck with fonts does not declare. */
    private fun declareDefaultFont(document: DeckDocument, family: String): DeckDocument {
        if (family != DefaultDeckFonts.SANS_NAME && family != DefaultDeckFonts.MONO_NAME) return document
        // In a deck that declares no fonts, no font name has an effect and none is checked.
        if (document.fonts.isEmpty()) return document
        val added = DeckFontFamilyChoices.declarationsFor(family, FontFamilySource.BuiltIn, document.fonts)
        return if (added.isEmpty()) document else document.copy(fonts = document.fonts + added)
    }

    /**
     * Applies [format] to the whole block of [nodeId] at [beat] ([applyToBlock]), also when its text is
     * empty: the block fields keep the format for text typed later. Returns [document] itself when
     * nothing changes.
     *
     * A font also reaches the later build steps that use the old one. [roleAt] gives what the text inherits
     * on each of them, so it keeps its weight there too ([TextFontChange]).
     */
    fun formatBlockAt(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        format: TextFormat,
        role: TextRoleBase = TextRoleBase(),
        roleAt: (TextPayload) -> TextRoleBase = { role },
    ): DeckDocument = if (format is TextFormat.Font) {
        withFont(document, slideId, nodeId, beat, format, roleAt)
    } else {
        patchTextNode(document, slideId, nodeId, beat) { applyToBlock(it, format, role) }
    }

    /** Sets the font of the whole text [nodeId] at [beat], or on every build step when it is `null`: see [TextFontChange]. */
    private fun withFont(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int?,
        format: TextFormat.Font,
        roleAt: (TextPayload) -> TextRoleBase,
    ): DeckDocument = editTextNode(document, slideId, nodeId) { node, anchorBeats ->
        TextFontChange.setFont(node, format.value, beat, anchorBeats, clearWords = true, roleAt)
    }

    /** Whether the range from [start] to [end] covers all of a text with [length] characters. An empty text has no range. */
    private fun isWhole(start: Int, end: Int, length: Int): Boolean = length > 0 && minOf(start, end) <= 0 && maxOf(start, end) >= length

    /** Writes the text fields that [transform] changes on [nodeId] at [beat]. Returns [document] itself when nothing changes. */
    private fun patchTextNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        transform: (TextPayload) -> TextPayload,
    ): DeckDocument = editTextNode(document, slideId, nodeId) { node, anchorBeats ->
        val before = JsonMergePatch.resolveNodeAtBeat(node, beat).text ?: return@editTextNode node
        val patch = payloadPatch(before, transform(before)) ?: return@editTextNode node
        JsonMergePatch.applyEditAtBeat(node, beat, JsonObject(mapOf("text" to patch)), anchorBeats)
    }

    /** Runs [edit] on the text node [nodeId]. Returns [document] itself when nothing changes. */
    private fun editTextNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        edit: (node: NodeSpec, anchorBeats: Set<Int>) -> NodeSpec,
    ): DeckDocument {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return document
        val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
        var changed = false
        val nodes = slide.nodes.map { root ->
            rewrite(root) { node ->
                if (node.id != nodeId || node.text == null) return@rewrite node
                edit(node, anchorBeats).also { if (it != node) changed = true }
            }
        }
        if (!changed) return document
        val edited = document.copy(slides = document.slides.map { if (it.id == slideId) it.copy(nodes = nodes) else it })
        return EditedBuildLinks.follow(document, edited, slideId, nodeId)
    }

    /**
     * Applies one format edit to the text node [nodeId] on every build step, for an edit made with
     * "All builds". Each step gets the same operation (the same attribute on the same characters) on
     * its own formatting, so values that a build step sets for itself, such as a colour on another
     * word, stay on that step only. Steps run in order, so a step that inherits the text gets the
     * change from the step before it and writes nothing of its own. A step whose plain text is not
     * [text] is skipped, because the offsets would point at other characters there. A skipped step
     * keeps exactly the formatting it had: when an earlier step writes a field that it would inherit
     * (a whole-text bold sets `weight`, for example), the skipped step gets its old value back as its
     * own override. Every text field works this way: weight, italic, colour, size, font and the runs.
     *
     * A build step can change the text's style, so [roleAt] resolves what each step inherits from its
     * own payload there. Bold and italic then compare against that step's role, not the edited one's.
     */
    fun formatTextNodeOnAllBeats(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        text: String,
        start: Int,
        end: Int,
        format: TextFormat,
        roleAt: (TextPayload) -> TextRoleBase,
    ): DeckDocument {
        val beats = document.slides.firstOrNull { it.id == slideId }?.beats?.size ?: return document
        if (format is TextFormat.Font && isWhole(start, end, text.length)) {
            val everywhere = withFont(document, slideId, nodeId, beat = null, format, roleAt)
            val before = (0 until maxOf(beats, 1)).map { resolvedPayload(document, slideId, nodeId, it) }
            if (before.all { it == null || it.value.plainText == text }) return everywhere
            // Only the steps with this text get the font. The others keep what they showed.
            return before.foldIndexed(document) { beat, doc, was ->
                val wanted = if (was?.value?.plainText == text) resolvedPayload(everywhere, slideId, nodeId, beat) else was
                if (wanted == null) doc else patchTextNode(doc, slideId, nodeId, beat) { wanted }
            }
        }
        return (0 until maxOf(beats, 1)).fold(document) { doc, beat ->
            val payload = resolvedPayload(doc, slideId, nodeId, beat) ?: return@fold doc
            if (payload.value.plainText == text) {
                formatTextNode(doc, slideId, nodeId, beat, start, end, format, roleAt(payload))
            } else {
                // Skipped: pin what this step showed before the edit, so nothing it inherits changes it.
                val before = resolvedPayload(document, slideId, nodeId, beat) ?: return@fold doc
                patchTextNode(doc, slideId, nodeId, beat) { before }
            }
        }
    }

    /**
     * Applies [format] to the whole text of [nodeId] on every build step, for a block edit made with
     * "All builds" while the text is selected but not being edited. Steps run in order, so a step that
     * inherits the change from the step before writes nothing of its own. Each step formats its own
     * whole text, whatever its text is, and compares bold and italic with its own role ([roleAt]).
     */
    fun formatBlockOnAllBeats(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        format: TextFormat,
        roleAt: (TextPayload) -> TextRoleBase,
    ): DeckDocument {
        // Each step carries its own weight over from its old font, so the font cannot go step by step.
        if (format is TextFormat.Font) return withFont(document, slideId, nodeId, beat = null, format, roleAt)
        val beats = document.slides.firstOrNull { it.id == slideId }?.beats?.size ?: return document
        return (0 until maxOf(beats, 1)).fold(document) { doc, beat ->
            val payload = resolvedPayload(doc, slideId, nodeId, beat) ?: return@fold doc
            patchTextNode(doc, slideId, nodeId, beat) { applyToBlock(it, format, roleAt(payload)) }
        }
    }

    /** The text payload of [nodeId] as [beat] of [slideId] resolves it, or `null`. */
    fun resolvedPayload(document: DeckDocument, slideId: String, nodeId: String, beat: Int): TextPayload? {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
        fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == nodeId) it else find(it.children) }
        val node = find(slide.nodes) ?: return null
        return JsonMergePatch.resolveNodeAtBeat(node, beat).text
    }

    /** The `text` merge patch that turns [before] into [after], or `null` when they are equal. */
    internal fun payloadPatch(before: TextPayload, after: TextPayload): JsonObject? {
        val fields = LinkedHashMap<String, JsonElement>()
        if (before.value != after.value) fields["value"] = RichTextValueEdits.encodeJson(after.value)
        if (before.weight != after.weight) fields["weight"] = after.weight?.let(::JsonPrimitive) ?: JsonNull
        if (before.italic != after.italic) fields["italic"] = after.italic?.let(::JsonPrimitive) ?: JsonNull
        if (before.color != after.color) fields["color"] = after.color?.let(::JsonPrimitive) ?: JsonNull
        if (before.size != after.size) fields["size"] = after.size?.let(::JsonPrimitive) ?: JsonNull
        if (before.font != after.font) fields["font"] = after.font?.let(::JsonPrimitive) ?: JsonNull
        if (before.axes != after.axes) {
            val tags = (before.axes.keys + after.axes.keys).filter { before.axes[it] != after.axes[it] }
            fields["axes"] = JsonObject(tags.associateWith { tag -> after.axes[tag]?.let { JsonPrimitive(it) } ?: JsonNull })
        }
        if (before.style != after.style) fields["style"] = after.style?.let(::JsonPrimitive) ?: JsonNull
        return if (fields.isEmpty()) null else JsonObject(fields)
    }

    private fun formatRuns(payload: TextPayload, from: Int, to: Int, format: TextFormat, role: TextRoleBase): RichTextValue {
        val split = ArrayList<TextRun>()
        var offset = 0
        for (run in runsOf(payload.value)) {
            val runStart = offset
            val runEnd = offset + run.text.length
            offset = runEnd
            val cuts = listOf(runStart, from.coerceIn(runStart, runEnd), to.coerceIn(runStart, runEnd), runEnd).distinct()
            for (i in 0 until cuts.size - 1) {
                val piece = run.copy(text = run.text.substring(cuts[i] - runStart, cuts[i + 1] - runStart))
                split += if (cuts[i] >= from && cuts[i + 1] <= to) set(payload, piece, format, role) else piece
            }
        }
        return normalize(payload, split, role)
    }

    private fun set(payload: TextPayload, run: TextRun, format: TextFormat, role: TextRoleBase): TextRun = when (format) {
        is TextFormat.Bold -> if (canChangeBold(payload, run, role)) {
            run.withoutWeight().copy(weight = ownBoldWeight(format.on, role) { runWeight(payload, run.withoutWeight(), it) })
        } else {
            run
        }
        is TextFormat.Italic -> run.copy(italic = format.on)
        is TextFormat.Underline -> run.copy(underline = format.on)
        is TextFormat.Strike -> run.copy(strike = format.on)
        is TextFormat.Color -> run.copy(color = runColor(payload, format, role))
        is TextFormat.Size -> run.copy(size = runSize(payload, format, role))
        is TextFormat.Font -> withFont(payload, run, format, role)
        is TextFormat.Style -> run
    }

    /**
     * [run] in the font of [format]. An own `wght` that the new font does not have becomes the weight of the
     * run ([FontChange.carry]). A run without its own weight keeps the one that the block is drawn at.
     */
    private fun withFont(payload: TextPayload, run: TextRun, format: TextFormat.Font, role: TextRoleBase): TextRun {
        val font = runFont(payload, format, role)
        val italic = run.italic ?: blockItalic(payload, role)
        fun tags(own: String?) = role.fontAxes?.tags(own ?: payload.font ?: role.font, italic)
        val carried = FontChange.carry(run.weight, run.axes, from = tags(run.font), to = tags(font))
        return run.copy(font = font, weight = carried.weight, axes = carried.axes)
    }

    /** The font that [format] gives a run of [payload], see [applyToRange]. `null` when the run sets none. */
    fun runFont(payload: TextPayload, format: TextFormat.Font, role: TextRoleBase): String? =
        format.value ?: role.styleFont.takeIf { payload.font != null }

    /** The size that [format] gives a run of [payload], as [runFont]. */
    fun runSize(payload: TextPayload, format: TextFormat.Size, role: TextRoleBase): Double? =
        format.value ?: role.styleSize.takeIf { payload.size != null }

    /** The colour that [format] gives a run of [payload], as [runFont]. */
    fun runColor(payload: TextPayload, format: TextFormat.Color, role: TextRoleBase): String? =
        format.value ?: role.styleColor.takeIf { payload.color != null }

    /** Bold keeps an inherited weight that is already bold (or already not bold); otherwise it is 700 or 400. */
    private fun boldTarget(on: Boolean, inherited: Int): Int = when {
        on && inherited >= BOLD_THRESHOLD -> inherited
        on -> BOLD_WEIGHT
        inherited < BOLD_THRESHOLD -> inherited
        else -> REGULAR_WEIGHT
    }

    /**
     * The weight that a level sets to become bold or not, or `null` when it is so with what it inherits.
     * [inherited] gives that weight for a role. What is asked for must agree with what the font draws:
     * otherwise another font could later show the text differently.
     */
    private fun ownBoldWeight(on: Boolean, role: TextRoleBase, inherited: (TextRoleBase) -> Int): Int? {
        val drawn = inherited(role)
        val asked = inherited(role.copy(fonts = DrawnFontWeights.AsRequested))
        val target = boldTarget(on, drawn)
        return target.takeIf { it != drawn || (asked >= BOLD_THRESHOLD) != on }
    }

    /** Whether the font of [run] draws both a bold and a regular weight. */
    private fun canChangeBold(payload: TextPayload, run: TextRun, role: TextRoleBase): Boolean {
        fun isBoldAt(weight: Int) = runWeight(payload, run.withoutWeight().copy(weight = weight), role) >= BOLD_THRESHOLD
        return isBoldAt(BOLD_WEIGHT) && !isBoldAt(REGULAR_WEIGHT)
    }

    private fun TextPayload.withoutWeight() = copy(weight = null, axes = axes - FontAxes.WEIGHT)

    private fun TextRun.withoutWeight() = copy(weight = null, axes = axes - FontAxes.WEIGHT)

    private fun blockAxes(payload: TextPayload, role: TextRoleBase): Map<String, Double> =
        FontAxes.merge(role.axisWeight?.let { mapOf(FontAxes.WEIGHT to it) }.orEmpty(), payload.axes, payload.weight)

    /** The weight that the block is drawn at, in its own font. */
    private fun blockWeight(payload: TextPayload, role: TextRoleBase): Int =
        role.fonts.drawnWeight(payload.font ?: role.font, payload.weight ?: role.weight, blockAxes(payload, role), blockItalic(payload, role))

    /** The weight that [run] is drawn at. As when it is drawn, a run without a weight takes the one the block is drawn at. */
    private fun runWeight(payload: TextPayload, run: TextRun, role: TextRoleBase): Int = role.fonts.drawnWeight(
        run.font ?: payload.font ?: role.font,
        run.weight ?: blockWeight(payload, role),
        FontAxes.merge(blockAxes(payload, role), run.axes, run.weight),
        run.italic ?: blockItalic(payload, role),
    )

    private fun blockItalic(payload: TextPayload, role: TextRoleBase): Boolean = payload.italic ?: role.italic

    private fun runHas(payload: TextPayload, run: TextRun, toggle: TextFormatToggle, role: TextRoleBase): Boolean = when (toggle) {
        TextFormatToggle.Bold -> runWeight(payload, run, role) >= BOLD_THRESHOLD
        TextFormatToggle.Italic -> run.italic ?: blockItalic(payload, role)
        TextFormatToggle.Underline -> run.underline == true
        TextFormatToggle.Strike -> run.strike == true
    }

    /**
     * Drops run values that equal the block's (they inherit; the weight is the one that the run would be
     * drawn at without its own, which must also be the one asked for), drops empty runs, merges equal neighbours, and turns a single run with no attributes
     * back into plain text. A run that [cleans] refuses keeps all its values.
     */
    internal fun normalize(
        payload: TextPayload,
        runs: List<TextRun>,
        role: TextRoleBase,
        cleans: (TextRun) -> Boolean = { true },
    ): RichTextValue {
        val asked = blockWeight(payload, role.copy(fonts = DrawnFontWeights.AsRequested))
        val italic = blockItalic(payload, role)
        val cleaned = runs.map { run ->
            if (!cleans(run)) return@map run
            run.copy(
                weight = run.weight?.takeIf { it != asked || it != runWeight(payload, run.withoutWeight(), role) },
                italic = run.italic?.takeIf { it != italic },
                underline = run.underline?.takeIf { it },
                strike = run.strike?.takeIf { it },
                color = run.color?.takeIf { it != payload.color },
                size = run.size?.takeIf { it != payload.size },
                font = run.font?.takeIf { it != payload.font },
            )
        }
        val merged = ArrayList<TextRun>(cleaned.size)
        for (run in cleaned) {
            if (run.text.isEmpty()) continue
            val last = merged.lastOrNull()
            if (last != null && last.copy(text = "") == run.copy(text = "")) {
                merged[merged.lastIndex] = last.copy(text = last.text + run.text)
            } else {
                merged += run
            }
        }
        if (merged.isEmpty()) return RichTextValue.Plain("")
        val single = merged.singleOrNull()
        return if (single != null && single.copy(text = "") == TextRun(text = "")) RichTextValue.Plain(single.text) else RichTextValue.Runs(merged)
    }

    private fun stripRuns(value: RichTextValue, strip: (TextRun) -> TextRun): RichTextValue = when (value) {
        is RichTextValue.Plain -> value
        is RichTextValue.Runs -> RichTextValue.Runs(value.runs.map(strip))
    }

    internal fun runsOf(value: RichTextValue): List<TextRun> = when (value) {
        is RichTextValue.Plain -> listOf(TextRun(text = value.text))
        is RichTextValue.Runs -> value.runs
    }

    private fun rewrite(node: NodeSpec, transform: (NodeSpec) -> NodeSpec): NodeSpec =
        transform(node.withChildren(node.children.map { rewrite(it, transform) }))
}
