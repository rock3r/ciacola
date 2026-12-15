@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.IconActionButton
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
 * `Font cycle` section of the Animate inspector for a Font cycle build: one row per font family,
 * in cycle order. Each row picks its family from the deck's declared fonts, and can move up, move
 * down or be removed. The Add font family picker below the rows adds a declared family at the end.
 * Each change is one undo step.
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

    fun commit(label: String, next: List<String>) {
        if (next == families) return
        controller.applyDocumentMutation(label, useActiveGesture = false) { d ->
            DocumentTimelineAxisEdits.updateBuild(d, ref.slideId, ref.nodeId, ref.buildIndex) { FontCycleEdits.withFamilies(it, next) }
        }
    }

    InspectorSection(title = "Font cycle", testTag = "ciacola-animate-section-track-font-cycle") {
        families.forEachIndexed { index, family ->
            FontCycleEntryRow(
                index = index,
                count = families.size,
                family = family,
                isDeclared = FontCycleEdits.isDeclared(family, declared),
                choices = FontCycleEdits.choicesFor(declared, families, index),
                enabled = enabled,
                onChange = { picked -> commit("Change font family to “$picked”", FontCycleEdits.replace(families, index, picked, declared)) },
                onMove = { delta ->
                    val direction = if (delta < 0) "up" else "down"
                    commit("Move font family “$family” $direction", FontCycleEdits.move(families, index, delta))
                },
                onRemove = { commit("Remove font family “$family”", FontCycleEdits.remove(families, index)) },
            )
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
                modifier = Modifier.weight(1f).testTag("ciacola-track-font-cycle-add"),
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

/** The help line under the Font cycle list. */
internal fun fontCycleCaption(families: List<String>, declared: List<String>, addable: List<String>): String = when {
    declared.isEmpty() -> "This deck declares no fonts. Declare fonts in the deck to pick them here."
    families.isEmpty() -> "Pick the fonts that the text cycles through, in order."
    families.any { !FontCycleEdits.isDeclared(it, declared) } -> "A font that the deck does not declare draws in the text's own font. Remove it or pick a declared font."
    addable.isEmpty() -> "The text cycles through every font the deck declares, in this order."
    else -> "The text cycles through these fonts, in this order."
}

@Composable
private fun FontCycleEntryRow(
    index: Int,
    count: Int,
    family: String,
    isDeclared: Boolean,
    choices: List<String>,
    enabled: Boolean,
    onChange: (String) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    val tag = "ciacola-track-font-cycle-$index"
    InspectorRow("Font ${index + 1}", labelStyle = studioLabelStyle(), modifier = Modifier.testTag(tag)) {
        InspectorMenuComboBox(
            labelContent = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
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
            },
            enabled = enabled,
            modifier = Modifier.weight(1f).testTag("$tag-family"),
            content = {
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
            },
        )
        IconActionButton(
            key = AllIconsKeys.Actions.MoveUp,
            contentDescription = "Move $family up",
            enabled = enabled && index > 0,
            onClick = { onMove(-1) },
            modifier = Modifier.size(24.dp).testTag("$tag-up"),
            tooltip = { Text("Move up") },
        )
        IconActionButton(
            key = AllIconsKeys.Actions.MoveDown,
            contentDescription = "Move $family down",
            enabled = enabled && index < count - 1,
            onClick = { onMove(1) },
            modifier = Modifier.size(24.dp).testTag("$tag-down"),
            tooltip = { Text("Move down") },
        )
        IconActionButton(
            key = AllIconsKeys.General.Remove,
            contentDescription = "Remove $family",
            enabled = enabled,
            onClick = onRemove,
            modifier = Modifier.size(24.dp).testTag("$tag-remove"),
            tooltip = { Text("Remove font family") },
        )
    }
}
