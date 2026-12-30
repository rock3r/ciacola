@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.transitionDisplayName
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_THEME_COLOR_KEYS
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.ColorSwatch
import dev.sebastiano.ciacola.inspector.element.FontAxisSliders
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.syntax.SyntaxHighlighter
import dev.sebastiano.ciacola.syntax.SyntaxLanguage
import dev.sebastiano.ciacola.syntax.SyntaxTokenKind
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorScheme
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorSchemes
import dev.sebastiano.ciacola.theme.ReducedMotionMode
import dev.sebastiano.ciacola.ui.ApplyChangedArguments
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CompactSliderRow
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import java.nio.file.Path
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioCommandAvailability
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.StudioTab
import dev.sebastiano.ciacola.ui.StudioTabStrip

private enum class ThemeInspectorSectionTab(val label: String) {
    Colors("Colors"),
    Typography("Type"),
    Motion("Motion defaults"),
    Palettes("Palettes"),
}

/**
 * The Deck Theme sections as Jewel's stock tab strip (#152): the sections are peer views, not
 * options, so they are tabs. The strip is one Tab stop, and `←` and `→` move between sections.
 * Each tab keeps the `ciacola-doc-theme-tab-<section>` tag.
 */
@Composable
private fun ThemeSectionTabStrip(active: ThemeInspectorSectionTab, onSelect: (ThemeInspectorSectionTab) -> Unit) {
    StudioTabStrip(
        tabs = ThemeInspectorSectionTab.entries.map { section ->
            StudioTab(
                label = section.label,
                selected = section == active,
                tooltip = null,
                testTag = "ciacola-doc-theme-tab-${section.name.lowercase()}",
                onClick = { onSelect(section) },
            )
        },
        contentDescription = "Theme sections",
        testTag = "ciacola-doc-theme-tabs",
    )
}

/** Readable labels for theme presets. */
internal fun themePresetLabel(preset: String): String = when (preset.lowercase()) {
    "stagedark" -> "Dark"
    "keynotelight" -> "Light"
    else -> humanizeTokenKey(preset)
}

/** Default-curve choices offered by the Motion defaults section (readable names only). */
internal val THEME_CURVE_CHOICES: List<Curve> = listOf(
    Curve.Preset("fastOutSlowIn"),
    Curve.Preset("easeInOut"),
    Curve.Preset("easeOut"),
    Curve.Preset("linear"),
    Curve.Spring(damping = 0.8, stiffness = 380.0),
)

/** `true` for a theme curve that is set but is not one of [THEME_CURVE_CHOICES] (exact identity). */
internal fun isCustomThemeCurve(curve: Curve?): Boolean = curve != null && curve !in THEME_CURVE_CHOICES

/**
 * Label for the theme's default curve: the renderer default reads `Ease in-out (default)` when
 * unset, presets and standard shapes use their readable name, and anything else reads `Custom`
 * / `Custom spring`.
 */
internal fun themeCurveLabel(curve: Curve?): String = when {
    curve == null -> "${curveDisplayName(Curve.EaseInOut)} (default)"
    !isCustomThemeCurve(curve) -> curveDisplayName(curve)
    curve is Curve.Spring -> "Custom spring"
    // A non-preset curve that still matches a standard shape keeps its readable name (`Ease in-out`).
    else -> curveDisplayName(curve).takeUnless { it == "Custom" } ?: "Custom"
}

/**
 * Deck-level Theme editor bound to `document.themes[activeTheme]` and `document.palettes` on the
 * unified [dev.sebastiano.ciacola.document.DeckDocumentStore] undo stack.
 *
 * Flat collapsible sections, readable token names (`Elevated Surface`) and curve names
 * (`Standard`, `Ease in-out`). Undo/Redo live in the App Bar; pass [showHeaderUndoRedo] only for
 * standalone hosting. The `Dark | Light` base row only appears when the theme selector cannot
 * already switch between several themes. A deck with one dark and one light theme gets the
 * `Theme [Dark | Light]` switch instead, which also flips the stage preview. A modified dot marks
 * only values that differ from the base preset.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentThemeInspectorUi(
    controller: DocumentThemeInspectorController,
    modifier: Modifier = Modifier,
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    onPickCodeSchemeFile: (() -> Path?)? = null,
    showHeaderUndoRedo: Boolean = false,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.ThemeInspectorRoot)
    // Only the theme, its names and the palette names: an element edit leaves them equal, so the
    // root does not recompose (#229).
    val themeSpec by rememberThemeSpec(controller)
    val themeNames by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.availableThemeNames() } }
    val paletteNames by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.store.document.palettes.keys.toList() } }
    val resolvedColors = remember(themeSpec) { DocumentThemeResolver.resolveThemeColorMap(themeSpec) }
    val colors = JewelTheme.globalColors
    val scroll = rememberScrollState()
    val showTopFade by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    val showBottomFade by remember(scroll) { derivedStateOf { scroll.canScrollForward } }
    var activeTab by remember { mutableStateOf(ThemeInspectorSectionTab.Colors) }
    val writable by remember(controller) { derivedStateOf { !controller.store.isReadOnly } }
    val previewPair by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.themePreviewPair() } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.panelBackground)
            .testTag("ciacola-doc-theme-inspector"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val visibility = themeHeaderVisibility(themeNames, controller.activeThemeName, hasPreviewPair = previewPair != null)
            if (visibility.showSelector || showHeaderUndoRedo) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (visibility.showSelector) {
                        Text("Theme", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor())
                        InspectorMenuComboBox(
                            labelContent = { Text(humanizeTokenKey(controller.activeThemeName), style = inspectorBodyStyle()) },
                            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-theme-selector"),
                            content = {
                                for (name in themeNames) {
                                    selectableItem(
                                        selected = controller.activeThemeName == name,
                                        onClick = { controller.selectTheme(name) },
                                    ) { Text(humanizeTokenKey(name), style = inspectorBodyStyle()) }
                                }
                            },
                        )
                    } else {
                        Box(Modifier.weight(1f))
                    }
                    if (showHeaderUndoRedo) {
                        OutlinedButton(
                            onClick = { controller.performUndo() },
                            enabled = controller.store.canUndo || controller.hasActiveTransaction,
                            modifier = Modifier.testTag("ciacola-doc-theme-undo"),
                        ) { Text("Undo", style = inspectorBodyStyle()) }
                        OutlinedButton(
                            onClick = { controller.performRedo() },
                            enabled = controller.store.canRedo,
                            modifier = Modifier.testTag("ciacola-doc-theme-redo"),
                        ) { Text("Redo", style = inspectorBodyStyle()) }
                    }
                }
            }

            val pair = previewPair
            if (visibility.showPreviewSwitch && pair != null) {
                ThemePreviewSwitch(controller, light = controller.activeThemeName == pair.light)
            }

            if (visibility.showBasePreset) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Base", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor())
                    // Jewel's segmented control (#152): one Tab stop, and the arrows pick the preset.
                    InspectorChoiceControl(
                        options = listOf("stageDark", "keynoteLight"),
                        selected = listOf("stageDark", "keynoteLight").firstOrNull { themeSpec.preset.equals(it, ignoreCase = true) },
                        label = ::themePresetLabel,
                        onSelect = { controller.setThemePreset(it) },
                        modifier = Modifier.width(140.dp),
                        enabled = writable,
                        tag = { "ciacola-doc-theme-preset-$it" },
                        textStyle = inspectorBodyStyle(),
                        segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
                        tagSegmentsForWindowTests = true,
                    )
                }
            }

            if (onPickDeckFileToCopyThemes != null) {
                OutlinedButton(
                    onClick = {
                        onPickDeckFileToCopyThemes()?.let { controller.copyThemesFromDeckFile(it, includePalettes = true) }
                    },
                    enabled = writable,
                    modifier = Modifier.testTag("ciacola-doc-theme-copy-from-deck"),
                ) { Text("Copy Themes from Another Deck…", style = inspectorBodyStyle()) }
            }
            controller.lastCopyStatus?.let { status ->
                Text(status, style = inspectorCaptionStyle(), color = colors.text.info, modifier = Modifier.testTag("ciacola-doc-theme-copy-status"))
            }

            ThemeSectionTabStrip(activeTab, onSelect = { activeTab = it })
        }

        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(bottom = 32.dp, end = 8.dp),
            ) {
                CompositionLocalProvider(LocalInspectorEnabled provides writable) {
                    when (activeTab) {
                        ThemeInspectorSectionTab.Colors -> {
                            CodeSchemeEditorSection(controller, onPickCodeSchemeFile)
                            ThemeColorsEditorSection(controller, themeSpec, resolvedColors)
                        }
                        ThemeInspectorSectionTab.Typography -> ThemeTypographyEditorSection(controller, themeSpec)
                        ThemeInspectorSectionTab.Motion -> ThemeMotionEditorSection(controller)
                        ThemeInspectorSectionTab.Palettes -> ThemePalettesEditorSection(controller, paletteNames)
                    }
                }
            }
            if (showTopFade) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(14.dp)
                        .background(Brush.verticalGradient(listOf(colors.panelBackground, colors.panelBackground.copy(alpha = 0f)))),
                )
            }
            if (showBottomFade) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(20.dp)
                        .background(Brush.verticalGradient(listOf(colors.panelBackground.copy(alpha = 0f), colors.panelBackground)))
                        .testTag("ciacola-doc-theme-bottom-fade"),
                )
            }
            VerticalScrollbar(
                scrollState = scroll,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
    }
}

/** The active theme as state that changes only when the theme does, not on every document edit (#229). */
@Composable
private fun rememberThemeSpec(controller: DocumentThemeInspectorController): State<DeckThemeSpec> =
    remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.currentThemeSpec() } }

/**
 * Compact hex colour field. `Enter` and focus loss commit; the value is normalised to `#RRGGBB` or
 * `#AARRGGBB` (upper case). An unparseable entry shows the error outline and is never committed:
 * leaving the field or pressing `Esc` restores the last valid value. With [allowEmpty], clearing
 * the field commits an empty string (falls back to the inherited colour).
 */
@Composable
private fun HexField(
    value: String,
    tag: String,
    accessibleName: String,
    onCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
    allowEmpty: Boolean = false,
    scopeKey: Any? = null,
) {
    // The draft belongs to the theme or palette it was typed for (scopeKey). Switching scope while the
    // field keeps focus starts a fresh state, so a later Enter or blur can't commit the old draft into
    // the newly selected scope.
    val tfState = remember(tag, scopeKey) { TextFieldState(value) }
    val focusManager = LocalFocusManager.current
    val latestValue by rememberUpdatedState(value)
    val latestOnCommit by rememberUpdatedState(onCommit)
    var invalid by remember(tag, scopeKey) { mutableStateOf(false) }
    var focused by remember(tag) { mutableStateOf(false) }
    // The text last synced from or committed to the document. While the field shows exactly that
    // (no uncommitted draft), outside changes such as a reset are mirrored even while focused, so a
    // later blur can never write a stale value back.
    var syncedText by remember(tag, scopeKey) { mutableStateOf(value) }
    LaunchedEffect(value, focused) {
        val text = tfState.text.toString()
        if (!focused || text == syncedText) {
            if (text != value) tfState.setTextAndPlaceCursorAtEnd(value)
            syncedText = value
        }
    }
    // Any edit clears a previous error until the next commit attempt.
    LaunchedEffect(tfState) {
        snapshotFlow { tfState.text.toString() }.drop(1).collect { invalid = false }
    }

    fun revert() {
        tfState.setTextAndPlaceCursorAtEnd(latestValue)
        syncedText = latestValue
        invalid = false
    }

    fun tryCommit(): Boolean {
        // Entering and leaving the field without typing must not rewrite how the deck spells its colour.
        if (tfState.text.toString() == latestValue) return true
        val raw = tfState.text.toString().trim()
        if (raw.isEmpty() && allowEmpty) {
            syncedText = tfState.text.toString()
            if (latestValue.isNotEmpty()) latestOnCommit("")
            return true
        }
        val normalized = normalizeHexColorOrNull(raw)
        if (normalized == null) {
            invalid = true
            return false
        }
        if (tfState.text.toString() != normalized) tfState.setTextAndPlaceCursorAtEnd(normalized)
        syncedText = normalized
        invalid = false
        if (normalized != latestValue) latestOnCommit(normalized)
        return true
    }
    // A value typed but not yet committed (no blur or Enter) is saved when Studio leaves the deck;
    // an invalid one stays in the field, as on blur it would be reverted rather than written.
    // While Studio is leaving the deck the field is read-only: its text was already flushed.
    // Undo from the App Bar or a menu while typing here puts the colour back, as `⌘Z` in the field does.
    val leaving = RegisterPendingTextEdit(
        flush = { if (focused && tfState.text.toString() != syncedText) tryCommit() },
        revert = {
            val typed = focused && tfState.text.toString() != syncedText
            if (typed) revert()
            typed
        },
    )

    TextField(
        state = tfState,
        enabled = LocalInspectorEnabled.current,
        readOnly = leaving,
        outline = if (invalid) Outline.Error else Outline.None,
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .onFocusChanged { st ->
                if (focused && !st.isFocused && !tryCommit()) revert()
                focused = st.isFocused
            }
            // Enter commits the colour; the field owns it ahead of the stage and timeline keys.
            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { tryCommit() }
            // Esc reverts the colour and leaves the field.
            .shortcut(StudioActions.Cancel) {
                revert()
                focusManager.clearFocus()
            }
            .semantics {
                // The row's visible label names the field for assistive technology.
                contentDescription = accessibleName
                if (invalid) this.error("Enter a color as #RRGGBB or #AARRGGBB")
            }
            .trackAuthoringTextInputFocus()
            .testTag(tag),
    )
}

private const val CODE_SCHEME_PREVIEW_SNIPPET =
    "@Composable\nfun greet(name: String = \"hi\") {\n    // preview\n    val n = 42\n}"

/** The preview snippet never changes, so it is lexed once, not each time the Deck Theme dialog opens. */
private val CODE_SCHEME_PREVIEW_TOKENS by lazy { SyntaxHighlighter.lex(CODE_SCHEME_PREVIEW_SNIPPET, SyntaxLanguage.Kotlin) }

/**
 * Loads and runs the Kotlin lexer for the code scheme preview ahead of time. Call it off the UI
 * thread; the first Deck Theme dialog frame then only reads the cached tokens.
 */
fun prewarmThemeInspector() {
    CODE_SCHEME_PREVIEW_TOKENS
}

private fun highlightCodeSchemePreview(scheme: SyntaxColorScheme): AnnotatedString {
    val baseColor = Color(scheme.foreground.argb)
    val tokens = CODE_SCHEME_PREVIEW_TOKENS
    return buildAnnotatedString {
        withStyle(SpanStyle(color = baseColor)) {
            append(CODE_SCHEME_PREVIEW_SNIPPET)
        }
        for (token in tokens) {
            if (token.length <= 0) continue
            if (token.kind == SyntaxTokenKind.Plain || token.kind == SyntaxTokenKind.Whitespace) continue
            val tokenStyle = scheme.styleFor(token.kind)
            val decoration = when {
                tokenStyle.underline && tokenStyle.strikethrough ->
                    TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                tokenStyle.underline -> TextDecoration.Underline
                tokenStyle.strikethrough -> TextDecoration.LineThrough
                else -> null
            }
            addStyle(
                style = SpanStyle(
                    color = tokenStyle.foreground?.let { Color(it.argb) } ?: baseColor,
                    background = tokenStyle.background?.let { Color(it.argb) } ?: Color.Unspecified,
                    fontWeight = if (tokenStyle.bold) FontWeight.Bold else null,
                    fontStyle = if (tokenStyle.italic) FontStyle.Italic else null,
                    textDecoration = decoration,
                ),
                start = token.startIndex,
                end = token.endIndex,
            )
        }
    }
}

@Composable
private fun CodeSchemeEditorSection(
    controller: DocumentThemeInspectorController,
    onPickCodeSchemeFile: (() -> Path?)?,
) {
    val colors = JewelTheme.globalColors
    val themeSpec by rememberThemeSpec(controller)
    val activeScheme = remember(themeSpec) { controller.activeCodeScheme() }
    val isImported = themeSpec.customCodeScheme != null
    val selectedLabel = if (isImported) "${activeScheme.name} (Imported)" else activeScheme.name
    val isModified = remember(themeSpec) { controller.isCodeSchemeModified() }

    InspectorSection(title = "Code highlighting", testTag = "ciacola-doc-theme-code-scheme-section") {
        Row(
            modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModifiedDot(
                modified = isModified,
                label = "Code scheme",
                tag = "ciacola-doc-theme-code-scheme-reset",
                onReset = if (controller.store.isReadOnly) null else ({ controller.resetCodeScheme() }),
                resolvedTestTag = "ciacola-doc-theme-code-scheme-reset",
            )
            Text("Scheme", style = inspectorBodyStyle(), color = colors.text.info)
            InspectorMenuComboBox(
                labelContent = {
                Text(
                    text = selectedLabel,
                    style = inspectorBodyStyle(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                },
                enabled = !controller.store.isReadOnly,
                modifier = Modifier
                    .weight(1f)
                    .height(InspectorTokens.RowHeight)
                    .testTag("ciacola-doc-theme-code-scheme-selector"),
                content = {
                    if (isImported) {
                        selectableItem(selected = true, onClick = {}) {
                            Text("${activeScheme.name} (Imported)", style = inspectorBodyStyle())
                        }
                        separator()
                    }
                    passiveItem {
                        Text(
                            text = "IntelliJ",
                            style = inspectorCaptionStyle(),
                            fontWeight = FontWeight.SemiBold,
                            color = colors.text.info,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    for (scheme in SyntaxColorSchemes.intelliJ) {
                        selectableItem(
                            selected = !isImported && activeScheme.id == scheme.id,
                            onClick = { controller.selectBundledCodeScheme(scheme.id) },
                        ) {
                            Text(scheme.name, style = inspectorBodyStyle())
                        }
                    }
                    separator()
                    passiveItem {
                        Text(
                            text = "GitHub",
                            style = inspectorCaptionStyle(),
                            fontWeight = FontWeight.SemiBold,
                            color = colors.text.info,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    for (scheme in SyntaxColorSchemes.gitHub) {
                        selectableItem(
                            selected = !isImported && activeScheme.id == scheme.id,
                            onClick = { controller.selectBundledCodeScheme(scheme.id) },
                        ) {
                            Text(scheme.name, style = inspectorBodyStyle())
                        }
                    }
                },
            )
        }

        if (onPickCodeSchemeFile != null) {
            OutlinedButton(
                onClick = { onPickCodeSchemeFile()?.let { controller.importCodeSchemeFromFile(it) } },
                enabled = !controller.store.isReadOnly,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ciacola-doc-theme-code-scheme-import"),
            ) {
                Text("Import IntelliJ or VS Code Scheme\u2026", style = inspectorBodyStyle())
            }
        }

        controller.codeSchemeStatus?.let { status ->
            Text(
                text = status.message,
                style = inspectorCaptionStyle(),
                color = if (status.isError) colors.text.error else colors.text.info,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("ciacola-doc-theme-code-scheme-status"),
            )
        }

        val previewShape = RoundedCornerShape(6.dp)
        val schemeBg = Color(activeScheme.background.argb)
        val schemeFg = Color(activeScheme.foreground.argb)
        val previewAnnotated = remember(activeScheme) { highlightCodeSchemePreview(activeScheme) }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(previewShape)
                .background(schemeBg, previewShape)
                .border(1.dp, schemeFg.copy(alpha = 0.18f), previewShape)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("ciacola-doc-theme-code-scheme-preview"),
        ) {
            Text(
                text = previewAnnotated,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = schemeFg,
                ),
            )
        }
    }
}

/** Text colours whose picker shows contrast against Background. */
private val CONTRAST_PAIRED_THEME_COLORS = setOf("foreground", "muted", "accent")

@Composable
private fun ThemeColorsEditorSection(
    controller: DocumentThemeInspectorController,
    themeSpec: DeckThemeSpec,
    resolvedColors: Map<String, Color>,
) {
    val overriddenMap = themeSpec.colors
    // Only colours that differ from the base preset carry a dot: a deck that writes out every preset
    // colour shows none.
    val modifiedKeys = remember(themeSpec) { modifiedThemeColorKeys(themeSpec) }
    // The picker offers the theme's own colours as presets, and rates text colours against Background.
    val presetSwatches = remember(resolvedColors) {
        DOCUMENT_THEME_COLOR_KEYS.mapNotNull { resolvedColors[it] }.distinctBy { it.toArgbLong() }
    }
    val backgroundPairing = ContrastPairing(targetLabel = "Background", primaryBackground = resolvedColors["background"] ?: Color.Black)
    InspectorSection(title = "Theme colors", testTag = "ciacola-doc-theme-colors-section") {
        for (token in DOCUMENT_THEME_COLOR_KEYS) {
            val color = resolvedColors[token] ?: Color.Gray
            val hexText = overriddenMap[token] ?: color.toHexString()
            Row(
                modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModifiedDot(
                    modified = token in modifiedKeys,
                    label = humanizeTokenKey(token),
                    tag = "ciacola-doc-theme-color-reset-$token",
                    onReset = if (controller.store.isReadOnly) null else ({ controller.resetThemeColor(token) }),
                )
                ThemeColorSwatchPicker(
                    tokenId = token,
                    label = humanizeTokenKey(token),
                    color = color,
                    enabled = !controller.store.isReadOnly,
                    presetSwatches = presetSwatches,
                    contrastPairing = if (token in CONTRAST_PAIRED_THEME_COLORS) backgroundPairing else null,
                    onColorChanged = { controller.setThemeColor(token, it.toHexString(), useActiveGesture = true) },
                    onCommit = controller::commitGesture,
                    onCancel = { controller.cancelGesture() },
                )
                Text(
                    text = humanizeTokenKey(token),
                    style = inspectorBodyStyle(),
                    modifier = Modifier.weight(1f).testTag("ciacola-doc-theme-color-label-$token"),
                    maxLines = 1,
                )
                HexField(
                    value = hexText,
                    tag = "ciacola-doc-theme-color-$token",
                    accessibleName = "${humanizeTokenKey(token)} hex",
                    scopeKey = controller.activeThemeName,
                    onCommit = { candidate -> if (parseHexColorOrNull(candidate) != null) controller.setThemeColor(token, candidate) },
                    modifier = Modifier.width(96.dp),
                )
            }
        }
    }
}

@Composable
private fun MotionNote(text: String, name: String) =
    Text(text, Modifier.testTag("ciacola-doc-theme-motion-$name-note"), JewelTheme.globalColors.text.info, style = inspectorCaptionStyle())

@Composable
private fun ThemeMotionEditorSection(controller: DocumentThemeInspectorController) {
    val motion = rememberThemeSpec(controller).value.motion
    val durationMs = motion?.durationMs ?: DEFAULT_THEME_MOTION_DURATION_MS

    InspectorSection(title = "Motion defaults", testTag = "ciacola-doc-theme-motion-section") {
        MotionNote("Changes and transitions without their own timing use these. Other animations use their effect's timing.", "use")
        CompactSliderRow(
            label = "Duration",
            value = durationMs.toFloat().coerceIn(50f, 2000f),
            valueRange = 50f..2000f,
            valueText = "$durationMs ms",
            tagPrefix = "doc-theme-motion-duration",
            editTarget = controller.activeThemeName,
            modified = motion?.durationMs != null,
            onReset = if (controller.store.isReadOnly) null else ({ controller.resetMotionDefaultDuration() }),
            onGestureStart = { controller.beginGesture("Adjust theme default duration") },
            onChange = { raw ->
                val snapped = ((raw / 10f).roundToInt() * 10).coerceIn(50, 2000)
                // Compare against the CURRENT document value, never a stale local copy.
                if (snapped != (controller.currentThemeSpec().motion?.durationMs ?: DEFAULT_THEME_MOTION_DURATION_MS)) {
                    controller.setMotionDefaultDurationMs(snapped, useActiveGesture = true)
                }
            },
            onGestureEnd = { controller.commitGesture() },
        )
        (motion?.curve as? Curve.Spring)?.let { spring ->
            val settleMs = CurveEvaluator.springSettleDurationMs(spring.damping, spring.stiffness)
            MotionNote("Animations with this spring take $settleMs ms. Duration is only used with other curves.", "spring")
        }
        // The same row grid as Duration: an empty dot column, then the shared label column.
        InspectorRow(label = "Curve", modifier = Modifier.height(InspectorTokens.RowHeight), labelStyle = inspectorBodyStyle()) {
            InspectorMenuComboBox(
                labelContent = { Text(themeCurveLabel(motion?.curve), style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-doc-theme-motion-curve-label")) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-theme-motion-curve"),
                content = {
                    val current = motion?.curve
                    if (isCustomThemeCurve(current)) {
                        // A non-preset curve stays listed (and selected) so it is never silently replaced.
                        selectableItem(selected = true, onClick = {}) {
                            Text(themeCurveLabel(current), style = inspectorBodyStyle())
                        }
                    }
                    for (curve in THEME_CURVE_CHOICES) {
                        selectableItem(
                            // Exact curve identity, never display-name equality.
                            selected = current == curve,
                            onClick = {
                                // Picking `Spring` keeps an existing custom spring's parameters.
                                if (!(curve is Curve.Spring && current is Curve.Spring)) controller.setMotionDefaultCurve(curve)
                            },
                        ) { Text(curveDisplayName(curve), style = inspectorBodyStyle()) }
                    }
                },
            )
        }
        val currentTransType = motion?.transition?.type ?: TransitionType.Dissolve
        InspectorRow(label = "Transition", modifier = Modifier.height(InspectorTokens.RowHeight), labelStyle = inspectorBodyStyle()) {
            InspectorMenuComboBox(
                labelContent = { Text(transitionDisplayName(TransitionSpec(type = currentTransType)), style = inspectorBodyStyle()) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-theme-motion-transition"),
                content = {
                    for (t in TransitionType.entries) {
                        selectableItem(selected = currentTransType == t, onClick = { controller.setMotionDefaultTransition(type = t) }) {
                            Text(transitionDisplayName(TransitionSpec(type = t)), style = inspectorBodyStyle())
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThemePalettesEditorSection(
    controller: DocumentThemeInspectorController,
    paletteNames: List<String>,
) {
    val activePaletteName = controller.selectedPaletteName?.takeIf { it in paletteNames } ?: paletteNames.firstOrNull()
    val paletteSpecState = remember(controller, activePaletteName) {
        derivedStateOf(structuralEqualityPolicy()) { activePaletteName?.let { controller.store.document.palettes[it] } }
    }
    val paletteSpec = paletteSpecState.value
    val colors = JewelTheme.globalColors
    val addPalette: () -> Unit = { controller.addNewPalette() }
    // The empty state's button goes away once it adds a palette: the keyboard moves on to the new
    // palette's selector, so it never drops out of the dialog (and the dialog's Esc keeps working).
    val selectorFocus = remember { FocusRequester() }
    var focusSelector by remember { mutableStateOf(false) }
    LaunchedEffect(focusSelector, activePaletteName) {
        if (focusSelector && activePaletteName != null) {
            runCatching { selectorFocus.requestFocus() }
            focusSelector = false
        }
    }

    InspectorSection(
        title = "Slide palettes",
        testTag = "ciacola-doc-theme-palettes-section",
        trailing = {
            IconActionButton(
                key = AllIconsKeys.General.Add,
                contentDescription = "Add palette",
                onClick = addPalette,
                enabled = !controller.store.isReadOnly,
                modifier = Modifier.testTag("ciacola-doc-palette-add").clipDisabledFilter(),
                tooltip = { Text("Add a slide palette") },
            )
        },
    ) {
        if (activePaletteName == null || paletteSpec == null) {
            Text("This deck has no slide palettes yet.", style = inspectorBodyStyle(), color = colors.text.info)
            // The empty state carries its own creation control, not only the header's + button.
            OutlinedButton(
                onClick = {
                    addPalette()
                    focusSelector = true
                },
                enabled = !controller.store.isReadOnly,
                modifier = Modifier.testTag("ciacola-doc-palette-empty-add"),
            ) { Text("Add Palette") }
            return@InspectorSection
        }
        Row(Modifier.fillMaxWidth().height(InspectorTokens.RowHeight), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            InspectorMenuComboBox(
                labelContent = { Text(humanizeTokenKey(activePaletteName), style = inspectorBodyStyle()) },
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).focusRequester(selectorFocus).testTag("ciacola-doc-palette-selector"),
                content = {
                    for (p in paletteNames) {
                        selectableItem(selected = p == activePaletteName, onClick = { controller.selectedPaletteName = p }) {
                            Text(humanizeTokenKey(p), style = inspectorBodyStyle())
                        }
                    }
                },
            )
            OutlinedButton(
                onClick = { controller.removePalette(activePaletteName) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.testTag("ciacola-doc-palette-remove"),
            ) { Text("Remove", style = inspectorBodyStyle()) }
        }
        val themeSpec = rememberThemeSpec(controller).value
        val slots = listOf(
            "canvas" to paletteSpec.canvas,
            "ink" to paletteSpec.ink,
            "mutedInk" to paletteSpec.mutedInk,
            "accent" to paletteSpec.accent,
            "surface" to paletteSpec.surface,
            "border" to paletteSpec.border,
        )
        for ((slotName, value) in slots) {
            Row(
                modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ColorSwatch(DocumentThemeResolver.resolveColor(value?.let { slotName }, paletteSpec, themeSpec), 16.dp, tag = "ciacola-doc-palette-swatch-$slotName")
                Text(humanizeTokenKey(slotName), style = inspectorBodyStyle(), modifier = Modifier.weight(1f), maxLines = 1)
                HexField(
                    value = value.orEmpty(),
                    tag = "ciacola-doc-palette-$slotName",
                    accessibleName = "${humanizeTokenKey(slotName)} hex",
                    allowEmpty = true,
                    scopeKey = activePaletteName,
                    onCommit = { raw ->
                        val nextVal = raw.ifEmpty { null }
                        controller.updatePalette(activePaletteName) { spec ->
                            when (slotName) {
                                "canvas" -> spec.copy(canvas = nextVal)
                                "ink" -> spec.copy(ink = nextVal)
                                "mutedInk" -> spec.copy(mutedInk = nextVal)
                                "accent" -> spec.copy(accent = nextVal)
                                "surface" -> spec.copy(surface = nextVal)
                                "border" -> spec.copy(border = nextVal)
                                else -> spec
                            }
                        }
                    },
                    modifier = Modifier.width(110.dp),
                )
            }
        }
    }
}

/**
 * Standalone [EaselWindow] hosting [DocumentThemeInspectorUi] (`F7`) and the `Theme` menu bar
 * (document theme selector and the motion setting).
 */
class DocumentThemeInspectorWindow(
    controller: DocumentThemeInspectorController,
    isDarkProvider: () -> Boolean = { true },
    currentMotionModeProvider: () -> ReducedMotionMode = { ReducedMotionMode.System },
    systemReducedMotionProvider: () -> Boolean = { false },
    onSelectMotionMode: (ReducedMotionMode) -> Unit = {},
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    onPickCodeSchemeFile: (() -> Path?)? = null,
) : EaselWindow {
    // Snapshot state, so the menu and the content follow a change that
    // [rememberDocumentThemeInspectorWindow] makes once the frame is applied (#228). They compare by
    // identity: a lambda has no other equality.
    var controller: DocumentThemeInspectorController by mutableStateOf(controller, referentialEqualityPolicy())
    var isDarkProvider: () -> Boolean by mutableStateOf(isDarkProvider, referentialEqualityPolicy())
    var currentMotionModeProvider: () -> ReducedMotionMode by
        mutableStateOf(currentMotionModeProvider, referentialEqualityPolicy())
    var systemReducedMotionProvider: () -> Boolean by mutableStateOf(systemReducedMotionProvider, referentialEqualityPolicy())
    var onSelectMotionMode: (ReducedMotionMode) -> Unit by mutableStateOf(onSelectMotionMode, referentialEqualityPolicy())
    var onPickDeckFileToCopyThemes: (() -> Path?)? by mutableStateOf(onPickDeckFileToCopyThemes, referentialEqualityPolicy())
    var onPickCodeSchemeFile: (() -> Path?)? by mutableStateOf(onPickCodeSchemeFile, referentialEqualityPolicy())

    override val name: String = "Theme"
    override val initialSize: DpSize = DpSize(440.dp, 680.dp)
    override val minimumSize: DpSize = DpSize(360.dp, 460.dp)
    override var visible: Boolean by mutableStateOf(false)

    @Composable
    override fun MenuScope.Menu() {
        val themes = controller.availableThemeNames()
        val typing = LocalPendingTextEdits.current
        // The host turns theme changes off while it has no deck to change (LocalStudioCommandAvailability).
        // Motion is a Studio preference and stays on.
        val themeAllowed = LocalStudioCommandAvailability.current(StudioActions.DeckTheme)
        for (themeName in themes) {
            RadioButtonItem(
                text = themeName,
                selected = controller.activeThemeName == themeName,
                enabled = themeAllowed,
                onClick = { typing?.flushAll(); controller.selectTheme(themeName) }, // A typed colour belongs to the theme before.
            )
        }
        Separator()
        Menu("Motion") {
            val motionMode = currentMotionModeProvider()
            // The setting behind View ▸ Reduced Motion, which flips between the two "Always" choices.
            // Pause Ambient Loops is View ▸ Pause Ambient Loops; each command has one menu item.
            val sysLabel = if (systemReducedMotionProvider()) "Follow System (Reduced)" else "Follow System (Full)"
            RadioButtonItem(
                text = sysLabel,
                selected = motionMode == ReducedMotionMode.System,
                onClick = { onSelectMotionMode(ReducedMotionMode.System) },
            )
            RadioButtonItem(
                text = "Always Full Motion",
                selected = motionMode == ReducedMotionMode.Full,
                onClick = { onSelectMotionMode(ReducedMotionMode.Full) },
            )
            RadioButtonItem(
                text = "Always Reduced Motion",
                selected = motionMode == ReducedMotionMode.Reduced,
                onClick = { onSelectMotionMode(ReducedMotionMode.Reduced) },
            )
        }
        // The Theme & Palette inspector is View ▸ Deck Theme, with its keys.
    }

    @Composable
    override fun Content() {
        CiacolaJewelTheme(isDark = isDarkProvider()) {
            DocumentThemeInspectorUi(
                controller = controller,
                onPickDeckFileToCopyThemes = onPickDeckFileToCopyThemes,
                onPickCodeSchemeFile = onPickCodeSchemeFile,
            )
        }
    }
}

@Composable
fun rememberDocumentThemeInspectorWindow(
    controller: DocumentThemeInspectorController,
    isDarkProvider: () -> Boolean = { true },
    currentMotionModeProvider: () -> ReducedMotionMode = { ReducedMotionMode.System },
    systemReducedMotionProvider: () -> Boolean = { false },
    onSelectMotionMode: (ReducedMotionMode) -> Unit = {},
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    onPickCodeSchemeFile: (() -> Path?)? = null,
): DocumentThemeInspectorWindow {
    val window = remember {
        DocumentThemeInspectorWindow(
            controller = controller,
            isDarkProvider = isDarkProvider,
            currentMotionModeProvider = currentMotionModeProvider,
            systemReducedMotionProvider = systemReducedMotionProvider,
            onSelectMotionMode = onSelectMotionMode,
            onPickDeckFileToCopyThemes = onPickDeckFileToCopyThemes,
            onPickCodeSchemeFile = onPickCodeSchemeFile,
        )
    }
    // The fields change once the frame is applied, never while composing (#228).
    ApplyChangedArguments {
        write(controller) { window.controller = it }
        write(isDarkProvider) { window.isDarkProvider = it }
        write(currentMotionModeProvider) { window.currentMotionModeProvider = it }
        write(systemReducedMotionProvider) { window.systemReducedMotionProvider = it }
        write(onSelectMotionMode) { window.onSelectMotionMode = it }
        write(onPickDeckFileToCopyThemes) { window.onPickDeckFileToCopyThemes = it }
        write(onPickCodeSchemeFile) { window.onPickCodeSchemeFile = it }
    }
    return window
}

/** Which header controls the Deck Theme dialog shows for the deck's theme set. */
internal data class ThemeHeaderVisibility(
    val showSelector: Boolean,
    val showBasePreset: Boolean,
    val showPreviewSwitch: Boolean = false,
)

/**
 * A one-option `Theme` dropdown is noise, so it only appears with 2+ themes. The `Base [Dark | Light]`
 * preset row appears for single-theme decks and for custom-named themes (the `dark` / `light` pair
 * already encodes its base in the selector).
 *
 * A deck with one dark and one light theme ([hasPreviewPair]) gets the `Theme [Dark | Light]` switch
 * instead of both: it picks the theme to edit and flips the stage preview with it.
 */
internal fun themeHeaderVisibility(
    themeNames: List<String>,
    activeThemeName: String,
    hasPreviewPair: Boolean = false,
): ThemeHeaderVisibility =
    if (hasPreviewPair) {
        ThemeHeaderVisibility(showSelector = false, showBasePreset = false, showPreviewSwitch = true)
    } else {
        ThemeHeaderVisibility(
            showSelector = themeNames.size > 1,
            showBasePreset = themeNames.size <= 1 || activeThemeName.lowercase() !in setOf("dark", "light"),
        )
    }

/** The two choices of the Light/Dark preview switch. */
internal enum class ThemePreviewMode(val label: String) {
    Dark("Dark"),
    Light("Light"),
}

/**
 * `Theme [Dark | Light]`: a Jewel segmented control that picks which of the deck's two themes the
 * dialog edits. The stage shows the active theme, so the switch also flips the stage preview, and
 * neither theme is edited blind.
 */
@Composable
private fun ThemePreviewSwitch(controller: DocumentThemeInspectorController, light: Boolean) {
    val typing = LocalPendingTextEdits.current
    Row(
        modifier = Modifier.height(InspectorTokens.RowHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Theme", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor())
        InspectorChoiceControl(
            options = ThemePreviewMode.entries,
            selected = if (light) ThemePreviewMode.Light else ThemePreviewMode.Dark,
            label = { it.label },
            onSelect = {
                typing?.flushAll() // A segment takes no focus, so a typed colour is still unsaved. It belongs to this theme.
                controller.selectPreview(light = it == ThemePreviewMode.Light)
            },
            // Switching the previewed theme is not an edit, so it works in a read-only deck too.
            enabled = true,
            controlTag = "ciacola-doc-theme-preview",
            tag = { "ciacola-doc-theme-preview-${it.name.lowercase()}" },
            tooltip = { "Edit the ${it.label} theme and show it on the stage" },
            tagSegmentsForWindowTests = true,
            // Sized for the 24dp row, so the labels are not cut.
            segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
            textStyle = inspectorBodyStyle(),
            modifier = Modifier.width(160.dp),
        )
    }
}
