@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.core.fonts.DrawnFontWeights
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FormatState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * What the floating text toolbar formats while text is edited on the stage: the open in-place
 * session. [DocumentStageInPlaceTextEditor] provides it, so the toolbar runs the same actions as the
 * editor's own keys, on the same session and its undo history.
 */
internal interface InPlaceFormatTarget {
    /** The selection in the edited text. A collapsed selection is the caret. */
    val selection: TextRange

    /** Changes with every edit, format, undo, redo and pending style of the session, so the toolbar follows it. */
    val revision: Int

    /** Toggles [toggle] on the selection, or sets the style of the next typed text at the caret (`⌘B`, `⌘I`, `⌘U`). */
    fun toggle(toggle: TextFormatToggle)

    /** Applies [format] to the selection, or to the whole text when nothing is selected. One undo step. */
    fun apply(format: TextFormat)

    /** Turns the deck mark [style] on or off over the selection ([StageTextMarks]). One undo step. */
    fun toggleMark(style: String)

    /** Whether a deck mark of [style] covers the selection ([StageTextMarks]). */
    fun markOn(style: String): Boolean

    /** The pending style for [toggle] at the caret, or `null` when typing there keeps the text's style. */
    fun pendingAt(toggle: TextFormatToggle): Boolean?

    /** The pending colour, size or font of [kind] at a collapsed caret, or `null`. */
    fun pendingValue(kind: Class<out TextFormat>): TextFormat?

    /** The text block and the selection (the caret when collapsed), in the overlay's pixels. */
    fun bounds(): Pair<Rect, Rect?>?

    /** Gives the keyboard back to the edited text. */
    fun focusText()

    /** Whether the edited text holds the keyboard now. */
    val hasTextFocus: Boolean

    /** Steps back through the session's own history (`⌘Z`), as the text's own key does. */
    fun undo()

    /** Steps forward through the session's own history (`⇧⌘Z`). */
    fun redo()

    /** Keeps the current selection for the toolbar: the text field drops it when it loses focus. */
    fun holdSelection()
}

/**
 * The state of the floating text toolbar on one stage overlay (#162): what it formats, which of
 * its pickers is open, and whether it holds the keyboard.
 *
 * While the toolbar or one of its pickers holds the keyboard, the in-place editor keeps its session
 * open ([keepsSession]): moving to the toolbar is not leaving the text.
 */
@Stable
internal class StageTextToolbarState(val controller: DocumentElementInspectorController) {
    /** The open in-place session, or `null` when no text is edited. */
    var editor: InPlaceFormatTarget? by mutableStateOf(null)

    /** The picker whose popup is open, or `null`. */
    var openPicker: TextToolbarPicker? by mutableStateOf(null)

    /** Whether the toolbar holds the keyboard ([StudioActions.FocusTextToolbar]). */
    var hasFocus: Boolean by mutableStateOf(false)
        internal set

    /**
     * The text element that an edit was refused for because the deck is read-only, or `null`. The
     * stage shows a short notice there ([StageReadOnlyNotice]) until the selection changes.
     */
    var readOnlyNoticeFor: String? by mutableStateOf(null)

    /** Whether the toolbar is on screen now. */
    var isShown: Boolean by mutableStateOf(false)
        internal set

    /** Set while the keyboard moves into the toolbar, before the toolbar has it. */
    internal var focusing: Boolean = false

    /** Set while the toolbar gives the keyboard back, so its own blur does not end the session. */
    internal var handingBack: Boolean = false

    /** Where the toolbar takes the keyboard. */
    val focusRequester: FocusRequester = FocusRequester()

    /** Gives the keyboard back to the stage when the toolbar formats a selected element (no editor). */
    internal var restoreStageFocus: (() -> Unit)? = null

    /** Whether a blur of the in-place editor must keep its session: the keyboard went to the toolbar. */
    fun keepsSession(): Boolean = focusing || hasFocus || openPicker != null

    /** Moves the keyboard to the toolbar. Returns `false` when it is not shown. */
    fun focusToolbar(): Boolean {
        if (!isShown) return false
        focusing = true
        editor?.holdSelection()
        val moved = runCatching { focusRequester.requestFocus() }.isSuccess
        if (!moved) focusing = false
        return moved
    }

    /** Gives the keyboard back to the text being edited, or to the stage. */
    fun handBack() {
        handingBack = true
        try {
            val target = editor
            if (target != null) target.focusText() else restoreStageFocus?.invoke()
        } finally {
            handingBack = false
        }
    }

    /** `⌘Z` while the toolbar has the keyboard: the session's history while editing, else the document's. */
    fun undo() {
        val target = editor
        if (target != null) target.undo() else controller.performUndo()
    }

    /** `⇧⌘Z` while the toolbar has the keyboard: the session's history while editing, else the document's. */
    fun redo() {
        val target = editor
        if (target != null) target.redo() else controller.performRedo()
    }

    /** Toggles [toggle]: on the editor's selection, or on the whole selected text element. One undo step. */
    fun toggle(toggle: TextFormatToggle) {
        val target = editor
        if (target != null) target.toggle(toggle) else StageTextFormatOps.toggleBlock(controller, toggle)
    }

    /** Applies [format]: on the editor's selection (or its whole text), or on the whole selected element. One undo step. */
    fun apply(format: TextFormat) {
        val target = editor
        if (target != null) target.apply(format) else StageTextFormatOps.applyToBlock(controller, format)
    }

    /** Toggles the deck mark [style]: over the editor's selection, or over the whole selected element. One undo step. */
    fun toggleMark(style: String) {
        val target = editor
        if (target != null) target.toggleMark(style) else StageTextMarks.toggleBlock(controller, style)
    }

    /** Whether a deck mark of [style] covers the editor's selection, or any of the selected element's text. */
    fun markOn(style: String): Boolean {
        editor?.let { return it.markOn(style) }
        val id = StageTextFormatOps.blockTargetId(controller) ?: return false
        return StageTextMarks.isOn(controller, id, style, 0, 0)
    }
}

/** The pickers of the floating text toolbar, in toolbar order. */
internal enum class TextToolbarPicker { Style, Font, Size, Color, Marks, Overflow }

/**
 * The toolbars on screen, one per element controller, so a host's keymap bindings (Studio's Story
 * window binds its stage keys itself) can move the keyboard into the toolbar. A snapshot map, so a
 * binding that reads it updates when a toolbar comes or goes.
 */
internal object StageTextToolbars {
    private val toolbars = mutableStateMapOf<DocumentElementInspectorController, StageTextToolbarState>()

    fun register(state: StageTextToolbarState) {
        toolbars[state.controller] = state
    }

    fun unregister(state: StageTextToolbarState) {
        if (toolbars[state.controller] === state) toolbars.remove(state.controller)
    }

    fun of(controller: DocumentElementInspectorController): StageTextToolbarState? = toolbars[controller]
}

/** The text toolbar actions a host binds: moving the keyboard into the toolbar, and formatting a selected element. */
object StageTextToolbarKeys {
    /** Whether the floating text toolbar of [controller] is on screen, so `⌥F10` can move the keyboard there. */
    fun canFocusToolbar(controller: DocumentElementInspectorController): Boolean = StageTextToolbars.of(controller)?.isShown == true

    /** Moves the keyboard to the floating text toolbar of [controller]. */
    fun focusToolbar(controller: DocumentElementInspectorController): Boolean = StageTextToolbars.of(controller)?.focusToolbar() == true

    /** Whether Enter on the selection would only explain that the read-only deck cannot be edited. */
    fun canExplainReadOnly(controller: DocumentElementInspectorController): Boolean =
        controller.chromeIsReadOnly() && StageTextToolbars.of(controller) != null &&
            DocumentElementInspectorKeys.inlineEditableSelectionId(controller, evenReadOnly = true) != null

    /** Shows the read-only notice on the selected text element, where Enter would have edited it. */
    fun explainReadOnly(controller: DocumentElementInspectorController): Boolean {
        val id = DocumentElementInspectorKeys.inlineEditableSelectionId(controller, evenReadOnly = true) ?: return false
        val toolbar = StageTextToolbars.of(controller) ?: return false
        toolbar.readOnlyNoticeFor = id
        return true
    }

    /** Whether `⌘B`, `⌘I` and `⌘U` format the whole text of the selected element now (it is not being edited). */
    fun canFormatSelection(controller: DocumentElementInspectorController): Boolean = StageTextFormatOps.blockTargetId(controller) != null

    /** The keymap actions of the on/off formats that have a key, with the format each one toggles. */
    val toggleActions: List<Pair<JewelAction, TextFormatToggle>> = listOf(
        StudioActions.ToggleBold to TextFormatToggle.Bold,
        StudioActions.ToggleItalic to TextFormatToggle.Italic,
        StudioActions.ToggleTextUnderline to TextFormatToggle.Underline,
    )

    /** Toggles [toggle] on the whole text of the selected element. One undo step. */
    fun toggleOnSelection(controller: DocumentElementInspectorController, toggle: TextFormatToggle): Boolean =
        StageTextFormatOps.toggleBlock(controller, toggle)
}

/**
 * Format edits on a selected text element that is not being edited: each one formats its whole
 * text, writes the active build step (or every step with "All builds"), and is one undo step.
 */
internal object StageTextFormatOps {

    /** The one selected text element on this build step that the toolbar formats whole, or `null`. */
    fun blockTargetId(controller: DocumentElementInspectorController): String? {
        // The toolbar reads this in composition: no build timing and no sync state, so a Timeline bar drag
        // does not recompose it.
        if (controller.chromeIsReadOnly() || controller.inlineEditingNodeId != null) return null
        val id = controller.selectedNodeIds.singleOrNull() ?: return null
        val slide = controller.chromeSlide() ?: return null
        val base = DocumentThemeResolver.findNode(slide.nodes, id) ?: return null
        if (!DocumentElementArrangeOps.isPresentOnBeat(slide, id, controller.activeBeat)) return null
        return id.takeIf { JsonMergePatch.resolveNodeAtBeat(base, controller.activeBeat).text != null }
    }

    /**
     * Toggles [toggle] on the whole text: off when all of it has it, else on. When [toggle] can change
     * nothing on this build step, no step changes, also with "All builds".
     */
    fun toggleBlock(controller: DocumentElementInspectorController, toggle: TextFormatToggle): Boolean =
        formatBlock(controller, toggle.label) { payload, role ->
            val length = payload.value.plainText.length
            RichTextFormatEdits.toggled(payload, 0, length, toggle, role).takeIf { RichTextFormatEdits.canToggle(payload, 0, length, toggle, role) }
        }

    /** Applies [format] to the whole text. */
    fun applyToBlock(controller: DocumentElementInspectorController, format: TextFormat): Boolean =
        formatBlock(controller, format.label) { _, _ -> format }

    private fun formatBlock(
        controller: DocumentElementInspectorController,
        label: String,
        formatFor: (TextPayload, TextRoleBase) -> TextFormat?,
    ): Boolean {
        val nodeId = blockTargetId(controller) ?: return false
        val slideId = controller.activeSlide()?.id ?: return false
        val beat = controller.activeBeat
        val allBuilds = controller.editAllBuilds && beat > 0
        return controller.applyMutation(label, useActiveGesture = false) { doc ->
            formatBlockIn(doc, slideId, nodeId, beat, allBuilds, controller.stageThemeName(), controller.drawnFontWeights, controller.fontAxisCatalog, formatFor)
                .let { growFrameToFitText(it, slideId, nodeId, beat, allBuilds, controller.textHeightMeasurer, before = doc) }
        }
    }

    /**
     * Formats the whole text of [nodeId] at [beat], or on every build step with [allBuilds]. The
     * format is decided once, from the text at [beat], so a toggle does the same on every step.
     * Returns [doc] itself when [formatFor] gives `null`.
     */
    fun formatBlockIn(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        allBuilds: Boolean,
        themeName: String?,
        fonts: DrawnFontWeights,
        axisCatalog: FontAxisCatalog,
        formatFor: (TextPayload, TextRoleBase) -> TextFormat?,
    ): DeckDocument {
        val roles = documentTextRoles(doc, themeName, fonts, axisCatalog)
        val payload = RichTextFormatEdits.resolvedPayload(doc, slideId, nodeId, beat) ?: return doc
        val format = formatFor(payload, roles(payload)) ?: return doc
        val withFont = withBuiltInFontOf(doc, format)
        // The axes of a font that the deck gets with this edit decide about the weight too.
        val newRoles = if (withFont === doc) roles else documentTextRoles(withFont, themeName, fonts, axisCatalog)
        return if (allBuilds) {
            RichTextFormatEdits.formatBlockOnAllBeats(withFont, slideId, nodeId, format, newRoles)
        } else {
            // A whole-block edit, also on empty text: the block keeps the format for text typed later.
            RichTextFormatEdits.formatBlockAt(withFont, slideId, nodeId, beat, format, newRoles(payload), newRoles)
        }
    }
}

/** The undo label of a toggle. */
internal val TextFormatToggle.label: String
    get() = when (this) {
        TextFormatToggle.Bold -> "Bold"
        TextFormatToggle.Italic -> "Italic"
        TextFormatToggle.Underline -> "Underline"
        TextFormatToggle.Strike -> "Strikethrough"
    }

/** The undo label of a format. */
internal val TextFormat.label: String
    get() = when (this) {
        is TextFormat.Bold -> TextFormatToggle.Bold.label
        is TextFormat.Italic -> TextFormatToggle.Italic.label
        is TextFormat.Underline -> TextFormatToggle.Underline.label
        is TextFormat.Strike -> TextFormatToggle.Strike.label
        is TextFormat.Color -> "Text color"
        is TextFormat.Size -> "Text size"
        is TextFormat.Font -> "Font"
        is TextFormat.Style -> "Text style"
    }

/**
 * What the toolbar shows for the text it formats: the state of each on/off format, and every
 * distinct colour, size and font over the range (more than one value is a mixed selection).
 * [ownSizes] and [ownFonts] are what the text sets itself, `null` where it has its style's. That is also so
 * for words that set the style's value because the rest of the text has its own.
 * [boldBlocked] says why Bold can change nothing there, or is `null` when it can.
 */
internal data class TextToolbarValues(
    val bold: FormatState,
    val italic: FormatState,
    val underline: FormatState,
    val strike: FormatState,
    val style: String?,
    val colors: List<String?>,
    val sizes: List<Double>,
    val fonts: List<String?>,
    val ownSizes: List<Double?>,
    val ownFonts: List<String?>,
    val boldBlocked: String?,
) {
    fun stateOf(toggle: TextFormatToggle): FormatState = when (toggle) {
        TextFormatToggle.Bold -> bold
        TextFormatToggle.Italic -> italic
        TextFormatToggle.Underline -> underline
        TextFormatToggle.Strike -> strike
    }

    companion object {
        /**
         * The values over `[start, end)` of [payload]. An empty range is the caret: every format shows
         * what typing there gets ([pendingAt] and [pendingValue] first, then the character before the
         * caret, or the first one at the start).
         */
        fun of(
            payload: TextPayload,
            start: Int,
            end: Int,
            role: TextRoleBase,
            blockSize: Double,
            blockFont: String?,
            blockColor: String?,
            pendingAt: (TextFormatToggle) -> Boolean? = { null },
            pendingValue: (Class<out TextFormat>) -> TextFormat? = { null },
        ): TextToolbarValues {
            val length = payload.value.plainText.length
            // What typing at a caret inherits: the character before it, or the first one at the start.
            val (from, to) = when {
                start != end || length == 0 -> start to end
                start > 0 -> start - 1 to start
                else -> 0 to 1
            }
            fun <T> values(kind: Class<out TextFormat>, pendingOf: (TextFormat) -> T, pick: (TextRun) -> T): List<T> {
                val pendingFormat = if (start == end) pendingValue(kind) else null
                return if (pendingFormat != null) listOf(pendingOf(pendingFormat)) else RichTextFormatEdits.valuesOver(payload, from, to, pick)
            }
            // At the caret, the font and italic chosen there decide what the text typed there can be.
            val typed = if (start == end) {
                RichTextFormatEdits.typedAt(payload, start, pendingValue(TextFormat.Font::class.java) as TextFormat.Font?, pendingAt(TextFormatToggle.Italic), role)
            } else {
                null
            }
            val canBold = if (typed != null) {
                RichTextFormatEdits.canToggle(typed, 0, 0, TextFormatToggle.Bold, role)
            } else {
                RichTextFormatEdits.canToggle(payload, start, end, TextFormatToggle.Bold, role)
            }
            fun state(toggle: TextFormatToggle): FormatState {
                if (typed != null) {
                    val pendingOn = if (toggle == TextFormatToggle.Bold && !canBold) null else pendingAt(toggle)
                    val on = pendingOn ?: RichTextFormatEdits.isApplied(typed, 0, 0, toggle, role)
                    return if (on) FormatState.On else FormatState.Off
                }
                return RichTextFormatEdits.stateOf(payload, start, end, toggle, role)
            }
            // What a run sets itself, and what it shows. A run that has the style's value inside a block with its own shows the style.
            fun size(run: Double?): Pair<Double?, Double> = when {
                run == null -> payload.size to blockSize
                payload.size != null && run == role.styleSize -> null to run
                else -> run to run
            }
            fun font(run: String?): Pair<String?, String?> = when {
                run == null -> payload.font to blockFont
                payload.font != null && run == role.styleFont -> null to run
                else -> run to run
            }
            fun color(run: String?): String? = when {
                run == null -> blockColor
                payload.color != null && run == role.styleColor -> run.takeIf { it != DEFAULT_TEXT_COLOR }
                else -> run
            }
            val sizes = values(TextFormat.Size::class.java, { size(RichTextFormatEdits.runSize(payload, it as TextFormat.Size, role)) }) { size(it.size) }
            val runFonts = values(TextFormat.Font::class.java, { font(RichTextFormatEdits.runFont(payload, it as TextFormat.Font, role)) }) { font(it.font) }
            val bold = state(TextFormatToggle.Bold)
            val italic = state(TextFormatToggle.Italic)
            val fonts = runFonts.map { it.second }.distinct()
            return TextToolbarValues(
                bold = bold,
                italic = italic,
                underline = state(TextFormatToggle.Underline),
                strike = state(TextFormatToggle.Strike),
                style = payload.style,
                colors = values(TextFormat.Color::class.java, { color(RichTextFormatEdits.runColor(payload, it as TextFormat.Color, role)) }) { color(it.color) },
                sizes = sizes.map { it.second }.distinct(),
                fonts = fonts,
                ownSizes = sizes.map { it.first }.distinct(),
                ownFonts = runFonts.map { it.first }.distinct(),
                boldBlocked = if (canBold) null else boldBlockedText(bold, italic, fonts.singleOrNull()),
            )
        }

        /** Why Bold can change nothing, for text that is [bold] and [italic] now. [font] is its font, `null` for several. */
        private fun boldBlockedText(bold: FormatState, italic: FormatState, font: String?): String {
            val weight = if (italic == FormatState.On) "bold italic" else "bold"
            return when (bold) {
                FormatState.On -> if (font != null) "$font is always bold" else "These fonts are always bold"
                FormatState.Off -> if (font != null) "$font has no $weight" else "These fonts have no $weight"
                FormatState.Mixed -> "These fonts have only one weight"
            }
        }
    }
}

/** What the toolbar shows for [payload] over `[start, end)`, with the size, font and colour its role resolves to. */
internal fun toolbarValuesFor(
    doc: DeckDocument,
    payload: TextPayload,
    start: Int,
    end: Int,
    pendingAt: (TextFormatToggle) -> Boolean? = { null },
    themeName: String? = null,
    fonts: DrawnFontWeights = DrawnFontWeights.AsRequested,
    axisCatalog: FontAxisCatalog = FontAxisCatalog.Empty,
    pendingValue: (Class<out TextFormat>) -> TextFormat? = { null },
): TextToolbarValues {
    val theme = resolveDeckTheme(doc, themeName)
    val overrides = DocumentThemeResolver.resolveThemeSpec(doc, themeName).typography
    val metrics = resolveTextMetrics(payload, theme, overrides)
    val role = resolveTextRoleBase(payload, theme, overrides, fonts, doc.fonts, axisCatalog)
    return TextToolbarValues.of(payload, start, end, role, metrics.size, metrics.font, metrics.color, pendingAt, pendingValue)
}

/**
 * Where the toolbar goes, in the overlay's pixels. It never covers the text: above the text block,
 * else below it. When the block leaves no room on either side (it fills the stage), the toolbar
 * goes above the selection, else below it, else at the top. It always stays inside the stage, with
 * [marginPx] to spare, and starts at the block's left edge.
 */
internal fun textToolbarOffset(block: Rect, selection: Rect?, toolbar: IntSize, stage: IntSize, gapPx: Int, marginPx: Int): IntOffset {
    val w = toolbar.width
    val h = toolbar.height
    val maxX = (stage.width - w - marginPx).coerceAtLeast(marginPx)
    val x = block.left.toInt().coerceIn(marginPx, maxX)
    fun above(r: Rect): Int? = (r.top.toInt() - gapPx - h).takeIf { it >= marginPx }
    fun below(r: Rect): Int? = (r.bottom.toInt() + gapPx).takeIf { it + h <= stage.height - marginPx }
    val y = above(block) ?: below(block) ?: selection?.let { above(it) ?: below(it) } ?: marginPx
    return IntOffset(x, y)
}

/**
 * The stage's text toolbar keys while no text is edited: `⌥F10` / `Alt+F10` moves the keyboard into
 * the floating toolbar, and `⌘B`, `⌘I` and `⌘U` format the whole text of the one selected text
 * element. The in-place editor binds the same keys for its own session.
 */
internal fun Modifier.stageTextToolbarBindings(controller: DocumentElementInspectorController, enabled: Boolean): Modifier {
    val formats = enabled && StageTextToolbarKeys.canFormatSelection(controller)
    var bindings = shortcut(
        StudioActions.FocusTextToolbar,
        enabled = enabled && StageTextToolbarKeys.canFocusToolbar(controller),
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    ) { StageTextToolbarKeys.focusToolbar(controller) }
    for ((action, toggle) in StageTextToolbarKeys.toggleActions) {
        bindings = bindings.shortcut(action, enabled = formats, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
            StageTextToolbarKeys.toggleOnSelection(controller, toggle)
        }
    }
    return bindings
}
