package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.Stroke
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.focusOutline
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * The Design and Animate panes' one collapsible section (#149): a Jewel [GroupHeader] with a chevron
 * button before the title and an optional [trailing] action after its rule (an icon button, never a
 * `…` text button), then [content] inset by the section padding.
 *
 * The chevron and the rest of the header both toggle the section, but only the header takes focus
 * (Enter or Space toggles it), so each section is one tab stop, and it draws Jewel's focus outline
 * while focused. Whether it is open is kept by
 * [testTag] in the host's shared state, so it survives tab switches. The header is tagged
 * `$testTag-header` and the chevron `$testTag-chevron`.
 *
 * With [fillHeight], an expanded section fills the height it is given and its [content] column
 * takes the space under the header, so a child can fill it with `Modifier.weight(1f)`.
 */
@Composable
fun InspectorSection(
    title: String,
    testTag: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = true,
    fillHeight: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberInspectorSectionExpanded(testTag, initiallyExpanded)
    val toggle = { expanded = !expanded }
    val headerInteractions = remember { MutableInteractionSource() }
    val headerFocused by headerInteractions.collectIsFocusedAsState()
    val sectionModifier = if (fillHeight && expanded) modifier.fillMaxSize() else modifier.fillMaxWidth()
    Column(modifier = sectionModifier.testTag(testTag)) {
        GroupHeader(
            text = title,
            modifier = Modifier
                .fillMaxWidth()
                .height(InspectorTokens.SectionHeaderHeight)
                // The header is the section's only Tab stop, so its focus must show (#182). Inside,
                // so the pane's edges never clip it.
                .focusOutline(
                    showOutline = headerFocused,
                    outlineShape = RoundedCornerShape(InspectorTokens.Corner),
                    alignment = Stroke.Alignment.Inside,
                )
                .clickable(interactionSource = headerInteractions, indication = LocalIndication.current, onClick = toggle)
                .semantics {
                    role = Role.Button
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(start = 4.dp, end = InspectorTokens.SectionHorizontalPadding)
                .testTag("$testTag-header"),
            startComponent = {
                IconActionButton(
                    key = if (expanded) AllIconsKeys.General.ChevronDown else AllIconsKeys.General.ChevronRight,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    onClick = toggle,
                    // The header already toggles and takes focus (Enter / Space); one tab stop per section.
                    modifier = Modifier.focusProperties { canFocus = false }.testTag("$testTag-chevron"),
                )
            },
            // GroupHeader sizes its end slot to the title's line; a 24dp control keeps its own height.
            endComponent = trailing?.let { action -> { Box(Modifier.wrapContentHeight(unbounded = true)) { action() } } },
            textStyle = inspectorBodyStyle().copy(fontWeight = FontWeight.SemiBold),
        )
        if (expanded) {
            Column(
                modifier = Modifier
                    .then(if (fillHeight) Modifier.weight(1f) else Modifier)
                    .fillMaxWidth()
                    .padding(
                        start = InspectorTokens.SectionHorizontalPadding,
                        end = InspectorTokens.SectionHorizontalPadding,
                        bottom = 10.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(InspectorTokens.RowGap),
                content = content,
            )
        }
    }
}

/**
 * Content that sits between [InspectorSection]s rather than in one (a hint, a link, a row of
 * buttons), inset by the section padding so it lines up with the sections' content.
 */
@Composable
fun InspectorInset(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(InspectorTokens.RowGap),
        content = content,
    )
}
