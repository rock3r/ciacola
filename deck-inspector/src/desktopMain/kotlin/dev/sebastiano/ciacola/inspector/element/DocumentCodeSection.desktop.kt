package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.design.InspectorSegmented
import dev.sebastiano.ciacola.syntax.SyntaxLanguage
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TextField

/**
 * Reads `1, 3-5` as lines 1, 3, 4 and 5 (sorted, no repeats); `null` for anything that is not a
 * list of positive line numbers and ascending ranges.
 */
internal fun parseHighlightLines(text: String): List<Int>? {
    val lines = sortedSetOf<Int>()
    for (part in text.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
        val bounds = part.split('-').map { it.trim().toIntOrNull() ?: return null }
        when (bounds.size) {
            1 -> lines += bounds[0].takeIf { it > 0 } ?: return null
            2 -> if (bounds[0] in 1..bounds[1]) lines += bounds[0]..bounds[1] else return null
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

private const val PLAIN_TEXT = "Plain text"

/** Fit values the renderer knows, with how they read; `default` is the field left out. */
private val CodeFits = listOf("default" to "Default", "fillWidth" to "Fill width", "compact" to "Compact")

/**
 * Writes one field of the `code` payload at the current build, in one undo step: to [nodeId] only,
 * or to every selected block when it is `null`.
 */
internal fun DocumentElementInspectorController.setCodeField(field: String, value: JsonElement, label: String, nodeId: String? = null): Boolean =
    applyPatchAtCurrentBeat(label, JsonMergePatch.nestedPatch(listOf("code", field), value), nodeId = nodeId)

/**
 * The **Code** section (#154): the source (the stage edits only text in place, so code is edited
 * here), the language, the fit, and the highlighted lines. The text size is the theme's Code type
 * role, so a banner says where to change it.
 *
 * Language and fit apply to every selected block. The source and the highlighted lines belong to one
 * block, so with several selected they are locked (writing one block's to all would overwrite the
 * others) and a banner asks for a single block.
 */
@Composable
internal fun DocumentCodeSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val code = node.code ?: return
    val single = controller.selectedNodeIds.size <= 1
    InspectorSection(title = "Code", testTag = "ciacola-doc-inspector-code-section") {
        if (!single) {
            InlineInformationBanner(
                text = "Select one code block to edit its source and highlighted lines.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-code-single-notice"),
            )
        }
        // Keyed by block: selecting another one disposes this editor, which saves to its own block.
        key(node.id) { CodeSourceEditor(controller, node.id, code, enabled = single) }
        InspectorLabeledRow("Language") {
            val current = code.language?.let(SyntaxLanguage::fromNameOrAlias)
            InspectorMenuComboBox(
                labelContent = {
                    Text(current?.label() ?: code.language ?: PLAIN_TEXT, style = inspectorBodyStyle())
                },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-code-language"),
                content = {
                    selectableItem(
                        selected = code.language == null,
                        onClick = { controller.setCodeField("language", JsonNull, "Edit code language") },
                    ) { Text(PLAIN_TEXT, style = inspectorBodyStyle()) }
                    for (language in SyntaxLanguage.entries) {
                        selectableItem(
                            selected = current == language,
                            onClick = { controller.setCodeField("language", JsonPrimitive(language.id), "Edit code language") },
                        ) { Text(language.label(), style = inspectorBodyStyle()) }
                    }
                },
            )
        }
        InspectorLabeledRow("Fit") {
            InspectorSegmented(
                options = CodeFits.map { it.first },
                selected = code.fit ?: "default",
                label = { key -> CodeFits.first { it.first == key }.second },
                testTag = { "ciacola-doc-code-fit-${it.lowercase()}" },
                onSelect = { key ->
                    controller.setCodeField("fit", if (key == "default") JsonNull else JsonPrimitive(key), "Edit code fit")
                },
                modifier = Modifier.weight(1f),
            )
        }
        InlineInformationBanner(
            text = "Text size comes from the theme's Code type role (Code Compact when Fit is Compact).",
            modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-code-size-notice"),
        )
        InspectorLabeledRow("Highlight") { key(node.id) { HighlightLinesField(controller, node.id, code, enabled = single, Modifier.weight(1f)) } }
    }
}

/** The source in a monospace area: Cmd/Ctrl+Enter or leaving commits it in one undo step, Esc reverts. */
@Composable
private fun CodeSourceEditor(controller: DocumentElementInspectorController, nodeId: String, code: CodePayload, enabled: Boolean) {
    val state = rememberTextFieldState(code.value)
    var focused by remember { mutableStateOf(false) }
    val latestCode by rememberUpdatedState(code)
    // What this editor last wrote, so leaving the field and being disposed never save the same edit
    // twice. It follows the document, so an edit an undo took back can be made again.
    var saved by remember { mutableStateOf(code.value) }
    LaunchedEffect(code.value) { saved = code.value }
    // Follow the document (undo, another build) unless the author is typing.
    LaunchedEffect(code.value, focused) {
        if (!focused && state.text.toString() != code.value) state.setTextAndPlaceCursorAtEnd(code.value)
    }
    fun commit() {
        val text = state.text.toString()
        if (text == latestCode.value || text == saved) return
        // Only this block: the selection may have grown or moved by the time the field is left.
        controller.setCodeField("value", JsonPrimitive(text), "Edit code", nodeId)
        saved = text
    }
    DisposableEffect(Unit) { onDispose { commit() } }
    TextArea(
        state = state,
        enabled = enabled && LocalInspectorEnabled.current,
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 10),
        textStyle = inspectorBodyStyle().copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier
            .fillMaxWidth()
            // TextArea scrolls itself, so it needs a bounded height inside the scrolling inspector.
            .heightIn(min = 64.dp, max = 180.dp)
            .onFocusChanged { s ->
                if (focused && !s.hasFocus) commit()
                focused = s.hasFocus
                controller.textInputHasFocus = s.hasFocus
            }
            .onPreviewKeyEvent { ev ->
                when {
                    ev.key == Key.Escape -> {
                        if (ev.type == KeyEventType.KeyDown) state.setTextAndPlaceCursorAtEnd(code.value)
                        true
                    }
                    // Plain Enter is a new line in code; Cmd/Ctrl+Enter commits.
                    (ev.key == Key.Enter || ev.key == Key.NumPadEnter) && (ev.isMetaPressed || ev.isCtrlPressed) -> {
                        if (ev.type == KeyEventType.KeyDown) commit()
                        true
                    }
                    else -> false
                }
            }
            .trackAuthoringTextInputFocus()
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
    nodeId: String,
    code: CodePayload,
    enabled: Boolean,
    modifier: Modifier,
) {
    val shown = formatHighlightLines(code.highlightLines.map { it + 1 })
    val state = rememberTextFieldState(shown)
    var focused by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val latestCode by rememberUpdatedState(code)
    var saved by remember { mutableStateOf(code.highlightLines) }
    LaunchedEffect(code.highlightLines) { saved = code.highlightLines }
    LaunchedEffect(shown, focused) {
        if (!focused && state.text.toString() != shown) {
            state.setTextAndPlaceCursorAtEnd(shown)
            invalid = false
        }
    }
    fun commit() {
        val lines = parseHighlightLines(state.text.toString())?.map { it - 1 }
        invalid = lines == null
        if (lines == null || lines == latestCode.highlightLines || lines == saved) return
        val value = if (lines.isEmpty()) JsonNull else JsonArray(lines.map(::JsonPrimitive))
        controller.setCodeField("highlightLines", value, "Edit highlighted lines", nodeId)
        saved = lines
    }
    DisposableEffect(Unit) { onDispose { commit() } }
    TextField(
        state = state,
        enabled = enabled && LocalInspectorEnabled.current,
        outline = if (invalid) Outline.Error else Outline.None,
        placeholder = { Text("e.g. 2, 4-6", style = inspectorBodyStyle()) },
        textStyle = inspectorBodyStyle(),
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .onFocusChanged { s ->
                if (focused && !s.hasFocus) commit()
                focused = s.hasFocus
                controller.textInputHasFocus = s.hasFocus
            }
            .onPreviewKeyEvent { ev ->
                if ((ev.key == Key.Enter || ev.key == Key.NumPadEnter) && ev.type == KeyEventType.KeyDown) {
                    commit()
                    true
                } else {
                    false
                }
            }
            .trackAuthoringTextInputFocus()
            .testTag("ciacola-doc-code-highlight"),
    )
}
