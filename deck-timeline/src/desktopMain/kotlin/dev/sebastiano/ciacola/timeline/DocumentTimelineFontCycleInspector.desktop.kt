@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorPickerButton
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * Edits of the Font cycle effect's `fonts` argument: an ordered list of font families, stored as
 * one comma-separated string (`"Fraunces, Inter"`). The order is the cycle order.
 *
 * Every edit that picks a family only accepts a family the deck declares. A stored family the deck
 * does not declare stays in the list until the author removes it, but no edit writes a new one.
 */
internal object FontCycleEdits {
    /** The argument that holds the families. */
    const val ARG: String = "fonts"

    /** Whether [build] uses the Font cycle effect. */
    fun appliesTo(build: Build): Boolean = DocumentTimelineAxisEdits.effectOf(build) == MotionPresetDeclarations.FONT_CYCLE

    /** The trimmed, non-blank families in [raw], in order. */
    fun parse(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** The stored text for [families]. */
    fun serialize(families: List<String>): String = families.joinToString(", ")

    /** The families [build] cycles through. */
    fun familiesOf(build: Build): List<String> {
        val raw = (BuildEffectEdits.argsOf(build)[ARG] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return parse(raw)
    }

    /** [build] with its families set to [families]; an empty list removes the argument. */
    fun withFamilies(build: Build, families: List<String>): Build =
        BuildEffectEdits.withArg(build, ARG, if (families.isEmpty()) null else JsonPrimitive(serialize(families)))

    /** Whether [family] names a font the deck declares, matched as the deck's font resolver matches names. */
    fun isDeclared(family: String, declared: List<String>): Boolean = DeckFontFamilyChoices.isDeclared(family, declared)

    private fun List<String>.holds(family: String): Boolean = any { DeckFontFamilyChoices.sameFamily(it, family) }

    /** The declared families that [families] does not hold yet, in declaration order. */
    fun addable(declared: List<String>, families: List<String>): List<String> =
        DeckFontFamilyChoices.choices(declared).filter { !families.holds(it) }

    /**
     * The choices of the picker for the entry at [index]: the declared families that no other entry
     * holds, plus the entry's own family when the deck does not declare it, so the picker still
     * shows it.
     */
    fun choicesFor(declared: List<String>, families: List<String>, index: Int): List<String> {
        val own = families.getOrNull(index) ?: return emptyList()
        val others = families.filterIndexed { i, _ -> i != index }
        val current = if (isDeclared(own, declared)) emptyList() else listOf(own)
        return DeckFontFamilyChoices.choices(declared, current).filter { !others.holds(it) }
    }

    /** [families] with [family] at the end; unchanged when the deck does not declare it or the list holds it. */
    fun add(families: List<String>, family: String, declared: List<String>): List<String> =
        if (family !in declared || families.holds(family)) families else families + family

    /** [families] with the entry at [index] set to [family]; unchanged for an undeclared or repeated family. */
    fun replace(families: List<String>, index: Int, family: String, declared: List<String>): List<String> {
        if (index !in families.indices || family !in declared) return families
        if (families.filterIndexed { i, _ -> i != index }.holds(family)) return families
        return families.toMutableList().also { it[index] = family }
    }

    /** [families] without the entry at [index]. */
    fun remove(families: List<String>, index: Int): List<String> =
        if (index !in families.indices) families else families.filterIndexed { i, _ -> i != index }

    /** [families] with the entry at [index] moved by [delta] places; unchanged when it would leave the list. */
    fun move(families: List<String>, index: Int, delta: Int): List<String> {
        val target = index + delta
        if (delta == 0 || index !in families.indices || target !in families.indices) return families
        return families.toMutableList().also { it.add(target, it.removeAt(index)) }
    }
}

/**
 * The keyboard grid of the Font cycle list: one row per family, with [COLUMNS] cells each (the
 * family picker, Move up, Move down and Remove). The whole list is one Tab stop; the arrow keys
 * move between cells and skip the ones that are disabled.
 */
internal object FontCycleGrid {
    const val PICKER: Int = 0
    const val UP: Int = 1
    const val DOWN: Int = 2
    const val REMOVE: Int = 3
    const val COLUMNS: Int = 4

    fun cell(row: Int, column: Int): Int = row * COLUMNS + column

    /** Whether the cell at [index] of a list of [rows] families can be used. */
    fun isCellEnabled(index: Int, rows: Int): Boolean {
        val row = index / COLUMNS
        if (row !in 0 until rows) return false
        return when (index % COLUMNS) {
            UP -> row > 0
            DOWN -> row < rows - 1
            else -> true
        }
    }

    /** The cell the keyboard lands on after the family at [row] is removed, or `null` when the list is empty. */
    fun afterRemove(row: Int, rowsLeft: Int): Int? =
        if (rowsLeft <= 0) null else cell(row.coerceAtMost(rowsLeft - 1), PICKER)

    /** The cell the keyboard lands on after the family at [row] moves by [delta]: the same button, or its picker when that button is now disabled. */
    fun afterMove(row: Int, column: Int, delta: Int, rows: Int): Int {
        val target = (row + delta).coerceIn(0, (rows - 1).coerceAtLeast(0))
        val same = cell(target, column)
        return if (isCellEnabled(same, rows)) same else cell(target, PICKER)
    }
}

/**
 * `Font cycle` section of the Animate inspector for a Font cycle build: one row per font family,
 * in cycle order. Each row picks its family from the deck's declared fonts, and can move up, move
 * down or be removed. The rows are one Tab stop ([FontCycleGrid]); the Add font family picker below
 * them is the next Tab stop and adds a declared family at the end. Each change is one undo step.
 */
@Composable
internal fun BuildFontCycleInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    val doc = controller.store.document
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) ?: return
    if (!FontCycleEdits.appliesTo(build)) return
    val families = FontCycleEdits.familiesOf(build)
    val declared = DeckFontFamilyChoices.declaredFamilies(doc.fonts)
    val enabled = !controller.store.isReadOnly && LocalInspectorEnabled.current
    val roving = rememberRovingFocusState()
    val ringColor = rememberAccessibleFocusRingColor()
    val listFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }
    var openPicker by remember { mutableStateOf(-1) }
    // A focus move asked for by an edit, done after the edit's frame is applied.
    var pendingFocus by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(pendingFocus, families.size) {
        val target = pendingFocus ?: return@LaunchedEffect
        pendingFocus = null
        runCatching { target.requestFocus() }
    }

    fun commit(label: String, next: List<String>): Boolean {
        if (next == families) return false
        controller.applyDocumentMutation(label, useActiveGesture = false) { d ->
            DocumentTimelineAxisEdits.updateBuild(d, ref.slideId, ref.nodeId, ref.buildIndex) { FontCycleEdits.withFamilies(it, next) }
        }
        return true
    }

    fun move(row: Int, column: Int, delta: Int) {
        val family = families[row]
        val direction = if (delta < 0) "up" else "down"
        if (commit("Move font family “$family” $direction", FontCycleEdits.move(families, row, delta))) {
            roving.current = FontCycleGrid.afterMove(row, column, delta, families.size)
        }
    }

    fun remove(row: Int) {
        val family = families[row]
        if (!commit("Remove font family “$family”", FontCycleEdits.remove(families, row))) return
        // The keyboard goes to the neighbouring row, or to Add font family when the list is now empty.
        val next = FontCycleGrid.afterRemove(row, families.size - 1)
        if (next != null) roving.current = next
        pendingFocus = if (next != null) listFocus else addFocus
    }

    InspectorSection(title = "Font cycle", testTag = "ciacola-animate-section-track-font-cycle") {
        if (families.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(listFocus)
                    .rovingFocusGroup(
                        state = roving,
                        count = families.size * FontCycleGrid.COLUMNS,
                        name = "Font cycle fonts",
                        columns = FontCycleGrid.COLUMNS,
                        enabled = enabled,
                        isItemEnabled = { FontCycleGrid.isCellEnabled(it, families.size) },
                        itemLabel = { index -> fontCycleCellLabel(families, index) },
                    ) { index, _ ->
                        val row = index / FontCycleGrid.COLUMNS
                        when (val column = index % FontCycleGrid.COLUMNS) {
                            FontCycleGrid.PICKER -> openPicker = row
                            FontCycleGrid.UP -> move(row, column, -1)
                            FontCycleGrid.DOWN -> move(row, column, 1)
                            FontCycleGrid.REMOVE -> remove(row)
                        }
                    }
                    .testTag("ciacola-track-font-cycle-list"),
            ) {
                families.forEachIndexed { index, family ->
                    FontCycleEntryRow(
                        index = index,
                        count = families.size,
                        family = family,
                        isDeclared = FontCycleEdits.isDeclared(family, declared),
                        choices = FontCycleEdits.choicesFor(declared, families, index),
                        enabled = enabled,
                        roving = roving,
                        ringColor = ringColor,
                        pickerOpen = openPicker == index,
                        onPickerOpenChange = { open -> openPicker = if (open) index else -1 },
                        onChange = { picked ->
                            openPicker = -1
                            commit("Change font family to “$picked”", FontCycleEdits.replace(families, index, picked, declared))
                        },
                        onMove = { column, delta -> move(index, column, delta) },
                        onRemove = { remove(index) },
                    )
                }
            }
        }
        val addable = FontCycleEdits.addable(declared, families)
        InspectorRow(if (families.isEmpty()) "Fonts" else "", labelStyle = studioLabelStyle()) {
            InspectorMenuComboBox(
                labelContent = {
                    Text(
                        "Add font family",
                        style = studioLabelStyle(),
                        color = JewelTheme.globalColors.text.info,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                enabled = enabled && addable.isNotEmpty(),
                modifier = Modifier.weight(1f).focusRequester(addFocus).testTag("ciacola-track-font-cycle-add"),
                content = {
                    for (family in addable) {
                        selectableItem(
                            selected = false,
                            onClick = { commit("Add font family “$family”", FontCycleEdits.add(families, family, declared)) },
                        ) {
                            Text(family, style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-track-font-cycle-add-$family"))
                        }
                    }
                },
            )
        }
        Text(
            text = fontCycleCaption(families, declared, addable),
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
            modifier = Modifier.testTag("ciacola-track-font-cycle-caption"),
        )
    }
}

/** What a screen reader says for the cell at [index] of the Font cycle list, such as "Move Inter up". */
internal fun fontCycleCellLabel(families: List<String>, index: Int): String {
    val family = families.getOrNull(index / FontCycleGrid.COLUMNS) ?: return ""
    return when (index % FontCycleGrid.COLUMNS) {
        FontCycleGrid.PICKER -> "Font ${index / FontCycleGrid.COLUMNS + 1}, $family"
        FontCycleGrid.UP -> "Move $family up"
        FontCycleGrid.DOWN -> "Move $family down"
        else -> "Remove $family"
    }
}

/** The help line under the Font cycle list. */
internal fun fontCycleCaption(families: List<String>, declared: List<String>, addable: List<String>): String = when {
    declared.isEmpty() -> "This deck declares no fonts. Declare fonts in the deck to pick them here."
    families.isEmpty() -> "Pick the fonts that the text cycles through, in order."
    families.any { !FontCycleEdits.isDeclared(it, declared) } -> "A font that the deck does not declare draws in the text's own font. Remove it or pick a declared font."
    addable.isEmpty() -> "The text cycles through every font the deck declares, in this order."
    else -> "The text cycles through these fonts, in this order."
}

/** One family of the list: each control is a cell of the list's keyboard grid, never a Tab stop of its own. */
@Composable
private fun FontCycleEntryRow(
    index: Int,
    count: Int,
    family: String,
    isDeclared: Boolean,
    choices: List<String>,
    enabled: Boolean,
    roving: RovingFocusState,
    ringColor: Color,
    pickerOpen: Boolean,
    onPickerOpenChange: (Boolean) -> Unit,
    onChange: (String) -> Unit,
    onMove: (column: Int, delta: Int) -> Unit,
    onRemove: () -> Unit,
) {
    val tag = "ciacola-track-font-cycle-$index"
    fun cellModifier(column: Int) = Modifier.rovingFocusItem(roving, FontCycleGrid.cell(index, column), ringColor)
    InspectorRow("Font ${index + 1}", labelStyle = studioLabelStyle(), modifier = Modifier.testTag(tag)) {
        Box(Modifier.weight(1f)) {
            InspectorPickerButton(
                onClick = {
                    roving.current = FontCycleGrid.cell(index, FontCycleGrid.PICKER)
                    onPickerOpenChange(!pickerOpen)
                },
                enabled = enabled,
                contentDescription = "Font ${index + 1}: $family",
                modifier = cellModifier(FontCycleGrid.PICKER).fillMaxWidth().testTag("$tag-family"),
            ) {
                // The label takes the room before the chevron; the name shortens before the marker does.
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        family,
                        style = studioLabelStyle(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag("$tag-label"),
                    )
                    if (!isDeclared) {
                        Text(
                            "Not declared",
                            style = studioCaptionStyle(),
                            color = JewelTheme.globalColors.text.info,
                            maxLines = 1,
                            modifier = Modifier.testTag("$tag-undeclared"),
                        )
                    }
                }
            }
            if (pickerOpen) {
                PopupMenu(
                    onDismissRequest = {
                        onPickerOpenChange(false)
                        true
                    },
                    horizontalAlignment = Alignment.Start,
                    popupProperties = PopupProperties(focusable = true),
                    modifier = Modifier.testTag("$tag-popup"),
                ) {
                    for (choice in choices) {
                        selectableItem(
                            selected = DeckFontFamilyChoices.sameFamily(choice, family),
                            // Only a declared family is written; the current value is shown, not picked again.
                            enabled = !DeckFontFamilyChoices.sameFamily(choice, family),
                            onClick = { onChange(choice) },
                        ) {
                            Text(choice, style = studioLabelStyle(), modifier = Modifier.testTag("$tag-choice-$choice"))
                        }
                    }
                }
            }
        }
        IconActionButton(
            key = AllIconsKeys.Actions.MoveUp,
            contentDescription = "Move $family up",
            enabled = enabled && index > 0,
            onClick = { onMove(FontCycleGrid.UP, -1) },
            modifier = cellModifier(FontCycleGrid.UP).size(24.dp).testTag("$tag-up"),
            tooltip = { Text("Move up") },
        )
        IconActionButton(
            key = AllIconsKeys.Actions.MoveDown,
            contentDescription = "Move $family down",
            enabled = enabled && index < count - 1,
            onClick = { onMove(FontCycleGrid.DOWN, 1) },
            modifier = cellModifier(FontCycleGrid.DOWN).size(24.dp).testTag("$tag-down"),
            tooltip = { Text("Move down") },
        )
        IconActionButton(
            key = AllIconsKeys.General.Remove,
            contentDescription = "Remove $family",
            enabled = enabled,
            onClick = onRemove,
            modifier = cellModifier(FontCycleGrid.REMOVE).size(24.dp).testTag("$tag-remove"),
            tooltip = { Text("Remove font family") },
        )
    }
}
