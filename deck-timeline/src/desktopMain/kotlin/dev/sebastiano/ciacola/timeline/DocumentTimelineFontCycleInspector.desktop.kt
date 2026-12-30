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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontRename
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorPickerButton
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.fontFamilyItems
import dev.sebastiano.ciacola.ui.rememberInstalledFontFamilies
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
 * A family picked from outside the deck (a built-in or an installed family) is declared in the
 * deck in the same undo step as the list edit ([applyTo]). A stored family the deck does not
 * declare stays in the list until the author removes or replaces it, but no edit writes a new one.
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

    /**
     * [family] as the list can hold it: without commas, which separate the families. The font resolver
     * ignores punctuation, so the name still finds the same font.
     */
    fun listName(family: String): String = family.replace(",", "").trim()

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

    /** One family of a list: its name, and how many equal names come before it. It stays the same when the list changes around it. */
    data class Entry(val family: String, val repeat: Int = 0)

    /** The [Entry] of each of [families], in order. */
    fun entriesOf(families: List<String>): List<Entry> =
        families.mapIndexed { index, family -> Entry(family, repeat = families.take(index).count { it == family }) }

    /** The families of [families] other than the entry at [index]: a picker disables these. */
    fun others(families: List<String>, index: Int): List<String> = families.filterIndexed { i, _ -> i != index }

    /** [families] with [family] at the end; unchanged when the list holds it already. */
    fun add(families: List<String>, family: String): List<String> =
        if (family.isBlank() || families.holds(family)) families else families + family

    /** [families] with the entry at [index] set to [family]; unchanged when another entry holds it. */
    fun replace(families: List<String>, index: Int, family: String): List<String> {
        if (index !in families.indices || family.isBlank()) return families
        if (others(families, index).holds(family)) return families
        return families.toMutableList().also { it[index] = family }
    }

    /**
     * [doc] with the families of the build at [buildIndex] set to [families]. When [picked] comes
     * from outside the deck ([source]), its declarations join the deck's fonts too, so the whole
     * edit is one undo step. A [picked] name with a comma is written as its [listName], and the deck
     * then declares the family under that name, because it checks font names exactly.
     */
    fun applyTo(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        families: List<String>,
        picked: String? = null,
        source: FontFamilySource = FontFamilySource.Deck,
    ): DeckDocument {
        val name = picked?.let(::listName)
        val renamed = if (picked == null || name == null || name == picked) doc else withFamilyNamed(doc, picked, name)
        val declared = if (name == null) renamed else renamed.copy(fonts = renamed.fonts + DeckFontFamilyChoices.declarationsFor(name, source, renamed.fonts))
        val listed = if (name == null) families else families.map { if (it == picked) name else it }
        return DocumentTimelineAxisEdits.updateBuild(declared, slideId, nodeId, buildIndex) { withFamilies(it, listed) }
    }

    /** [doc] with the declared [family] called [name] in its declarations and everywhere it is used; unchanged when the deck has [name] already. */
    private fun withFamilyNamed(doc: DeckDocument, family: String, name: String): DeckDocument {
        if (doc.fonts.none { it.family == family } || doc.fonts.any { it.family == name }) return doc
        val fonts = doc.fonts.map { if (it.family == family) it.copy(family = name) else it }
        return DeckFontRename.apply(doc.copy(fonts = fonts)) { if (it == family) name else it }
    }

    /**
     * [doc] with the families of the build at [buildIndex] replaced by [change] of the families the
     * build holds in [doc]. A Google Fonts family is added this way, because the document can change
     * while the family downloads.
     */
    fun updateFamilies(doc: DeckDocument, slideId: String, nodeId: String, buildIndex: Int, change: (List<String>) -> List<String>): DeckDocument =
        DocumentTimelineAxisEdits.updateBuild(doc, slideId, nodeId, buildIndex) { withFamilies(it, change(familiesOf(it))) }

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
 * in cycle order. Each row picks its family from the shared font picker ([fontFamilyItems]), and
 * can move up, move down or be removed. The rows are one Tab stop ([FontCycleGrid]); the Add font
 * family picker below them is the next Tab stop and adds a family at the end. A built-in or
 * installed family is declared in the deck by the same edit. Each change is one undo step.
 *
 * With [DocumentTimelineController.googleFonts] set, every picker also offers Search Google Fonts:
 * a family picked there is downloaded when needed, copied into the deck's assets folder, declared,
 * and added to (or put in) the list, all in one undo step ([GoogleFontsBrowserPopup]).
 */
@Composable
internal fun BuildFontCycleInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The Animate inspector keeps this section when the selection moves to a build of the same kind.
    key(ref.slideId, ref.nodeId, ref.buildIndex) { FontCycleSection(controller, ref) }
}

@Composable
private fun FontCycleSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
) {
    // The node without its builds' delays, and the declared families in a derived read, so a bar
    // drag recomposes nothing here.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) ?: return
    if (!FontCycleEdits.appliesTo(build)) return
    val families = FontCycleEdits.familiesOf(build)
    val entries = FontCycleEdits.entriesOf(families)
    val declared by remember(controller) { derivedStateOf { DeckFontFamilyChoices.declaredFamilies(controller.store.document.fonts) } }
    val installed = rememberInstalledFontFamilies()
    val enabled = !controller.store.isReadOnly && LocalInspectorEnabled.current
    val roving = rememberRovingFocusState()
    val ringColor = rememberAccessibleFocusRingColor()
    val listFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }
    var openPicker by remember { mutableStateOf<FontCycleEdits.Entry?>(null) }
    // The picker whose Google Fonts search is open: a row's entry, GOOGLE_ADD for Add font family, or
    // null. An entry and not a row index, because the list can change while a family downloads.
    var googleTarget by remember { mutableStateOf<FontCycleEdits.Entry?>(null) }
    // A picker and a search close with their row, and stay closed when an undo brings the row back.
    LaunchedEffect(families) {
        if (openPicker !in entries) openPicker = null
        if (googleTarget != GOOGLE_ADD && googleTarget !in entries) googleTarget = null
    }
    val googleFonts = controller.googleFonts?.takeIf { enabled }
    // A focus move asked for by an edit, done after the edit's frame is applied.
    var pendingFocus by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(pendingFocus, families.size) {
        val target = pendingFocus ?: return@LaunchedEffect
        pendingFocus = null
        runCatching { target.requestFocus() }
    }

    fun commit(label: String, next: List<String>, picked: String? = null, source: FontFamilySource = FontFamilySource.Deck): Boolean {
        if (next == families) return false
        controller.applyDocumentMutation(label, useActiveGesture = false) { d ->
            FontCycleEdits.applyTo(d, ref.slideId, ref.nodeId, ref.buildIndex, next, picked, source)
        }
        return true
    }

    // Declares the downloaded family and puts it in the list in one edit, so one undo removes both.
    fun addGoogleFamily(prepared: PreparedGoogleFontFamily, target: FontCycleEdits.Entry) {
        val family = prepared.family
        val label = if (target == GOOGLE_ADD) "Add font family “$family”" else "Change font family to “$family”"
        prepared.commit(controller.store, label) { d ->
            FontCycleEdits.updateFamilies(d, ref.slideId, ref.nodeId, ref.buildIndex) { current ->
                if (target == GOOGLE_ADD) FontCycleEdits.add(current, family) else FontCycleEdits.replace(current, FontCycleEdits.entriesOf(current).indexOf(target), family)
            }
        }
        controller.refreshSnapshot()
        pendingFocus = if (target == GOOGLE_ADD) addFocus else listFocus
    }

    @Composable
    fun googlePopup(target: FontCycleEdits.Entry, tagPrefix: String) {
        val source = googleFonts ?: return
        if (googleTarget != target) return
        GoogleFontsBrowserPopup(
            source = source,
            declaredFamilies = declared,
            tagPrefix = tagPrefix,
            onAdd = { addGoogleFamily(it, target) },
            onDismiss = {
                googleTarget = null
                pendingFocus = if (target == GOOGLE_ADD) addFocus else listFocus
            },
        )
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
                            FontCycleGrid.PICKER -> openPicker = entries[row]
                            FontCycleGrid.UP -> move(row, column, -1)
                            FontCycleGrid.DOWN -> move(row, column, 1)
                            FontCycleGrid.REMOVE -> remove(row)
                        }
                    }
                    .testTag("ciacola-track-font-cycle-list"),
            ) {
                families.forEachIndexed { index, family ->
                    // A row keeps its open search when the list changes around it.
                    key(entries[index]) {
                        FontCycleEntryRow(
                            index = index,
                            count = families.size,
                            family = family,
                            isDeclared = FontCycleEdits.isDeclared(family, declared),
                            declared = declared,
                            installed = installed,
                            others = FontCycleEdits.others(families, index),
                            enabled = enabled,
                            roving = roving,
                            ringColor = ringColor,
                            pickerOpen = openPicker == entries[index],
                            onPickerOpenChange = { open -> openPicker = if (open) entries[index] else null },
                            onChange = { picked, source ->
                                openPicker = null
                                commit("Change font family to “$picked”", FontCycleEdits.replace(families, index, picked), picked, source)
                            },
                            onMove = { column, delta -> move(index, column, delta) },
                            onRemove = { remove(index) },
                            onBrowseGoogleFonts = googleFonts?.let { { openPicker = null; googleTarget = entries[index] } },
                            googlePopup = { googlePopup(entries[index], "ciacola-track-font-cycle-$index-google") },
                        )
                    }
                }
            }
        }
        InspectorRow(if (families.isEmpty()) "Fonts" else "", labelStyle = studioLabelStyle()) {
            Box(Modifier.weight(1f)) {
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
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().focusRequester(addFocus).testTag("ciacola-track-font-cycle-add"),
                    content = {
                        fontFamilyItems(
                            defaultLabel = null,
                            current = null,
                            declaredFamilies = declared,
                            installedFamilies = installed,
                            taken = families,
                            onPick = { family, source ->
                                if (family != null) commit("Add font family “$family”", FontCycleEdits.add(families, family), family, source)
                            },
                            tagPrefix = "ciacola-track-font-cycle-add",
                            onBrowseGoogleFonts = googleFonts?.let { { googleTarget = GOOGLE_ADD } },
                        )
                    },
                )
                googlePopup(GOOGLE_ADD, "ciacola-track-font-cycle-add-google")
            }
        }
        Text(
            text = fontCycleCaption(families, declared),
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
internal fun fontCycleCaption(families: List<String>, declared: List<String>): String = when {
    families.isEmpty() -> "Pick the fonts that the text cycles through, in order. A font from outside the deck is added to the deck."
    families.any { !FontCycleEdits.isDeclared(it, declared) } -> "A font that the deck does not declare draws in the text's own font. Remove it or pick another font."
    else -> "The text cycles through these fonts, in this order."
}

/** The [BuildFontCycleInspectorSection] target of a Google Fonts search opened from Add font family. */
private val GOOGLE_ADD = FontCycleEdits.Entry("")

/** The tallest a family picker grows before it scrolls: the installed group can hold hundreds of families. */
private val FONT_PICKER_MAX_HEIGHT = 360.dp

/** One family of the list: each control is a cell of the list's keyboard grid, never a Tab stop of its own. */
@Composable
private fun FontCycleEntryRow(
    index: Int,
    count: Int,
    family: String,
    isDeclared: Boolean,
    declared: List<String>,
    installed: List<String>,
    others: List<String>,
    enabled: Boolean,
    roving: RovingFocusState,
    ringColor: Color,
    pickerOpen: Boolean,
    onPickerOpenChange: (Boolean) -> Unit,
    onChange: (family: String, source: FontFamilySource) -> Unit,
    onMove: (column: Int, delta: Int) -> Unit,
    onRemove: () -> Unit,
    onBrowseGoogleFonts: (() -> Unit)?,
    googlePopup: @Composable () -> Unit,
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
                    maxHeight = FONT_PICKER_MAX_HEIGHT,
                    popupProperties = PopupProperties(focusable = true),
                    modifier = Modifier.testTag("$tag-popup"),
                ) {
                    fontFamilyItems(
                        defaultLabel = null,
                        current = family,
                        declaredFamilies = declared,
                        installedFamilies = installed,
                        taken = others,
                        onPick = { picked, source -> if (picked != null) onChange(picked, source) },
                        tagPrefix = "$tag-choice",
                        onBrowseGoogleFonts = onBrowseGoogleFonts,
                    )
                }
            }
            googlePopup()
        }
        IconActionButton(
            key = AllIconsKeys.Actions.MoveUp,
            contentDescription = "Move $family up",
            enabled = enabled && index > 0,
            onClick = { onMove(FontCycleGrid.UP, -1) },
            modifier = cellModifier(FontCycleGrid.UP).size(24.dp).testTag("$tag-up").clipDisabledFilter(),
            tooltip = { Text("Move up") },
        )
        IconActionButton(
            key = AllIconsKeys.Actions.MoveDown,
            contentDescription = "Move $family down",
            enabled = enabled && index < count - 1,
            onClick = { onMove(FontCycleGrid.DOWN, 1) },
            modifier = cellModifier(FontCycleGrid.DOWN).size(24.dp).testTag("$tag-down").clipDisabledFilter(),
            tooltip = { Text("Move down") },
        )
        IconActionButton(
            key = AllIconsKeys.General.Remove,
            contentDescription = "Remove $family",
            enabled = enabled,
            onClick = onRemove,
            modifier = cellModifier(FontCycleGrid.REMOVE).size(24.dp).testTag("$tag-remove").clipDisabledFilter(),
            tooltip = { Text("Remove font family") },
        )
    }
}
