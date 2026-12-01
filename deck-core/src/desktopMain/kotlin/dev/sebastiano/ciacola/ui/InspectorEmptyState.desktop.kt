package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * The one way an inspector says it has nothing to show: an [icon], one line of info text and an
 * optional primary [action] (a Jewel `DefaultButton`). Used for no selection, no animations and no
 * build steps, so every empty pane reads the same in Design and Animate (#175). [testTag] goes on
 * the message.
 */
@Composable
fun InspectorEmptyState(
    message: String,
    testTag: String,
    modifier: Modifier = Modifier,
    icon: IconKey = AllIconsKeys.General.Information,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Icon(key = icon, contentDescription = null, modifier = Modifier.padding(top = 1.dp).size(16.dp))
            InfoText(message, modifier = Modifier.testTag(testTag))
        }
        if (action != null) {
            Row(modifier = Modifier.padding(start = 24.dp)) { action() }
        }
    }
}
