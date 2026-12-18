package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import org.jetbrains.jewel.foundation.Stroke
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.focusOutline
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** The state a [DisclosureGroupHeader] reports to assistive technology. */
fun disclosureStateDescription(expanded: Boolean): String = if (expanded) "Expanded" else "Collapsed"

/**
 * A collapsible group header, like IntelliJ's hideable titled separator: a Jewel [GroupHeader] with a
 * chevron icon before [title] and a rule after it, plus an optional [trailing] action.
 *
 * The whole header toggles. Only the header takes focus (Enter or Space toggles it), so the group is
 * one Tab stop, and it draws Jewel's focus outline while focused. The chevron is a Jewel icon button
 * that toggles too, but it is not a Tab stop. The header is a button whose state is "Expanded" or
 * "Collapsed", and it is a heading; the chevron's own name says what a click does.
 *
 * [modifier] goes on the header before its click handler (set the height and the test tag there);
 * [contentPadding] goes inside it, so the padding still takes clicks. The chevron is tagged [chevronTestTag] when it is set.
 */
@Composable
fun DisclosureGroupHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = JewelTheme.defaultTextStyle,
    contentPadding: PaddingValues = PaddingValues(),
    chevronTestTag: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    GroupHeader(
        text = title,
        modifier = modifier
            // Inside, so a scrolling parent never clips the outline.
            .focusOutline(
                showOutline = focused,
                outlineShape = RoundedCornerShape(InspectorTokens.Corner),
                alignment = Stroke.Alignment.Inside,
            )
            .clickable(interactionSource = interactions, indication = LocalIndication.current, onClick = onToggle)
            .semantics {
                role = Role.Button
                stateDescription = disclosureStateDescription(expanded)
                // A section title: screen readers list it with the other headings.
                heading()
            }
            .padding(contentPadding),
        startComponent = {
            IconActionButton(
                key = if (expanded) AllIconsKeys.General.ChevronDown else AllIconsKeys.General.ChevronRight,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                onClick = onToggle,
                // The header already toggles and takes focus; one Tab stop per group.
                modifier = Modifier
                    .focusProperties { canFocus = false }
                    .then(if (chevronTestTag != null) Modifier.testTag(chevronTestTag) else Modifier)
                    .clipDisabledFilter(),
            )
        },
        // GroupHeader sizes its end slot to the title's line; a 24dp control keeps its own height.
        endComponent = trailing?.let { action -> { Box(Modifier.wrapContentHeight(unbounded = true)) { action() } } },
        textStyle = textStyle,
    )
}
