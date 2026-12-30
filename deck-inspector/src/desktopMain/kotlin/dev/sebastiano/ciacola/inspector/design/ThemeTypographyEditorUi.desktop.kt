package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.ResolvedTypographyStyle
import dev.sebastiano.ciacola.inspector.element.FontAxisSliders
import dev.sebastiano.ciacola.ui.CompactSliderRow
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.fontFamilyItems
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.simpleListItemStyle

/** Width of the label column in the Type role editor. */
private val TypeLabelWidth = 81.dp

/** The font pickers' entry that opens the Browse Google Fonts sheet. */
const val BROWSE_GOOGLE_FONTS_LABEL: String = "Browse Google Fonts…"

/** Weights offered by the Type role editor when the role's face has no variable `wght` axis. */
private val TYPE_WEIGHT_CHOICES = listOf(300, 400, 500, 600, 700, 800, 900)

/** A role's family, size and weight in one short line, such as `Inter · 60 · 600`. */
internal fun typeRoleSummary(style: ResolvedTypographyStyle): String =
    "${style.font} · ${formatTypeSize(style.size)} · ${style.weight}"

/** The font that [role] sets itself or takes from the role it inherits from, or `null` for the preset's font. */
private fun setRoleFont(role: String, themeSpec: DeckThemeSpec): String? =
    themeSpec.typography.forStyle(role)?.font ?: DocumentThemeResolver.inheritedFontRole(role)?.let { themeSpec.typography.forStyle(it)?.font }

/** Whether the face [font] has the Weight axis slider, in place of the weight picker. */
private fun FontAxisCatalog.hasWeightSlider(font: String?, italic: Boolean): Boolean =
    FontAxes.editableAxes(axesFor(font, italic)).any { it.tag == FontAxes.WEIGHT }

/** The style of [role] for the role list, with the weight that the editor shows: the Weight axis of a variable face wins. */
private fun listedRoleStyle(role: String, themeSpec: DeckThemeSpec, catalog: FontAxisCatalog): ResolvedTypographyStyle {
    val style = themeRoleStyle(role, themeSpec)
    if (!catalog.hasWeightSlider(setRoleFont(role, themeSpec), style.italic)) return style
    val weight = DocumentThemeResolver.resolveTypographyAxes(role, themeSpec)[FontAxes.WEIGHT] ?: return style
    return style.copy(weight = weight.roundToInt())
}

/**
 * A type size as the Type tab shows it, in the role list and in the editor alike: a whole number
 * without a decimal (`60`), else one decimal (`60.5`, the editor's half-point steps).
 */
internal fun formatTypeSize(size: Double): String =
    if (size % 1.0 == 0.0) size.toLong().toString() else String.format(java.util.Locale.US, "%.1f", size)

/**
 * The Type tab: a list of every typography role with its family, size and weight, then an editor
 * for the selected role (family, size, weight, italic and the face's variable axes). A dot marks a
 * role or a value that differs from what the role inherits; clicking it resets that role or value.
 */
@Composable
internal fun ThemeTypographyEditorSection(
    controller: DocumentThemeInspectorController,
    themeSpec: DeckThemeSpec,
) {
    val modifiedRoles = remember(themeSpec) { modifiedTypographyRoles(themeSpec) }
    ThemeTypeRoleList(controller, themeSpec, modifiedRoles)
    ThemeTypeRoleEditor(controller, themeSpec, modifiedRoles)
    ThemeDeckFontsSection(controller)
}

/**
 * Every role in one list. The list is one Tab stop: the arrow keys move the selection, as in a
 * Jewel list, and the role editor below follows it.
 */
@Composable
private fun ThemeTypeRoleList(
    controller: DocumentThemeInspectorController,
    themeSpec: DeckThemeSpec,
    modifiedRoles: Set<String>,
) {
    val roles = DOCUMENT_TYPOGRAPHY_ROLES
    val selectedRole = controller.selectedTypographyRole
    val roving = rememberRovingFocusState()
    val ringColor = rememberAccessibleFocusRingColor()
    val listStyle = JewelTheme.simpleListItemStyle
    val readOnly = controller.store.isReadOnly
    val latestController by rememberUpdatedState(controller)
    val fonts by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.store.document.fonts } }
    val catalog = controller.fontAxisCatalog
    // The selection follows the keyboard highlight while the list has focus.
    LaunchedEffect(roving) {
        snapshotFlow { if (roving.hasFocus) roving.current else -1 }
            .collect { index -> roles.getOrNull(index)?.let { latestController.selectedTypographyRole = it } }
    }

    InspectorSection(title = "Type roles", testTag = "ciacola-doc-theme-type-roles-section") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rovingFocusGroup(
                    state = roving,
                    count = roles.size,
                    // One role per row: Up and Down move through the list, Left and Right do nothing.
                    columns = 1,
                    name = "Type roles",
                    startIndex = { roles.indexOf(controller.selectedTypographyRole) },
                    itemLabel = { humanizeTokenKey(roles[it]) },
                ) { index, _ -> controller.selectedTypographyRole = roles[index] }
                .testTag("ciacola-doc-theme-type-roles"),
        ) {
            for ((index, role) in roles.withIndex()) {
                val selected = role == selectedRole
                val itemState = ListItemState(isSelected = selected, isActive = roving.hasFocus)
                val resolved = remember(themeSpec, role, fonts, catalog) { listedRoleStyle(role, themeSpec, catalog) }
                val shape = RoundedCornerShape(listStyle.metrics.selectionBackgroundCornerSize)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(InspectorTokens.RowHeight)
                        .background(listStyle.colors.backgroundFor(itemState).value, shape)
                        .rovingFocusItem(roving, index, ringColor)
                        .clickable(interactionSource = null, indication = null, role = Role.Button) {
                            roving.current = index
                            controller.selectedTypographyRole = role
                        }
                        .semantics { this.selected = selected }
                        .padding(end = 4.dp)
                        .testTag("ciacola-doc-theme-type-role-$role"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModifiedDot(
                        modified = role in modifiedRoles,
                        label = humanizeTokenKey(role),
                        tag = "ciacola-doc-theme-type-role-reset-$role",
                        onReset = if (readOnly) null else ({ controller.resetTypographyRole(role) }),
                    )
                    val content = listStyle.colors.contentFor(itemState).value
                    Text(
                        text = humanizeTokenKey(role),
                        style = inspectorBodyStyle(),
                        color = content,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = typeRoleSummary(resolved),
                        style = inspectorBodyStyle(),
                        color = if (selected) content else JewelTheme.globalColors.text.info,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ciacola-doc-theme-type-role-summary-$role"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThemeTypeRoleEditor(
    controller: DocumentThemeInspectorController,
    themeSpec: DeckThemeSpec,
    modifiedRoles: Set<String>,
) {
    val fonts by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.store.document.fonts } }
    val role = controller.selectedTypographyRole
    val resolved = themeRoleStyle(role, themeSpec)
    val base = remember(themeSpec, role) { inheritedRoleStyle(role, themeSpec) }
    val roleOverride = themeSpec.typography.forStyle(role)
    // Compact code draws with the font of the Code role until it has its own.
    val fontSource = DocumentThemeResolver.inheritedFontRole(role)?.takeIf { themeSpec.typography.forStyle(it)?.font != null }
    val roleFont = setRoleFont(role, themeSpec)
    val writable = !controller.store.isReadOnly

    InspectorSection(
        title = humanizeTokenKey(role),
        testTag = "ciacola-doc-theme-typography-section",
        trailing = {
            if (role in modifiedRoles) {
                IconActionButton(
                    key = AllIconsKeys.General.Reset,
                    contentDescription = "Reset role",
                    onClick = { controller.resetTypographyRole(role) },
                    enabled = writable,
                    modifier = Modifier.testTag("ciacola-doc-theme-typo-reset").clipDisabledFilter(),
                    tooltip = { Text("Reset this role to the theme's defaults") },
                )
            }
        },
    ) {
        val declaredFamilies = remember(fonts) { DeckFontFamilyChoices.declaredFamilies(fonts) }
        val sheets = controller.fontSheets.takeIf { writable }
        Row(Modifier.fillMaxWidth().height(InspectorTokens.RowHeight), verticalAlignment = Alignment.CenterVertically) {
            ModifiedDot(
                modified = resolved.font != base.font,
                label = "Font",
                tag = "ciacola-doc-theme-typo-family-reset",
                onReset = if (writable) ({ controller.setTypographyFamily(role, null) }) else null,
            )
            Text("Font", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(TypeLabelWidth - 6.dp).padding(start = 6.dp))
            InspectorMenuComboBox(
                labelContent = { Text(resolved.font, style = inspectorBodyStyle(), maxLines = 1, modifier = Modifier.testTag("ciacola-doc-theme-typo-family-label")) },
                enabled = writable,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-theme-typo-family"),
                content = {
                    fontFamilyItems(
                        defaultLabel = if (fontSource != null) "${base.font} (from ${humanizeTokenKey(fontSource)})" else "${base.font} (default)",
                        current = roleOverride?.font,
                        declaredFamilies = declaredFamilies,
                        onPick = { family, source ->
                            val declare = if (source == FontFamilySource.BuiltIn && family != null) DeckFontFamilyChoices.builtInDeclarations(family) else emptyList()
                            controller.setTypographyFamily(role, family, declare)
                        },
                        tagPrefix = "ciacola-doc-theme-typo-family-item",
                        onBrowseGoogleFonts = sheets?.let { { it.browseGoogleFonts(controller.fontSheetTarget(role)) } },
                        browseGoogleFontsLabel = BROWSE_GOOGLE_FONTS_LABEL,
                        onPairFonts = sheets?.let { { it.pairFonts(controller.fontSheetTarget(role)) } },
                    )
                },
            )
        }
        // Compare against the CURRENT resolved size (no stale dedupe state across undo or theme switches).
        val latestSize by rememberUpdatedState(resolved.size)
        CompactSliderRow(
            label = "Size",
            value = resolved.size.toFloat().coerceIn(10f, 240f),
            valueRange = 10f..240f,
            valueText = formatTypeSize(resolved.size),
            tagPrefix = "doc-theme-typo-size",
            editTarget = controller.activeThemeName to role,
            modified = resolved.size != base.size,
            onReset = if (writable) ({ controller.updateTypographyRole(role) { it.copy(size = null) } }) else null,
            onGestureStart = { controller.beginGesture("Adjust typography $role size") },
            onChange = { raw ->
                val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(10.0, 240.0)
                if (snapped != latestSize) {
                    controller.updateTypographyRole(role, useActiveGesture = true) { it.copy(size = snapped) }
                }
            },
            onGestureEnd = { controller.commitGesture() },
        )
        val roleAxes = remember(roleFont, resolved.italic, fonts) {
            controller.fontAxisCatalog.axesFor(roleFont, resolved.italic)
        }
        // A face with a variable `wght` axis gets the Weight axis slider instead of the picker.
        if (FontAxes.editableAxes(roleAxes).none { it.tag == "wght" }) {
            Row(Modifier.fillMaxWidth().height(InspectorTokens.RowHeight), verticalAlignment = Alignment.CenterVertically) {
                ModifiedDot(
                    modified = resolved.weight != base.weight,
                    label = "Weight",
                    tag = "ciacola-doc-theme-typo-weight-reset",
                    onReset = if (writable) ({ controller.updateTypographyRole(role) { it.copy(weight = null) } }) else null,
                )
                Text("Weight", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(TypeLabelWidth - 6.dp).padding(start = 6.dp))
                InspectorMenuComboBox(
                    labelContent = { Text("${resolved.weight}", style = inspectorBodyStyle()) },
                    enabled = writable,
                    modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-theme-typo-weight"),
                    content = {
                        for (w in TYPE_WEIGHT_CHOICES) {
                            // A `wght` left from an earlier font would win over this weight in the next variable font.
                            val pick = { controller.updateTypographyRole(role) { it.copy(weight = w, axes = it.axes - FontAxes.WEIGHT) } }
                            selectableItem(selected = resolved.weight == w, onClick = { pick() }) {
                                Text("$w", style = inspectorBodyStyle())
                            }
                        }
                    },
                )
            }
        }
        Row(
            modifier = Modifier.testTag("ciacola-doc-theme-typo-italic"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CheckboxRow(
                text = "Italic",
                checked = resolved.italic,
                onCheckedChange = { checked -> controller.updateTypographyRole(role) { it.copy(italic = checked) } },
                enabled = writable,
                textStyle = inspectorBodyStyle(),
            )
        }
        // Only the axes the role's face declares in `fvar`; static fonts show none.
        val ownAxes = roleOverride?.axes.orEmpty()
        FontAxisSliders(
            axes = roleAxes,
            // Without an explicit `wght`, the weight picks the instance, so show that.
            values = mapOf("wght" to resolved.weight.toDouble()) + DocumentThemeResolver.resolveTypographyAxes(role, themeSpec),
            // The Weight slider stands in for the picker, so it also shows and resets the role's own `weight`.
            modifiedTags = if (roleOverride?.weight != null) ownAxes.keys + FontAxes.WEIGHT else ownAxes.keys,
            tagPrefix = "doc-theme-typo",
            editTarget = controller.activeThemeName to role,
            onGestureStart = { _, label -> controller.beginGesture("Adjust typography $role $label") },
            onChange = { tag, value ->
                controller.updateTypographyRole(role, useActiveGesture = true) { it.copy(axes = it.axes + (tag to value)) }
            },
            onGestureEnd = { controller.commitGesture() },
            onReset = { tag ->
                controller.updateTypographyRole(role) {
                    it.copy(axes = it.axes - tag, weight = if (tag == FontAxes.WEIGHT) null else it.weight)
                }
            },
        )
    }
}
