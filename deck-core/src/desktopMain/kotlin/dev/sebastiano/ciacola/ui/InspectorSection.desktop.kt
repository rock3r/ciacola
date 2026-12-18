package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The Design and Animate panes' one collapsible section (#149): a [DisclosureGroupHeader] (a Jewel
 * `GroupHeader` with a chevron button before the title) with an optional [trailing] action after its
 * rule (an icon button, never a `…` text button), then [content] inset by the section padding.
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
    StudioCompositionProbe.composed(StudioCompositionProbe.InspectorSection, testTag)
    var expanded by rememberInspectorSectionExpanded(testTag, initiallyExpanded)
    val toggle = { expanded = !expanded }
    val sectionModifier = if (fillHeight && expanded) modifier.fillMaxSize() else modifier.fillMaxWidth()
    Column(modifier = sectionModifier.testTag(testTag)) {
        DisclosureGroupHeader(
            title = title,
            expanded = expanded,
            onToggle = toggle,
            modifier = Modifier
                .fillMaxWidth()
                .height(InspectorTokens.SectionHeaderHeight)
                .testTag("$testTag-header"),
            textStyle = inspectorBodyStyle().copy(fontWeight = FontWeight.SemiBold),
            contentPadding = PaddingValues(start = 4.dp, end = InspectorTokens.SectionHorizontalPadding),
            chevronTestTag = "$testTag-chevron",
            trailing = trailing,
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
