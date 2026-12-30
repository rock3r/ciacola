package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.inspector.element.setKeymapContent

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Deck Theme swatches open the colour picker, which edits live in one undo step (#168). */
@OptIn(ExperimentalTestApi::class)
class ThemeColorPickerTest {

    private fun doc() = DeckDocument(
        id = "theme-doc",
        title = "Theme",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s1")),
    )

    private var dialogOpen by mutableStateOf(true)
    private val pendingTextEdits = PendingTextEdits()

    private fun ComposeUiTest.showTheme(readOnly: Boolean = false): DeckDocumentStore {
        val store = DeckDocumentStore(
            doc(),
            initialLoad = DeckLoadState.Loaded,
            initialSync = if (readOnly) SyncState.ReadOnly("bundled") else SyncState.Saved,
        )
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CompositionLocalProvider(LocalPendingTextEdits provides pendingTextEdits) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(420.dp, 900.dp)) { if (dialogOpen) DocumentThemeInspectorUi(controller = controller) }
                }
            }
        }
        waitForIdle()
        return store
    }

    private fun DeckDocumentStore.accent() = document.themes.getValue("dark").colors["accent"]

    private fun ComposeUiTest.dragAcrossPicker() {
        onNodeWithTag("design-color-accent-sv-canvas", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(width * 0.2f, height * 0.2f))
            press()
            repeat(5) { moveBy(Offset(width * 0.1f, height * 0.1f)) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.releasePicker() {
        onNodeWithTag("design-color-accent-sv-canvas", useUnmergedTree = true).performMouseInput { release() }
        waitForIdle()
    }

    @Test
    fun `the colour square stays in place while a drag crosses the contrast limit`() = runComposeUiTest {
        showTheme()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        val canvas = onNodeWithTag("design-color-accent-sv-canvas", useUnmergedTree = true)
        val fixAa = onNodeWithTag("design-color-accent-fix-aa", useUnmergedTree = true)
        canvas.performMouseInput {
            moveTo(Offset(width * 0.3f, 2f))
            press()
            moveBy(Offset(0f, 2f))
        }
        waitForIdle()
        fixAa.assertDoesNotExist()
        val before = canvas.fetchSemanticsNode().boundsInRoot
        canvas.performMouseInput { moveTo(Offset(width * 0.3f, height * 0.9f)) }
        waitForIdle()
        fixAa.assertExists()
        assertEquals(before, canvas.fetchSemanticsNode().boundsInRoot)
        canvas.performMouseInput { release() }
    }

    @Test
    fun `clicking a swatch opens the picker`() = runComposeUiTest {
        showTheme()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).assertExists()
        onNodeWithTag("design-color-accent-sv-canvas", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `Enter or Space on a focused swatch opens the picker`() = runComposeUiTest {
        showTheme()
        for (key in listOf(Key.Enter, Key.Spacebar)) {
            val swatch = onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true)
            swatch.performSemanticsAction(SemanticsActions.RequestFocus)
            swatch.performKeyInput { pressKey(key) }
            waitForIdle()
            onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).assertExists()
            onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun `a picker session updates the theme live and commits as one undo step`() = runComposeUiTest {
        val store = showTheme()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        dragAcrossPicker()
        val live = store.accent()
        assertNotEquals(null, live, "the stage reads the theme, so it changes while dragging")
        releasePicker()
        // A second drag in the same session is part of the same step.
        dragAcrossPicker()
        releasePicker()
        val picked = store.accent()
        // Closing the picker (clicking away) commits the session.
        onNodeWithTag("ciacola-doc-theme-color-label-background", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).assertDoesNotExist()
        assertFalse(store.hasOpenTransaction)
        assertEquals(picked, store.accent())
        runOnIdle { store.undo() }
        assertNull(store.accent(), "one undo removes the whole picker session")
    }

    @Test
    fun `the open popover holds the keyboard but is not a Tab stop`() = runComposeUiTest {
        showTheme()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        val popover = onNodeWithTag("design-color-accent-popover", useUnmergedTree = true)
        val config = popover.fetchSemanticsNode().config
        assertFalse(SemanticsProperties.Focused in config, "the popover must not be focusable by traversal")
        assertFalse(SemanticsActions.RequestFocus in config, "the popover must have no focus action")
        val focusedInside = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true) and
            hasAnyAncestor(hasTestTag("design-color-accent-popover"))
        assertTrue(
            onAllNodes(focusedInside, useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
            "no control in the popover is focused when it opens",
        )
        // Tab goes to a control inside, which shows focus.
        popover.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        val stop = onAllNodes(focusedInside, useUnmergedTree = true)
        assertEquals(1, stop.fetchSemanticsNodes().size, "Tab stops on one control inside the popover")
        // Esc still closes it from there.
        popover.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        popover.assertDoesNotExist()
    }

    @Test
    fun `Esc reverts the picker session`() = runComposeUiTest {
        val store = showTheme()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        dragAcrossPicker()
        releasePicker()
        assertNotEquals(null, store.accent())
        onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).assertDoesNotExist()
        assertNull(store.accent())
        assertFalse(store.hasOpenTransaction)
        assertFalse(store.canUndo, "a reverted session leaves nothing to undo")
    }

    @Test
    fun `typing the first hex again after another colour puts the first colour back`() = runComposeUiTest {
        val store = showTheme()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        val hex = onNodeWithTag("design-color-accent-hex", useUnmergedTree = true)
        val first = hex.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        hex.performClick()
        waitForIdle()
        hex.performTextReplacement("#123456")
        waitForIdle()
        assertEquals("#123456", store.accent())
        hex.performTextReplacement(first)
        waitForIdle()
        // Back at the colour the theme inherits, the session changes nothing.
        assertNull(store.accent(), "the theme must follow the field back to $first")
        // The same after a second colour: the field and the theme never disagree.
        hex.performTextReplacement("#654321")
        waitForIdle()
        assertEquals("#654321", store.accent())
    }

    /** Types [typed] in the field one character at a time, and checks that the text stays as typed. */
    private fun ComposeUiTest.typeOneByOne(tag: String, typed: String, afterEach: (String) -> Unit) {
        val field = onNodeWithTag(tag, useUnmergedTree = true)
        field.performClick()
        field.performTextClearance()
        for (end in 1..typed.length) {
            field.performTextInput(typed.substring(end - 1, end))
            waitForIdle()
            assertEquals(typed.take(end), field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            afterEach(typed.take(end))
        }
    }

    private fun ComposeUiTest.openAccentPicker() {
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun `the picker does not take the start of a long hex for a short one`() = runComposeUiTest {
        val store = showTheme()
        openAccentPicker()
        typeOneByOne("design-color-accent-hex", "#f80123") { soFar ->
            assertEquals(if (soFar.length == 7) "#F80123" else null, store.accent(), "after $soFar")
        }
    }

    @Test
    fun `the picker takes a short hex on Enter, on Tab and when it closes`() {
        val inPicker = listOf("Enter", "Tab")
        val confirm = mapOf<String, ComposeUiTest.() -> Unit>(
            "Enter" to { onNodeWithTag("design-color-accent-hex", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) } },
            "Tab" to { onNodeWithTag("design-color-accent-hex", useUnmergedTree = true).performKeyInput { pressKey(Key.Tab) } },
            "a click away" to { onNodeWithTag("ciacola-doc-theme-color-label-background", useUnmergedTree = true).performClick() },
            "the dialog closing" to { dialogOpen = false },
        )
        for ((how, action) in confirm) runComposeUiTest {
            dialogOpen = true
            val store = showTheme()
            openAccentPicker()
            typeOneByOne("design-color-accent-hex", "#f80") { assertNull(store.accent(), "after $it") }
            action()
            waitForIdle()
            assertEquals("#FF8800", store.accent(), "after $how")
            if (how in inPicker) {
                assertEquals(
                    "#FF8800",
                    onNodeWithTag("design-color-accent-hex", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.EditableText].text,
                )
                onNodeWithTag("ciacola-doc-theme-color-label-background", useUnmergedTree = true).performClick()
                waitForIdle()
            }
            assertFalse(store.hasOpenTransaction, "after $how")
            runOnIdle { store.undo() }
            assertNull(store.accent(), "one undo removes the colour after $how")
        }
    }

    @Test
    fun `Esc drops a short hex that was not confirmed`() = runComposeUiTest {
        val store = showTheme()
        openAccentPicker()
        typeOneByOne("design-color-accent-hex", "#f80") {}
        onNodeWithTag("design-color-accent-hex", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("design-color-accent-popover", useUnmergedTree = true).assertDoesNotExist()
        assertNull(store.accent())
        assertFalse(store.hasOpenTransaction)
        assertFalse(store.canUndo)
    }

    @Test
    fun `a short hex that was not confirmed is saved when Studio saves the typed text`() = runComposeUiTest {
        val store = showTheme()
        openAccentPicker()
        typeOneByOne("design-color-accent-hex", "#f80") { assertNull(store.accent(), "after $it") }

        runOnIdle { pendingTextEdits.flushAll() }
        waitForIdle()

        assertEquals("#FF8800", store.accent())
        assertFalse(store.hasOpenTransaction, "an open session would keep the deck from being saved")
        runOnIdle { store.undo() }
        assertNull(store.accent(), "the colour is one undo step")
    }

    @Test
    fun `Undo outside the field puts back a hex that is not a colour yet`() = runComposeUiTest {
        val store = showTheme()
        openAccentPicker()
        val hex = onNodeWithTag("design-color-accent-hex", useUnmergedTree = true)
        val first = hex.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertFalse(runOnIdle { pendingTextEdits.revertTyping() }, "nothing is typed")
        typeOneByOne("design-color-accent-hex", "#f80") {}

        assertTrue(runOnIdle { pendingTextEdits.revertTyping() })
        waitForIdle()

        assertEquals(first, hex.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        assertNull(store.accent())
        assertFalse(store.canUndo)
    }

    @Test
    fun `the picker refuses a short hex with alpha as it refuses a long one`() = runComposeUiTest {
        val store = showTheme()
        openAccentPicker()
        typeOneByOne("design-color-accent-hex", "#8f80") {}
        onNodeWithTag("design-color-accent-hex-error", useUnmergedTree = true).assertExists()
        onNodeWithTag("design-color-accent-hex", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertNull(store.accent())
    }

    @Test
    fun `the hex field of a theme colour saves a short hex in its long form when it is confirmed`() = runComposeUiTest {
        val store = showTheme()
        val tag = "ciacola-doc-theme-color-accent"
        typeOneByOne(tag, "8abc") { assertNull(store.accent(), "after $it") }
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("#88AABBCC", store.accent())
    }

    @Test
    fun `picking another shade or hue keeps the transparency of the colour`() = runComposeUiTest {
        val store = showTheme()
        val field = onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true)
        field.performTextReplacement("#88AABBCC")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).performClick()
        waitForIdle()
        dragAcrossPicker()
        releasePicker()
        val shade = store.accent()
        assertNotEquals("#88AABBCC", shade)
        assertEquals("#88", shade?.take(3), "$shade")

        onNodeWithTag("design-color-accent-hue-bar", useUnmergedTree = true).performMouseInput {
            moveTo(Offset(width * 0.2f, height * 0.5f))
            press()
            moveBy(Offset(width * 0.1f, 0f))
            release()
        }
        waitForIdle()
        val hue = store.accent()
        assertNotEquals(shade, hue)
        assertEquals("#88", hue?.take(3), "$hue")
    }

    @Test
    fun `foreground, muted and accent show contrast against the background`() = runComposeUiTest {
        showTheme()
        for (token in listOf("foreground", "muted", "accent")) {
            onNodeWithTag("ciacola-doc-theme-color-swatch-$token", useUnmergedTree = true).performClick()
            waitForIdle()
            val badge = onNodeWithTag("design-color-$token-contrast-badge", useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(badge.config[SemanticsProperties.ContentDescription].single().endsWith("against Background"))
            onNodeWithTag("design-color-$token-popover", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
        }
        onNodeWithTag("ciacola-doc-theme-color-swatch-surface", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("design-color-surface-contrast-badge", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `read-only decks keep the swatch closed`() = runComposeUiTest {
        showTheme(readOnly = true)
        onNodeWithTag("ciacola-doc-theme-color-swatch-accent", useUnmergedTree = true).assertIsNotEnabled()
    }

    /** Saves the Theme colours section, with the Accent picker open when it exists, when `CIACOLA_SHOTS_DIR` is set. */
    @Test
    fun `save theme colour picker screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let { java.io.File(it) } ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) runComposeUiTest {
            val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentThemeInspectorController(store)
            setKeymapContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(420.dp, 760.dp)) { DocumentThemeInspectorUi(controller = controller) }
                }
            }
            waitForIdle()
            val swatch = onAllNodes(androidx.compose.ui.test.hasTestTag("ciacola-doc-theme-color-swatch-accent"), useUnmergedTree = true)
            if (swatch.fetchSemanticsNodes().isNotEmpty()) {
                swatch[0].performClick()
                waitForIdle()
            }
            // The picker is its own root: draw every root over the inspector.
            val roots = onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().indices.map {
                onAllNodes(androidx.compose.ui.test.isRoot())[it].captureToImage().toAwtImage()
            }
            val full = java.awt.image.BufferedImage(roots.maxOf { it.width }, roots.maxOf { it.height }, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            full.createGraphics().apply {
                roots.forEach { drawImage(it, 0, 0, null) }
                dispose()
            }
            javax.imageio.ImageIO.write(full, "png", java.io.File(dir, "theme-colors-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}
