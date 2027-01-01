package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.typography

/**
 * The submenus of `⋯`. Each one is the same object for as long as the menu exists, and reads the newest [model] and
 * [actions] itself.
 *
 * Jewel compares the entries of a menu to know which submenu is open. The App Bar often updates while the menu is open.
 * With submenus that are built again each time, Jewel no longer finds the open one, and closes it.
 */
@Stable
internal class StudioOverflowSubmenus(
    latestModel: State<StudioAppBarModel>,
    latestActions: State<StudioAppBarActions>,
    /** Closes the menu before an entry runs. */
    private val onDone: () -> Unit,
) {
    private val model by latestModel
    private val actions by latestActions

    val insert: MenuScope.() -> Unit = {
        val canInsert = canInsertFromAppBar(model, actions)
        val canInsertContent = canInsertContentFromAppBar(model, actions)
        selectableItem(
            selected = false,
            enabled = canInsertContent,
            onClick = {
                onDone()
                actions.onInsertElement?.invoke(InsertElementKind.Text)
            },
        ) { Text("Text", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-text")) }
        selectableItem(
            selected = false,
            enabled = canInsertContent,
            onClick = {
                onDone()
                actions.onInsertElement?.invoke(InsertElementKind.Shape)
            },
        ) { Text("Shape", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-shape")) }
        selectableItem(
            selected = false,
            enabled = canInsertContent,
            onClick = {
                onDone()
                actions.onInsertElement?.invoke(InsertElementKind.Image)
            },
        ) { Text("Image\u2026", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-image")) }
        separator()
        selectableItem(
            selected = false,
            enabled = canInsert && actions.onInsertSlide != null,
            onClick = {
                onDone()
                actions.onInsertSlide?.invoke()
            },
        ) { Text("Slide", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insert-slide")) }
    }

    val insertLabel: @Composable () -> Unit = {
        Text(
            text = "Insert",
            style = JewelTheme.typography.regular,
            modifier = Modifier.testTag("ciacola-overflow-insert"),
        )
    }

    val insightsLevel: MenuScope.() -> Unit = {
        for (level in InsightsLevel.entries) {
            selectableItem(
                selected = model.insightsLevel == level,
                onClick = {
                    onDone()
                    actions.onSelectInsightsLevel?.invoke(level)
                },
            ) {
                Text(
                    insightsLevelLabel(level),
                    style = JewelTheme.typography.regular,
                    modifier = Modifier.testTag("ciacola-overflow-insights-level-${level.name.lowercase()}"),
                )
            }
        }
    }

    val insightsLevelLabel: @Composable () -> Unit = {
        Text("Insights Level", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-insights-level"))
    }

    /** Tools for people who drive Studio with an agent. See [StudioDeveloperActions]. */
    val developer: MenuScope.() -> Unit = {
        val developer = actions.developerActions
        val reference = developer?.elementReference?.invoke()
        selectableItem(
            selected = false,
            enabled = reference != null,
            onClick = {
                onDone()
                reference?.let { developer?.copyText?.invoke(it) }
            },
        ) {
            Text(
                "Copy Element Reference",
                style = JewelTheme.typography.regular,
                modifier = Modifier.testTag("ciacola-overflow-developer-copy-element-reference"),
            )
        }
    }

    val developerLabel: @Composable () -> Unit = {
        Text("Developer", style = JewelTheme.typography.regular, modifier = Modifier.testTag("ciacola-overflow-developer"))
    }
}

@Composable
internal fun rememberStudioOverflowSubmenus(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    onDone: () -> Unit,
): StudioOverflowSubmenus {
    val latestModel = rememberUpdatedState(model)
    val latestActions = rememberUpdatedState(actions)
    val latestOnDone by rememberUpdatedState(onDone)
    return remember { StudioOverflowSubmenus(latestModel, latestActions, onDone = { latestOnDone() }) }
}
