package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction

/** The state of a checkbox whose elements differ. */
internal val mixedState = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate)

/** The checkbox with [tag], on itself or on the row around it. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.toggle(tag: String): SemanticsNodeInteraction =
    onNode(isToggleable() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))), useUnmergedTree = true)

/** The button of a segmented control whose label has [tag]. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.segment(tag: String): SemanticsNodeInteraction =
    onNode(isSelectable() and hasAnyDescendant(hasTestTag(tag)), useUnmergedTree = true)

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.assertNoneSelected(vararg tags: String) {
    for (tag in tags) segment(tag).assertIsNotSelected()
}

/** Clicks through semantics: a pointer click does not reach a row below the test window. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.press(node: SemanticsNodeInteraction) {
    node.performSemanticsAction(SemanticsActions.OnClick)
    waitForIdle()
}

/** Opens the menu with [tag] and picks [item]. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.pick(tag: String, item: String) {
    onNodeWithTag(tag, useUnmergedTree = true).performMouseInput { click() }
    waitForIdle()
    // The menu is the last match: element names also show in the Layers list.
    onAllNodesWithText(item).let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
    waitForIdle()
}

/** The [names] that the menu of the picker with [tag] offers. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.itemsOf(tag: String, names: List<String>): List<String> {
    fun shown() = names.map { onAllNodesWithText(it).fetchSemanticsNodes().size }
    val closed = shown()
    onNodeWithTag(tag, useUnmergedTree = true).performMouseInput { click() }
    waitForIdle()
    // Names also show in the Layers list, so the menu's items are the ones that came with it.
    val open = shown()
    onNodeWithTag(tag, useUnmergedTree = true).performMouseInput { click() }
    waitForIdle()
    return names.filterIndexed { i, _ -> open[i] > closed[i] }
}

/** Asserts that the picker with [tag] shows [value]. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.assertPickerShows(tag: String, value: String) {
    onNodeWithTag(tag, useUnmergedTree = true).assert(hasText(value) or hasAnyDescendant(hasText(value)))
}
