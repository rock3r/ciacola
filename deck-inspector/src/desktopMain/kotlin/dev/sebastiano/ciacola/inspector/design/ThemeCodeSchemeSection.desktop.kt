package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.syntax.SyntaxHighlighter
import dev.sebastiano.ciacola.syntax.SyntaxLanguage
import dev.sebastiano.ciacola.syntax.SyntaxTokenKind
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorScheme
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorSchemes
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import java.nio.file.Path
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator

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
internal fun CodeSchemeEditorSection(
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
