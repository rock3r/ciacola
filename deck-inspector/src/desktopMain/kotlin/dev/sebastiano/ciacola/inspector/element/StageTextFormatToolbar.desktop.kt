@file:OptIn(ExperimentalJewelApi::class, ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.document.FormatState
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorPickerButton
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.icon.PathIconKey
import org.jetbrains.jewel.ui.theme.popupContainerStyle

/** Text sizes the Size picker offers, in document units, besides the style's own size. */
internal val TEXT_TOOLBAR_SIZES: List<Double> = listOf(12.0, 16.0, 20.0, 24.0, 28.0, 32.0, 40.0, 48.0, 56.0, 64.0, 72.0, 80.0, 96.0, 120.0, 144.0, 180.0)

/**
 * The toolbar's controls in focus order: one Tab stop, the arrow keys move between them. [width] is
 * the control's width in dp; [More] holds the pickers that do not fit on a narrow stage.
 */
internal enum class TextToolbarItem(val width: Float, val picker: TextToolbarPicker? = null, val toggle: TextFormatToggle? = null) {
    More(24f, picker = TextToolbarPicker.Overflow),
    Style(116f, picker = TextToolbarPicker.Style),
    Font(128f, picker = TextToolbarPicker.Font),
    Size(76f, picker = TextToolbarPicker.Size),
    Bold(24f, toggle = TextFormatToggle.Bold),
    Italic(24f, toggle = TextFormatToggle.Italic),
    Underline(24f, toggle = TextFormatToggle.Underline),
    Strike(24f, toggle = TextFormatToggle.Strike),
    Color(44f, picker = TextToolbarPicker.Color),
    Marks(44f, picker = TextToolbarPicker.Marks),
}

/** The pickers that move into the More menu when the stage is narrow, in the order they move. */
internal val TEXT_TOOLBAR_OVERFLOW_ORDER: List<TextToolbarItem> = listOf(TextToolbarItem.Style, TextToolbarItem.Font, TextToolbarItem.Size)

private const val TOOLBAR_GAP_DP = 4f
private const val TOOLBAR_CHROME_DP = 10f // Padding on both sides, plus the border.

/** The toolbar's width in dp with [items] in it. */
internal fun textToolbarWidth(items: List<TextToolbarItem>): Float =
    TOOLBAR_CHROME_DP + items.sumOf { it.width.toDouble() }.toFloat() + TOOLBAR_GAP_DP * (items.size - 1).coerceAtLeast(0)

/**
 * The controls the toolbar shows on a stage [availableDp] wide. When they do not all fit, Style,
 * then Font, then Size move into a More button at the start, so Bold, Italic, Underline,
 * Strikethrough and Color stay visible as long as possible.
 */
internal fun textToolbarItems(availableDp: Float): List<TextToolbarItem> {
    val all = TextToolbarItem.entries - TextToolbarItem.More
    for (hidden in 0..TEXT_TOOLBAR_OVERFLOW_ORDER.size) {
        val moved = TEXT_TOOLBAR_OVERFLOW_ORDER.take(hidden)
        val items = if (hidden == 0) all else listOf(TextToolbarItem.More) + (all - moved.toSet())
        if (textToolbarWidth(items) <= availableDp || hidden == TEXT_TOOLBAR_OVERFLOW_ORDER.size) return items
    }
    return all
}

/** Icons for the on/off formats. Jewel's `AllIconsKeys` has none: they are 16×16 SVGs in `resources/icons/textformat`. */
private object TextFormatIcons {
    val Bold: IconKey = key("bold")
    val Italic: IconKey = key("italic")
    val Underline: IconKey = key("underline")
    val Strikethrough: IconKey = key("strikethrough")

    private fun key(name: String): IconKey = PathIconKey("icons/textformat/$name.svg", TextFormatIcons::class.java)
}

private fun TextFormatToggle.icon(): IconKey = when (this) {
    TextFormatToggle.Bold -> TextFormatIcons.Bold
    TextFormatToggle.Italic -> TextFormatIcons.Italic
    TextFormatToggle.Underline -> TextFormatIcons.Underline
    TextFormatToggle.Strike -> TextFormatIcons.Strikethrough
}

/** The keymap action a toggle shares with its key, or `null` (strikethrough has no key yet). */
internal fun TextFormatToggle.action(): JewelAction? = when (this) {
    TextFormatToggle.Bold -> StudioActions.ToggleBold
    TextFormatToggle.Italic -> StudioActions.ToggleItalic
    TextFormatToggle.Underline -> StudioActions.ToggleTextUnderline
    TextFormatToggle.Strike -> null
}

/** A size as the Size picker shows it: `48`, or `48.5`. */
internal fun textSizeLabel(size: Double): String =
    if (size % 1.0 == 0.0) size.toInt().toString() else String.format(java.util.Locale.US, "%.1f", size)

/**
 * The floating text toolbar of a stage overlay (#162). It shows while text is edited on the stage,
 * where it formats the selection (or the whole text at a collapsed caret), and while one text
 * element is selected and not edited, where it formats the whole text. [nodeBoundsPx] gives a
 * node's frame in the toolbar's pixels; [stageSize] is the stage's size in those pixels.
 *
 * It sits above the text, or below it when there is no room, and never leaves the stage. Its
 * buttons never take the keyboard on a click, so the text keeps its caret. `⌥F10` / `Alt+F10`
 * moves the keyboard into it: one Tab stop, the arrow keys move between controls, `Enter` or `Space`
 * runs one, and `Esc` gives the keyboard back. It fades in with Studio's quick motion, and shows at
 * once with Reduce motion on.
 */
@Composable
internal fun StageTextFormatToolbar(
    state: StageTextToolbarState,
    stageSize: IntSize,
    enabled: Boolean,
    nodeBoundsPx: (String) -> Rect?,
    onRestoreStageFocus: (() -> Unit)?,
    /** Called when the toolbar's blur ends the edit, so the stage leaves the keyboard where it went (as the editor's own blur). */
    onBlurSave: () -> Unit = {},
    /**
     * The toolbar's pixels per pixel of the in-place editor. The editor lays its text out at the
     * slide's scale; the toolbar is laid out at the window's (see `StageWindowChrome`).
     */
    editorPxScale: Float = 1f,
) {
    val controller = state.controller
    state.restoreStageFocus = onRestoreStageFocus
    DisposableEffect(state) {
        StageTextToolbars.register(state)
        onDispose {
            StageTextToolbars.unregister(state)
            if (state.hasFocus) controller.textInputHasFocus = false
        }
    }
    val editor = state.editor
    val editingId = controller.inlineEditingNodeId
    val blockId = if (editingId == null) StageTextFormatOps.blockTargetId(controller) else null
    val moving = controller.dragPreviewNodeId != null || controller.resizePreviewNodeId != null
    val targetId = if (editor != null) editingId else blockId
    val bounds: Pair<Rect, Rect?>? = when {
        !enabled || moving || targetId == null -> null
        editor != null -> editor.bounds()?.let { (text, selection) -> text.scaled(editorPxScale) to selection?.scaled(editorPxScale) }
        else -> nodeBoundsPx(targetId)?.let { it to null }
    }
    val shown = bounds != null
    SideEffect {
        state.isShown = shown
        if (!shown) state.openPicker = null
    }
    if (!shown) return
    val (block, selection) = checkNotNull(bounds)

    // Without build timing, so a Timeline bar drag does not recompose the toolbar (see chromeSlide).
    val doc = controller.chromeDocument()
    val chromeSlide = controller.chromeSlide()
    val payload = if (editor != null) controller.inlineEditingPayload() else RichTextFormatEdits.resolvedPayload(doc, chromeSlide?.id ?: return, targetId!!, controller.activeBeat)
    payload ?: return
    val range = editor?.selection
    val revision = editor?.revision ?: 0
    val themeName = controller.stageThemeName()
    val values = remember(doc, payload, range, revision, themeName) {
        val (start, end) = if (range != null) range.min to range.max else 0 to payload.value.plainText.length
        toolbarValuesFor(doc, payload, start, end, { editor?.pendingAt(it) }, themeName) { editor?.pendingValue(it) }
    }
    // What the text sets itself, `null` where it takes its style's: the menus select from these.
    val (ownSizes, ownFonts) = remember(payload, range, revision) {
        fun <T> own(pending: TextFormat?, pendingOf: (TextFormat) -> T, pick: (TextRun) -> T): List<T> {
            if (pending != null) return listOf(pendingOf(pending))
            // A caret has the values of the character before it, or of the first one.
            val start = if (range?.collapsed == true) (range.min - 1).coerceAtLeast(0) else range?.min ?: 0
            val end = if (range?.collapsed == true) start + 1 else range?.max ?: payload.value.plainText.length
            return RichTextFormatEdits.valuesOver(payload, start, end, pick)
        }
        own(editor?.pendingValue(TextFormat.Size::class.java), { (it as TextFormat.Size).value ?: payload.size }) { it.size ?: payload.size } to
            own(editor?.pendingValue(TextFormat.Font::class.java), { (it as TextFormat.Font).value ?: payload.font }) { it.font ?: payload.font }
    }

    val density = LocalDensity.current
    val motion = LocalStudioMotion.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(targetId) { alpha.animateTo(1f, motion.quick) }
    // A selected element shows resize handles on its frame: the toolbar keeps clear of them.
    val gap = with(density) { (if (editor != null) 6.dp else 14.dp).roundToPx() }
    val margin = with(density) { 4.dp.roundToPx() }
    val offset = textToolbarOffset(block, selection, size, stageSize, gap, margin)
    val style = JewelTheme.popupContainerStyle
    val shape = RoundedCornerShape(style.metrics.cornerSize)
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    val windowInfo = LocalWindowInfo.current
    val scope = rememberCoroutineScope()
    val latestOnBlurSave by rememberUpdatedState(onBlurSave)
    val items = textToolbarItems(with(density) { stageSize.width.toDp() }.value - 2 * with(density) { margin.toDp() }.value)
    val overflowed = TEXT_TOOLBAR_OVERFLOW_ORDER.filter { it !in items }.mapNotNull { it.picker }

    fun run(item: TextToolbarItem) {
        val picker = item.picker
        if (picker != null) state.openPicker = picker else item.toggle?.let(state::toggle)
    }

    fun closePicker() {
        state.openPicker = null
        // A picker opened with the pointer gives the keyboard back to the text it formats.
        if (!state.hasFocus) editor?.focusText()
    }

    fun pick(format: TextFormat) {
        state.apply(format)
        closePicker()
    }

    Row(
        modifier = Modifier
            .offset { offset }
            .onSizeChanged { size = it }
            .graphicsLayer { this.alpha = if (size == IntSize.Zero) 0f else alpha.value }
            // Presses on the toolbar never reach the stage below (selection, marquee, ending the edit).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Main).changes.forEach { it.consume() }
                }
            }
            .clip(shape)
            .background(style.colors.background, shape)
            .border(style.metrics.borderWidth, style.colors.border, shape)
            .padding(4.dp)
            .focusRequester(state.focusRequester)
            .onFocusChanged { focus ->
                val had = state.hasFocus
                state.hasFocus = focus.isFocused
                if (focus.isFocused) state.focusing = false
                // While the toolbar has the keyboard, the stage keys (nudge, delete) stay off, as in a text field.
                if (focus.isFocused != had) controller.textInputHasFocus = focus.isFocused
                // Tab or a click elsewhere in the window leaves the toolbar: that ends the text edit too. A click
                // back into the edited text does not. That text may take the keyboard just after this blur, so
                // decide on the next frame.
                if (had && !focus.isFocused && !state.handingBack && state.openPicker == null && windowInfo.isWindowFocused) {
                    val editingId = controller.inlineEditingNodeId
                    if (editingId != null) {
                        scope.launch {
                            withFrameNanos { }
                            val backInText = state.editor?.hasTextFocus == true
                            if (!backInText && !state.keepsSession() && controller.inlineEditingNodeId == editingId) {
                                latestOnBlurSave()
                                controller.saveInlineTextEdit()
                            }
                        }
                    }
                }
            }
            // Esc gives the keyboard back: to the text being edited, or to the stage.
            .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { state.handBack() }
            // The document keys are off while the toolbar has the keyboard: ⌘Z and ⇧⌘Z step the same history here.
            .shortcut(StudioActions.Undo) { state.undo() }
            .shortcut(StudioActions.Redo) { state.redo() }
            .rovingFocusGroup(
                state = roving,
                count = items.size,
                name = "Text format",
                itemLabel = { items[it].label() },
            ) { index, _ -> run(items[index]) }
            .testTag("ciacola-text-toolbar"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        fun item(entry: TextToolbarItem) = Modifier.rovingFocusItem(roving, items.indexOf(entry), ring).width(entry.width.dp)
        val styleLabel = humanizeTokenKey(values.style ?: "body")
        val menus = mapOf<TextToolbarPicker, @Composable () -> Unit>(
            TextToolbarPicker.Style to {
                ToolbarMenu(state, TextToolbarPicker.Style, ::closePicker, "style") {
                    for (role in DOCUMENT_TYPOGRAPHY_ROLES) {
                        selectableItem(selected = (values.style ?: "body") == role, onClick = { pick(TextFormat.Style(role)) }) {
                            Text(humanizeTokenKey(role), style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-text-toolbar-style-choice-$role"))
                        }
                    }
                }
            },
            TextToolbarPicker.Font to {
                val declared = DeckFontFamilyChoices.declaredFamilies(doc.fonts)
                val single = ownFonts.singleOrNull()
                val choices = DeckFontFamilyChoices.choices(declared, values.fonts.filterNotNull())
                ToolbarMenu(state, TextToolbarPicker.Font, ::closePicker, "font") {
                    selectableItem(selected = ownFonts == listOf(null), onClick = { pick(TextFormat.Font(null)) }) {
                        Text(THEME_FONT, style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-text-toolbar-font-choice-default"))
                    }
                    if (choices.isNotEmpty()) separator()
                    for (family in choices) {
                        selectableItem(selected = single != null && DeckFontFamilyChoices.sameFamily(single, family), onClick = { pick(TextFormat.Font(family)) }) {
                            Text(family, style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-text-toolbar-font-choice-$family"))
                        }
                    }
                }
            },
            TextToolbarPicker.Size to {
                val single = values.sizes.singleOrNull()
                val sizes = (TEXT_TOOLBAR_SIZES + listOfNotNull(single)).distinct().sorted()
                ToolbarMenu(state, TextToolbarPicker.Size, ::closePicker, "size") {
                    selectableItem(selected = ownSizes == listOf(null), onClick = { pick(TextFormat.Size(null)) }) {
                        Text(STYLE_SIZE, style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-text-toolbar-size-choice-default"))
                    }
                    separator()
                    for (s in sizes) {
                        val label = textSizeLabel(s)
                        selectableItem(selected = ownSizes == listOf(s), onClick = { pick(TextFormat.Size(s)) }) {
                            Text(label, style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-text-toolbar-size-choice-$label"))
                        }
                    }
                }
            },
        )
        val pickerLabels = mapOf(
            TextToolbarPicker.Style to "Text style: $styleLabel",
            TextToolbarPicker.Font to "Font: ${fontLabel(values.fonts)}",
            TextToolbarPicker.Size to "Text size: ${sizeLabel(values.sizes)}",
        )
        for (entry in items) {
            when (entry) {
                TextToolbarItem.More -> Box(item(entry)) {
                    IconActionButton(
                        key = AllIconsKeys.Actions.MoreHorizontal,
                        contentDescription = "More text formats",
                        onClick = { state.openPicker = if (state.openPicker == TextToolbarPicker.Overflow) null else TextToolbarPicker.Overflow },
                        focusable = false,
                        modifier = Modifier.size(ToggleSize).testTag("ciacola-text-toolbar-more").clipDisabledFilter(),
                        tooltip = { Text("More text formats") },
                    )
                    // The More menu lists the pickers that did not fit; each one opens its own list here.
                    when (val open = state.openPicker) {
                        TextToolbarPicker.Overflow -> ToolbarMenu(state, TextToolbarPicker.Overflow, ::closePicker, "more") {
                            for (picker in overflowed) {
                                selectableItem(selected = false, onClick = { state.openPicker = picker }) {
                                    Text(
                                        pickerLabels.getValue(picker),
                                        style = inspectorBodyStyle(),
                                        modifier = Modifier.testTag("ciacola-text-toolbar-more-${picker.name.lowercase()}"),
                                    )
                                }
                            }
                        }
                        in overflowed -> menus[open]?.invoke()
                        else -> Unit
                    }
                }
                TextToolbarItem.Style -> PickerWithMenu(state, TextToolbarPicker.Style, item(entry), pickerLabels.getValue(TextToolbarPicker.Style), "style", menu = menus.getValue(TextToolbarPicker.Style)) {
                    Text(styleLabel, style = inspectorBodyStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
                TextToolbarItem.Font -> PickerWithMenu(state, TextToolbarPicker.Font, item(entry), pickerLabels.getValue(TextToolbarPicker.Font), "font", menu = menus.getValue(TextToolbarPicker.Font)) {
                    Text(fontLabel(values.fonts), style = inspectorBodyStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
                TextToolbarItem.Size -> PickerWithMenu(state, TextToolbarPicker.Size, item(entry), pickerLabels.getValue(TextToolbarPicker.Size), "size", menu = menus.getValue(TextToolbarPicker.Size)) {
                    Text(sizeLabel(values.sizes), style = inspectorBodyStyle(), maxLines = 1, modifier = Modifier.weight(1f))
                }
                TextToolbarItem.Color -> PickerWithMenu(state, TextToolbarPicker.Color, item(entry), "Text color: ${colorLabel(values.colors)}", "color", menu = {
                    ToolbarColorPopup(state, values, ::closePicker)
                }) {
                    val single = values.colors.singleOrNull()
                    if (values.colors.size > 1) {
                        Text("–", style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info, modifier = Modifier.weight(1f))
                    } else {
                        val slide = chromeSlide?.palette?.let { doc.palettes[it] }
                        ColorSwatch(DocumentThemeResolver.resolveColor(single ?: "foreground", slide, DocumentThemeResolver.resolveThemeSpec(doc, controller.stageThemeName())), 14.dp, tag = "ciacola-text-toolbar-color-swatch")
                    }
                }
                TextToolbarItem.Marks -> PickerWithMenu(state, TextToolbarPicker.Marks, item(entry), "Marks", "marks", menu = {
                    ToolbarMenu(state, TextToolbarPicker.Marks, ::closePicker, "marks") {
                        with(StageTextMarks) { items(isOn = state::markOn, onToggle = { state.toggleMark(it); closePicker() }) }
                    }
                }) {
                    Icon(AllIconsKeys.Actions.Highlighting, contentDescription = null, modifier = Modifier.weight(1f))
                }
                else -> {
                    val toggle = checkNotNull(entry.toggle)
                    ToggleButton(toggle, values.stateOf(toggle), item(entry)) { state.toggle(toggle) }
                }
            }
        }
    }
}

private const val THEME_FONT = "Theme default"
private const val STYLE_SIZE = "Style size"

private fun TextToolbarItem.label(): String = when (this) {
    TextToolbarItem.Style -> "Text style"
    TextToolbarItem.Font -> "Font"
    TextToolbarItem.Size -> "Text size"
    TextToolbarItem.Color -> "Text color"
    TextToolbarItem.More -> "More text formats"
    TextToolbarItem.Marks -> "Marks"
    else -> toggle?.label.orEmpty()
}

private fun fontLabel(fonts: List<String?>): String = when {
    fonts.size > 1 -> "Mixed"
    else -> fonts.firstOrNull() ?: THEME_FONT
}

private fun sizeLabel(sizes: List<Double>): String = sizes.singleOrNull()?.let(::textSizeLabel) ?: "Mixed"

private fun colorLabel(colors: List<String?>): String = when {
    colors.size > 1 -> "Mixed"
    else -> colorValueDisplayName(colors.firstOrNull() ?: "foreground")
}

/** A Jewel picker button that opens [picker]'s popup. It never takes the keyboard itself: the toolbar group has it. */
@Composable
private fun PickerWithMenu(
    state: StageTextToolbarState,
    picker: TextToolbarPicker,
    modifier: Modifier,
    description: String,
    tag: String,
    menu: @Composable () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    Box(modifier) {
        InspectorPickerButton(
            onClick = { state.openPicker = if (state.openPicker == picker) null else picker },
            contentDescription = description,
            modifier = Modifier.fillMaxWidth().testTag("ciacola-text-toolbar-$tag"),
            content = content,
        )
        if (state.openPicker == picker) menu()
    }
}

/** A Jewel popup menu under the toolbar for one of its pickers. */
@Composable
private fun ToolbarMenu(
    state: StageTextToolbarState,
    picker: TextToolbarPicker,
    onClose: () -> Unit,
    tag: String,
    content: MenuScope.() -> Unit,
) {
    PopupMenu(
        onDismissRequest = {
            // An item that opened another list (the More menu) has already moved on: leave that one open.
            if (state.openPicker == picker) onClose()
            true
        },
        horizontalAlignment = Alignment.Start,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier.testTag("ciacola-text-toolbar-$tag-popup"),
        content = content,
    )
}

/**
 * The colour popover: the deck theme's colours, a hex field and the colour picker, as the inspector's
 * colour rows have. A drag in the picker writes one change when it ends, so it is one undo step.
 */
@Composable
private fun ToolbarColorPopup(state: StageTextToolbarState, values: TextToolbarValues, onClose: () -> Unit) {
    val controller = state.controller
    val doc = controller.store.document
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(doc, controller.stageThemeName())
    val slidePalette = controller.activeSlide()?.palette?.let { doc.palettes[it] }
    val current = values.colors.singleOrNull()
    val resolved = DocumentThemeResolver.resolveColor(current ?: "foreground", slidePalette, themeSpec)
    var dragged by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    val positionProvider = remember(density) {
        ColorPopoverPositionProvider(gapPx = with(density) { 4.dp.roundToPx() }, marginPx = with(density) { 8.dp.roundToPx() })
    }
    run {
        PopupContainer(
            onDismissRequest = { onClose() },
            horizontalAlignment = Alignment.End,
            popupProperties = PopupProperties(focusable = true),
            popupPositionProvider = positionProvider,
        ) {
            StudioPopupShortcutRoot {
                ColorPopoverContent(
                    label = "Text",
                    currentValue = current,
                    resolved = resolved,
                    tagPrefix = "text-toolbar-color",
                    allowClear = true,
                    tokenColor = { token -> DocumentThemeResolver.resolveColor(token, slidePalette, themeSpec) },
                    onFocusChanged = {},
                    onGestureStart = { dragged = null },
                    onGestureEnd = {
                        dragged?.let { state.apply(TextFormat.Color(it)) }
                        dragged = null
                    },
                    onPick = { value, inGesture -> if (inGesture) dragged = value else state.apply(TextFormat.Color(value)) },
                    onClose = onClose,
                )
            }
        }
    }
}

/**
 * A Jewel toggle button for one on/off format, with its name and its key (from the keymap) in the
 * tooltip. A mixed selection shows the button off, with a short bar under the icon.
 */
@Composable
private fun ToggleButton(toggle: TextFormatToggle, formatState: FormatState, modifier: Modifier, onToggle: () -> Unit) {
    val mixedColor: Color = JewelTheme.globalColors.text.info
    val name = toggle.label
    val tag = "ciacola-text-toolbar-${toggle.name.lowercase()}"
    ToggleableIconActionButton(
        key = toggle.icon(),
        contentDescription = name,
        value = formatState == FormatState.On,
        onValueChange = { onToggle() },
        focusable = false,
        modifier = modifier
            .height(ToggleSize)
            .then(if (formatState == FormatState.Mixed) Modifier.mixedMark(mixedColor) else Modifier)
            .semantics { stateDescription = formatState.name }
            .testTag(tag)
            .clipDisabledFilter(),
        tooltip = { ShortcutTooltipContent(name, toggle.action()?.let(StudioKeymap.Default::shortcutText)) },
    )
}

private val ToggleSize: Dp = 24.dp

/** A short bar under the icon: some of the selected characters have the format, some do not. */
private fun Modifier.mixedMark(color: Color): Modifier = drawWithContent {
    drawContent()
    val y = size.height - 3.dp.toPx()
    val half = 4.dp.toPx()
    drawLine(color, Offset(size.width / 2 - half, y), Offset(size.width / 2 + half, y), strokeWidth = 1.5.dp.toPx())
}
