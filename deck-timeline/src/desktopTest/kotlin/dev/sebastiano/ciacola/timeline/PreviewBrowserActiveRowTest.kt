package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A preview browser has one active row: it opens on the current choice, the pointer and the arrow
 * keys both move it, Enter applies it, and the stage plays it only once it rests there.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class PreviewBrowserActiveRowTest {

    private fun ComposeUiTest.openOn(current: TransitionType): DocumentTimelineController {
        val doc = DeckDocument(
            id = "transitions",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "a", transition = TransitionSpec(type = current, durationMs = 500)), SlideSpec(id = "b")),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.TransitionHeader("a", "b"))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-transition-type-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.transitionOfA() = store.document.slides.first { it.id == "a" }.transition?.type

    private fun row(type: TransitionType) = "ciacola-transition-browser-${type.name.lowercase()}"

    /** The tags of the rows shown highlighted (the selected option of the list). */
    private fun ComposeUiTest.highlighted(): List<String> =
        onAllNodesWithTag("ciacola-transition-browser", useUnmergedTree = true).fetchSemanticsNodes().flatMap { root ->
            fun visit(node: androidx.compose.ui.semantics.SemanticsNode): List<String> {
                val tag = node.config.getOrNull(SemanticsProperties.TestTag)
                val own = if (node.config.getOrNull(SemanticsProperties.Selected) == true && tag != null) listOf(tag) else emptyList()
                return own + node.children.flatMap(::visit)
            }
            visit(root)
        }

    private fun ComposeUiTest.hover(type: TransitionType) {
        onNodeWithTag(row(type), useUnmergedTree = true).performMouseInput { moveTo(center) }
        waitForIdle()
    }

    private fun ComposeUiTest.pressInSearch(key: Key) {
        onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true).requestFocus().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.search() = onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true)

    private fun ComposeUiTest.type(text: String) {
        search().performTextInput(text)
        waitForIdle()
    }

    private fun ComposeUiTest.clearSearch() {
        search().performTextClearance()
        waitForIdle()
    }

    /** The enabled matches of [query] in list order, for a picker opened on Cube. */
    private fun matches(query: String) = TransitionCatalog.groups(query, TransitionType.Cube).flatMap { it.items }.filter { it.isEnabled }.map { it.value }

    /** [type] is the one highlighted row, and the whole row is inside the list. */
    private fun ComposeUiTest.assertActive(type: TransitionType, message: String) {
        assertEquals(listOf(row(type)), highlighted(), message)
        val list = onNodeWithTag("ciacola-transition-browser-list", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bounds = onNodeWithTag(row(type), useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.top >= list.top && bounds.bottom <= list.bottom, "$message: the active row is in view: $bounds in $list")
    }

    @Test
    fun `the browser opens scrolled to the current choice, with that row the one active row`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        val cube = onNodeWithTag(row(TransitionType.Cube), useUnmergedTree = true)
        cube.assertIsDisplayed().assertIsSelected()
        val list = onNodeWithTag("ciacola-transition-browser-list", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bounds = cube.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.top >= list.top && bounds.bottom <= list.bottom, "the whole current row is in view: $bounds in $list")
        assertEquals(listOf(row(TransitionType.Cube)), highlighted(), "one highlight")
        onNodeWithTag("${row(TransitionType.Cube)}-current", useUnmergedTree = true).assertIsDisplayed()

        // Opening alone does not take over the stage.
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS * 3)
        waitForIdle()
        assertNull(controller.stagePreview)
    }

    @Test
    fun `clearing the search with a click gives the keyboard back to the field`() = runComposeUiTest {
        openOn(TransitionType.Cube)
        type("zzzz")
        onNodeWithText("Clear search", useUnmergedTree = true).performClick()
        waitForIdle()
        search().assertIsFocused()

        type("zzzz")
        onNodeWithTag("Jewel.Search.Clear", useUnmergedTree = true).performClick()
        waitForIdle()
        search().assertIsFocused()
    }

    @Test
    fun `the list ends on a whole row when it opens`() = runComposeUiTest {
        openOn(TransitionType.None)
        val list = onNodeWithTag("ciacola-transition-browser-list", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val cut = TransitionType.entries.mapNotNull { type ->
            onAllNodesWithTag(row(type), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
                ?.takeIf { it.top < list.bottom && it.bottom > list.bottom + 0.5f }
                ?.let { type }
        }
        assertEquals(emptyList(), cut, "no row is cut at the bottom of the list")
    }

    @Test
    fun `a search scrolls to its first match, the row Enter applies`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        // Every type matches "e", so the list keeps all rows and the first match is far above Cube.
        onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true).performTextInput("e")
        waitForIdle()
        val first = row(TransitionType.None)
        assertEquals(listOf(first), highlighted())
        val list = onNodeWithTag("ciacola-transition-browser-list", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bounds = onNodeWithTag(first, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.top >= list.top && bounds.bottom <= list.bottom, "the active row is in view: $bounds in $list")
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.None, controller.transitionOfA())
    }

    @Test
    fun `clearing a search reveals the current choice again`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        val search = onNodeWithTag("ciacola-transition-browser-search", useUnmergedTree = true)
        search.performTextInput("e")
        waitForIdle()
        assertEquals(listOf(row(TransitionType.None)), highlighted(), "the search scrolls to its first match")
        search.performTextClearance()
        waitForIdle()
        val current = row(TransitionType.Cube)
        assertEquals(listOf(current), highlighted())
        val list = onNodeWithTag("ciacola-transition-browser-list", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bounds = onNodeWithTag(current, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.top >= list.top && bounds.bottom <= list.bottom, "the active row is in view: $bounds in $list")
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Cube, controller.transitionOfA())
    }

    @Test
    fun `hover then Enter applies the hovered row`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        hover(TransitionType.Flip)
        assertEquals(listOf(row(TransitionType.Flip)), highlighted())
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Flip, controller.transitionOfA())
    }

    @Test
    fun `an arrow key, then the pointer, then Enter applies the row shown highlighted`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        pressInSearch(Key.DirectionUp)
        assertEquals(listOf(row(TransitionType.Flip)), highlighted(), "the arrow moves the active row from the current choice")
        hover(TransitionType.Scale)
        assertEquals(listOf(row(TransitionType.Scale)), highlighted(), "the pointer moves the same active row")
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Scale, controller.transitionOfA())
    }

    @Test
    fun `the pointer then an arrow key move on from the hovered row`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        hover(TransitionType.Scale)
        pressInSearch(Key.DirectionDown)
        assertEquals(listOf(row(TransitionType.Flip)), highlighted())
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Flip, controller.transitionOfA())
    }

    @Test
    fun `the stage waits for the pointer to rest before it previews the hovered row`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        hover(TransitionType.Flip)
        mainClock.advanceTimeBy(STAGE_PREVIEW_SETTLE_MS - 50)
        assertNull(controller.stagePreview, "no stage preview before the pointer rests")
        mainClock.advanceTimeBy(100)
        waitForIdle()
        assertEquals(TransitionType.Flip, assertIs<StageTransitionPreview>(controller.stagePreview).transition.type)
    }

    @Test
    fun `the active row is the pinned row, else the first match of a search, else the current choice`() {
        fun item(key: String, isCurrent: Boolean = false, disabled: Boolean = false) = PreviewBrowserItem(
            value = key, key = key, name = key, caption = "", tag = key, isCurrent = isCurrent,
            disabledReason = if (disabled) "unavailable" else null,
        )
        val off = item("off", disabled = true)
        val first = item("first")
        val current = item("current", isCurrent = true)
        val choices = listOf(off, first, current)
        assertEquals(current, previewBrowserActiveChoice(choices, pinnedKey = null, query = ""))
        assertEquals(first, previewBrowserActiveChoice(choices, pinnedKey = null, query = "x"))
        assertEquals(first, previewBrowserActiveChoice(choices, pinnedKey = "first", query = ""))
        assertEquals(current, previewBrowserActiveChoice(choices, pinnedKey = "off", query = ""), "a disabled row is never active")
        assertNull(previewBrowserActiveChoice(listOf(first), pinnedKey = null, query = ""), "no current choice, no search")
    }

    @Test
    fun `the list opens one row above the current choice`() {
        fun group(key: String, vararg items: Pair<String, Boolean>) = PreviewBrowserGroup(
            key, key, key, items.map { (k, cur) -> PreviewBrowserItem(k, k, k, "", k, isCurrent = cur) },
        )
        val groups = listOf(group("a", "a1" to false, "a2" to false), group("b", "b1" to false, "b2" to true))
        // a-header, a1, a2, b-header, b1, b2: the current b2 is item 5, so b1 is first.
        assertEquals(4, previewListOpeningIndex(groups))
        assertEquals(0, previewListOpeningIndex(listOf(group("a", "a1" to true))))
        assertEquals(0, previewListOpeningIndex(listOf(group("a", "a1" to false))))
    }

    // Every path through search, pin (arrow or pointer) and open. A pin belongs to the search it was
    // made in: any change of the search drops it, and the active row is then the first match, or
    // the current choice when the search is empty.

    @Test
    fun `an arrow inside a search moves on from the first match, and Enter applies it`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        type("e")
        pressInSearch(Key.DirectionDown)
        assertActive(matches("e")[1], "the arrow moves from the first match to the second")
        pressInSearch(Key.Enter)
        assertEquals(matches("e")[1], controller.transitionOfA())
    }

    @Test
    fun `typing more after an arrow makes the first match of the new search active`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        type("e")
        pressInSearch(Key.DirectionDown)
        val more = ('a'..'z').first { matches("e$it").isNotEmpty() }
        type("$more")
        assertActive(matches("e$more").first(), "the new search drops the pin")
        pressInSearch(Key.Enter)
        assertEquals(matches("e$more").first(), controller.transitionOfA())
    }

    @Test
    fun `deleting back to an earlier search makes its first match active, not the old pin`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        type("e")
        repeat(matches("e").indexOf(TransitionType.Cube)) { pressInSearch(Key.DirectionDown) }
        assertActive(TransitionType.Cube, "the arrows pin Cube inside the search")
        val more = ('a'..'z').first { matches("e$it").isNotEmpty() }
        type("$more")
        pressInSearch(Key.Backspace)
        assertEquals("e", search().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertActive(matches("e").first(), "the old pin on Cube is gone")
        pressInSearch(Key.Enter)
        assertEquals(matches("e").first(), controller.transitionOfA())
    }

    @Test
    fun `clearing a search after an arrow makes the current choice active again`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        type("e")
        pressInSearch(Key.DirectionDown)
        clearSearch()
        assertActive(TransitionType.Cube, "an empty search shows the current choice")
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Cube, controller.transitionOfA())
    }

    @Test
    fun `an arrow before a search does not come back when the search is cleared`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        pressInSearch(Key.DirectionUp)
        assertActive(TransitionType.Flip, "the arrow pins Flip")
        type("e")
        assertActive(matches("e").first(), "the search drops the pin")
        clearSearch()
        assertActive(TransitionType.Cube, "the pin on Flip is gone")
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Cube, controller.transitionOfA())
    }

    @Test
    fun `hover then typing makes the first match active, and Enter applies it`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        hover(TransitionType.Flip)
        assertActive(TransitionType.Flip, "the pointer pins Flip")
        type("e")
        assertActive(matches("e").first(), "the search drops the pointer pin")
        pressInSearch(Key.Enter)
        assertEquals(matches("e").first(), controller.transitionOfA())
    }

    @Test
    fun `hover inside a search, then clearing it, makes the current choice active`() = runComposeUiTest {
        val controller = openOn(TransitionType.Cube)
        type("e")
        val hovered = matches("e")[1]
        hover(hovered)
        assertActive(hovered, "the pointer pins a row inside the search")
        clearSearch()
        assertActive(TransitionType.Cube, "the pointer pin is gone with the search")
        pressInSearch(Key.Enter)
        assertEquals(TransitionType.Cube, controller.transitionOfA())
    }

    @Test
    fun `a held Esc clears the search and keeps the browser open, and the next press closes it`() = runComposeUiTest {
        openOn(TransitionType.Cube)
        type("e")
        fun escape(type: KeyEventType) {
            search().performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }
        fun browserOpen() = onAllNodesWithTag("ciacola-transition-browser", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

        // One physical press: the key-down, the auto-repeats while it is held, then the key-up.
        escape(KeyEventType.KeyDown)
        repeat(3) { escape(KeyEventType.KeyDown) }
        escape(KeyEventType.KeyUp)
        assertEquals("", search().fetchSemanticsNode().config[SemanticsProperties.EditableText].text, "Esc clears the search")
        assertTrue(browserOpen(), "the held Esc clears the search only, and does not close the browser")

        pressInSearch(Key.Escape)
        assertFalse(browserOpen(), "the next press closes the browser")
    }
}
