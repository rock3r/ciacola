package dev.sebastiano.ciacola.ui

import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CiacolaContextMenuAreaTest {

    @Test
    fun opensOnSecondaryReleaseNotPressAndRunsTheChosenItem() = runComposeUiTest {
        val state = ContextMenuState()
        var picked = ""

        setContent {
            CiacolaJewelTheme(isDark = false) {
                CiacolaContextMenuArea(
                    items = { listOf(ContextMenuItem("Suppress…") { picked = "suppress" }) },
                    state = state,
                ) {
                    Box(Modifier.size(200.dp, 40.dp).testTag("row"))
                }
            }
        }
        waitForIdle()

        // A native popup dialog dismisses on the release of the click that opened it, so the menu
        // must not exist yet while the button is still down.
        onNodeWithTag("row").performMouseInput { press(MouseButton.Secondary) }
        waitForIdle()
        assertEquals(ContextMenuState.Status.Closed, state.status)

        onNodeWithTag("row").performMouseInput { release(MouseButton.Secondary) }
        waitForIdle()
        assertIs<ContextMenuState.Status.Open>(state.status)

        onNodeWithText("Suppress…", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("suppress", picked)
        assertEquals(ContextMenuState.Status.Closed, state.status)
    }

    @Test
    fun primaryClickDoesNotOpenTheMenu() = runComposeUiTest {
        val state = ContextMenuState()

        setContent {
            CiacolaJewelTheme(isDark = false) {
                CiacolaContextMenuArea(items = { listOf(ContextMenuItem("Suppress…") {}) }, state = state) {
                    Box(Modifier.size(200.dp, 40.dp).testTag("row"))
                }
            }
        }
        waitForIdle()

        onNodeWithTag("row").performMouseInput { click() }
        waitForIdle()
        assertEquals(ContextMenuState.Status.Closed, state.status)
    }

    @Test
    fun menuOpensAtThePointerInsideALazyListRow() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = false) {
                LazyColumn(Modifier.size(400.dp, 300.dp)) {
                    items(3) { index ->
                        CiacolaContextMenuArea(items = { listOf(ContextMenuItem("Show on slide $index") {}) }) {
                            Box(Modifier.fillMaxWidth().height(40.dp).testTag("row-$index"))
                        }
                    }
                }
            }
        }
        waitForIdle()

        val press = Offset(150f, 20f)
        onNodeWithTag("row-2").performMouseInput {
            moveTo(press)
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()

        val row = onNodeWithTag("row-2").fetchSemanticsNode().boundsInRoot
        val item = onNodeWithText("Show on slide 2", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val pointer = row.topLeft + press
        val slack = 48f * density.density
        assertTrue(
            item.left in pointer.x..(pointer.x + slack) && item.top in pointer.y..(pointer.y + slack),
            "Menu item at $item should sit just below-right of the pointer at $pointer",
        )
    }

    @Test
    fun childThatConsumesTheSecondaryPressKeepsTheMenuClosed() = runComposeUiTest {
        val state = ContextMenuState()

        setContent {
            CiacolaJewelTheme(isDark = false) {
                CiacolaContextMenuArea(items = { listOf(ContextMenuItem("Suppress…") {}) }, state = state) {
                    Box(
                        Modifier
                            .size(200.dp, 40.dp)
                            .testTag("row")
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.buttons.isSecondaryPressed) event.changes.forEach { it.consume() }
                                    }
                                }
                            },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("row").performMouseInput {
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()
        assertEquals(ContextMenuState.Status.Closed, state.status)
    }

    @Test
    fun structuredEntriesRenderDividersAndShortcutHintsAndRunOnClick() = runComposeUiTest {
        val state = ContextMenuState()
        var picked = ""
        val copyHint = checkNotNull(StudioKeymap.Default.shortcutText(StudioActions.CopyElements))
        val addAnimHint = checkNotNull(StudioKeymap.Default.shortcutText(StudioActions.AddAnimation))

        setContent {
            CiacolaJewelTheme(isDark = false) {
                CiacolaContextMenuArea(
                    entries = {
                        joinContextMenuSections(
                            listOf(
                                listOf(
                                    CiacolaContextMenuEntry.Action("Copy", shortcutHint = copyHint) { picked = "copy" },
                                ),
                                listOf(
                                    CiacolaContextMenuEntry.Action("Add Animation…", shortcutHint = addAnimHint) {
                                        picked = "add-anim"
                                    },
                                ),
                            ),
                        )
                    },
                    state = state,
                ) {
                    Box(Modifier.size(240.dp, 40.dp).testTag("row"))
                }
            }
        }
        waitForIdle()

        onNodeWithTag("row").performMouseInput { press(MouseButton.Secondary) }
        waitForIdle()
        assertEquals(ContextMenuState.Status.Closed, state.status)

        onNodeWithTag("row").performMouseInput { release(MouseButton.Secondary) }
        waitForIdle()
        assertIs<ContextMenuState.Status.Open>(state.status)

        onNodeWithText("Copy", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(copyHint, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Add Animation…", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText(addAnimHint, useUnmergedTree = true).assertIsDisplayed()

        onNodeWithText("Add Animation…", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("add-anim", picked)
        assertEquals(ContextMenuState.Status.Closed, state.status)
    }
}
