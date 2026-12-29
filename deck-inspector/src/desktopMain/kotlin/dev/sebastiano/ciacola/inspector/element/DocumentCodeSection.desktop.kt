@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.syntax.SyntaxLanguage
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.CodeLineFeedsOnly
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.shortcut.saveEditShortcut
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions

/** The highest line number the Highlight field takes: a longer range would only fill the memory. */
private const val MAX_HIGHLIGHT_LINE = 100_000

/**
 * Reads `1, 3-5` as lines 1, 3, 4 and 5 (sorted, no repeats); `null` for anything that is not a
 * list of line numbers from 1 to [MAX_HIGHLIGHT_LINE] and ascending ranges.
 */
internal fun parseHighlightLines(text: String): List<Int>? {
    val lines = sortedSetOf<Int>()
    for (part in text.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
        val bounds = part.split('-').map { it.trim().toIntOrNull()?.takeIf { line -> line in 1..MAX_HIGHLIGHT_LINE } ?: return null }
        when (bounds.size) {
            1 -> lines += bounds[0]
            2 -> if (bounds[0] <= bounds[1]) lines += bounds[0]..bounds[1] else return null
            else -> return null
        }
    }
    return lines.toList()
}

/** Writes lines back as `1, 3-5`. */
internal fun formatHighlightLines(lines: List<Int>): String {
    val sorted = lines.toSortedSet().toList()
    val out = mutableListOf<String>()
    var i = 0
    while (i < sorted.size) {
        var j = i
        while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
        out += if (j > i) "${sorted[i]}-${sorted[j]}" else "${sorted[i]}"
        i = j + 1
    }
    return out.joinToString(", ")
}

/** How a language reads in the picker: acronyms as acronyms, the rest as the enum names them. */
private fun SyntaxLanguage.label(): String = when (this) {
    SyntaxLanguage.Xml -> "XML"
    SyntaxLanguage.Json -> "JSON"
    SyntaxLanguage.Html -> "HTML"
    SyntaxLanguage.Css -> "CSS"
    SyntaxLanguage.Cpp -> "C++"
    SyntaxLanguage.CSharp -> "C#"
    SyntaxLanguage.Glsl -> "GLSL"
    SyntaxLanguage.Sksl -> "SkSL"
    SyntaxLanguage.Agsl -> "AGSL"
    SyntaxLanguage.Sql -> "SQL"
    SyntaxLanguage.Toml -> "TOML"
    SyntaxLanguage.Yaml -> "YAML"
    SyntaxLanguage.Php -> "PHP"
    SyntaxLanguage.Hcl -> "HCL"
    else -> name
}

/**
 * The language that colours this block. Without a language, or with one that Ciacola does not know,
 * the stage colours the code as Kotlin.
 */
private fun CodePayload.shownLanguage(): SyntaxLanguage? =
    if (language.isNullOrBlank()) SyntaxLanguage.Kotlin else SyntaxLanguage.fromNameOrAlias(language.orEmpty())

/** The fit values to pick from, with how they read; `default` is the field left out. */
private val CodeFits = listOf("default" to "Default", "fillWidth" to "Fill width", "compact" to "Compact")

/**
 * Writes one field of the `code` payload at the current build, in one undo step: to [nodeId] only,
 * or to every selected block when it is `null`. [at] replaces the block, slide and build.
 */
internal fun DocumentElementInspectorController.setCodeField(
    field: String,
    value: JsonElement,
    label: String,
    nodeId: String? = null,
    at: NodeEditTarget? = null,
): Boolean = applyPatchAtCurrentBeat(label, JsonMergePatch.nestedPatch(listOf("code", field), value), nodeId = nodeId, at = at)

/**
 * The **Code** section (#154): the source (the stage edits only text in place, so code is edited
 * here), the language, the fit, and the highlighted lines. The text size is the theme's Code type
 * role, so a banner says where to change it.
 *
 * Language and fit apply to every selected block, and show a value the blocks do not share as mixed.
 * The source and the highlighted lines belong to one block, so with several selected they are locked
 * (writing one block's to all would overwrite the others) and a banner asks for a single block.
 */
@Composable
internal fun DocumentCodeSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val code = node.code ?: return
    val blocks = targets.mapNotNull { it.resolved.code }
    val single = controller.selectedNodeIds.size <= 1
    val target = controller.nodeEditTarget(listOf(node.id)) ?: return
    InspectorSection(title = "Code", testTag = "ciacola-doc-inspector-code-section") {
        if (!single) {
            InlineInformationBanner(
                text = "Select one code block to edit its source and highlighted lines.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-code-single-notice"),
            )
        }
        // Keyed by block and build: leaving either disposes this editor, which saves where it was typed.
        key(target) { CodeSourceEditor(controller, target, code, enabled = single) }
        InspectorLabeledRow("Language") {
            fun languageName(block: CodePayload) = block.shownLanguage()?.label() ?: block.language.orEmpty()
            val mixed = blocks.distinctBy(::languageName).size > 1
            val current = code.shownLanguage().takeUnless { mixed }
            InspectorMenuComboBox(
                labelContent = {
                    Text(if (mixed) MIXED_VALUE_PLACEHOLDER else languageName(code), style = inspectorBodyStyle())
                },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-code-language"),
                content = {
                    for (language in SyntaxLanguage.entries) {
                        selectableItem(
                            selected = current == language,
                            onClick = {
                                // A deck can hold an alias (`kt`) or no language, which shows as its language.
                                val at = controller.choiceTarget(language) { it.code?.shownLanguage() }
                                controller.setCodeField("language", JsonPrimitive(language.id), "Edit code language", at = at)
                            },
                        ) { Text(language.label(), style = inspectorBodyStyle()) }
                    }
                },
            )
        }
        InspectorLabeledRow("Fit") {
            InspectorChoiceControl(
                options = CodeFits.map { it.first },
                selected = blocks.map { it.fit ?: "default" }.distinct().singleOrNull(),
                // A deck can hold a fit that is not on the list. It selects no segment, and the menu shows it as it is.
                label = { key -> CodeFits.firstOrNull { it.first == key }?.second ?: key },
                onSelect = { key ->
                    controller.setCodeField("fit", if (key == "default") JsonNull else JsonPrimitive(key), "Edit code fit")
                },
                modifier = Modifier.weight(1f),
                placeholder = MIXED_VALUE_PLACEHOLDER,
                controlTag = "ciacola-doc-code-fit",
                tag = { "ciacola-doc-code-fit-${it.lowercase()}" },
                textStyle = inspectorBodyStyle(),
                segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
            )
        }
        InlineInformationBanner(
            text = "Text size comes from the theme's Code type role (Code Compact when Fit is Compact).",
            modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-code-size-notice"),
        )
        InspectorLabeledRow("Highlight") { key(target) { HighlightLinesField(controller, target, code, enabled = single, Modifier.weight(1f)) } }
    }
}

/** The source in a monospace area: Cmd/Ctrl+Enter or leaving commits it in one undo step, Esc reverts. */
@Composable
private fun CodeSourceEditor(controller: DocumentElementInspectorController, target: NodeEditTarget, code: CodePayload, enabled: Boolean) {
    // Only this block on this build: either may have changed by the time the field is left.
    val edit = rememberElementTextEdit(code.value) { text -> controller.setCodeSource(text, target) }
    TextArea(
        state = edit.state,
        readOnly = edit.readOnly,
        enabled = enabled && LocalInspectorEnabled.current,
        inputTransformation = CodeLineFeedsOnly,
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 10),
        textStyle = inspectorBodyStyle().copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier
            .fillMaxWidth()
            // TextArea scrolls itself, so it needs a bounded height inside the scrolling inspector.
            .heightIn(min = 64.dp, max = 180.dp)
            .elementTextEdit(edit, controller)
            // Plain Enter is a new line in code; ⌘⏎ / Ctrl+Enter commits.
            .saveEditShortcut { edit.commit() }
            // Esc reverts the edit.
            .shortcut(StudioActions.Cancel) { edit.revert() }
            .semantics { contentDescription = "Code" }
            .testTag("ciacola-doc-code-source"),
    )
}

/**
 * `1, 3-5`: Enter or leaving writes the lines; an entry that is not a list of lines is flagged, not
 * written. The field counts lines from 1, as an author reads them; the deck stores 0-based indices.
 */
@Composable
private fun HighlightLinesField(
    controller: DocumentElementInspectorController,
    target: NodeEditTarget,
    code: CodePayload,
    enabled: Boolean,
    modifier: Modifier,
) {
    val edit = rememberElementTextEdit(formatHighlightLines(code.highlightLines.map { it + 1 })) { text ->
        val lines = parseHighlightLines(text)?.map { it - 1 } ?: return@rememberElementTextEdit false
        if (lines != code.highlightLines) {
            controller.setHighlightLines(lines, target)
        }
        true
    }
    TextField(
        state = edit.state,
        readOnly = edit.readOnly,
        enabled = enabled && LocalInspectorEnabled.current,
        outline = if (edit.invalid) Outline.Error else Outline.None,
        placeholder = { Text("e.g. 2, 4-6", style = inspectorBodyStyle()) },
        textStyle = inspectorBodyStyle(),
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .elementTextEdit(edit, controller)
            // Enter writes the lines; the field owns it ahead of the stage and timeline keys.
            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
            // Esc reverts the edit.
            .shortcut(StudioActions.Cancel) { edit.revert() }
            .semantics { contentDescription = "Highlighted lines" }
            .testTag("ciacola-doc-code-highlight"),
    )
}
