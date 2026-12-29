package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull

/** The Code section: source, language, fit and highlighted lines (#154). */
@OptIn(ExperimentalTestApi::class)
class CodeSectionTest {

    private fun setup(withSecond: Boolean = false, beats: Int = 1): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "code-doc",
            title = "Code",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(beats) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(
                            id = "snippet",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 300.0),
                            code = CodePayload(value = "fun a() = 1\nfun b() = 2\nfun c() = 3\nfun d() = 4", language = "kotlin"),
                        ),
                    ) + if (withSecond) {
                        listOf(
                            NodeSpec(
                                id = "other",
                                frame = FrameSpec(x = 100.0, y = 500.0, w = 800.0, h = 200.0),
                                code = CodePayload(value = "val other = true", language = "kotlin", highlightLines = listOf(0)),
                            ),
                            NodeSpec(id = "caption", text = TextPayload(value = RichTextValue.Plain("Caption"))),
                        )
                    } else {
                        emptyList()
                    },
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("snippet")
        return store to controller
    }

    private fun DeckDocumentStore.code(id: String = "snippet") = document.slides.single().nodes.first { it.id == id }.code!!

    private fun androidx.compose.ui.test.ComposeUiTest.show(c: DocumentElementInspectorController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    @Test
    fun highlightedLinesReadAndWriteAsRanges() {
        assertEquals(listOf(1, 3, 4, 5), parseHighlightLines("1, 3-5"))
        assertEquals(listOf(2, 7), parseHighlightLines(" 7,2 ,2 "))
        assertEquals(emptyList(), parseHighlightLines(""))
        assertNull(parseHighlightLines("1, x"))
        assertNull(parseHighlightLines("5-3"))
        assertNull(parseHighlightLines("0"))
        assertNull(parseHighlightLines("1-100001"), "a huge range would fill the memory with line numbers")
        assertEquals("1, 3-5", formatHighlightLines(listOf(5, 1, 4, 3)))
        assertEquals("", formatHighlightLines(emptyList()))
    }

    @Test
    fun aClickOnASliderSavesTheTypedCode() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        waitForIdle()
        source.performTextReplacement("val typed = 1")
        waitForIdle()
        onNodeWithTag("ciacola-doc-opacity-slider", useUnmergedTree = true).performMouseInput { click(center) }
        waitForIdle()
        assertEquals("val typed = 1", store.code().value)
        assertTrue(store.document.slides.single().nodes.single().opacity < 0.8, "the click changes the opacity")
    }

    @Test
    fun theLanguagePickerSetsTheLanguage() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        onNodeWithTag("ciacola-doc-inspector-code-section").assertExists()
        onNodeWithTag("ciacola-doc-code-language", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Python").performClick()
        waitForIdle()
        assertEquals("python", store.code().language)
    }

    @Test
    fun blocksInDifferentLanguagesShowMixedAndAPickReachesEveryBlockOnly() = runComposeUiTest {
        val (store, c) = setup(withSecond = true)
        assertTrue(c.setCodeField("language", JsonPrimitive("java"), "Edit code language", nodeId = "other"))
        c.selectNodes(setOf("snippet", "other", "caption"), primaryId = "snippet")
        val caption = store.document.slides.single().nodes.last()
        show(c)
        assertPickerShows("ciacola-doc-code-language", "Mixed")
        onNodeWithTag("ciacola-doc-code-language", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Python").performClick()
        waitForIdle()
        assertEquals(listOf("python", "python"), listOf("snippet", "other").map { store.code(it).language })
        assertEquals(caption, store.document.slides.single().nodes.last(), "the text is not code")
        runOnIdle { store.undo() }
        assertEquals(listOf("kotlin", "java"), listOf("snippet", "other").map { store.code(it).language }, "one undo step")
    }

    @Test
    fun blocksWithDifferentFitsSelectNoneAndAPickReachesBoth() = runComposeUiTest {
        val (store, c) = setup(withSecond = true)
        assertTrue(c.setCodeField("fit", JsonPrimitive("compact"), "Edit code fit", nodeId = "other"))
        c.selectNodes(setOf("snippet", "other"), primaryId = "snippet")
        show(c)
        assertNoneSelected("ciacola-doc-code-fit-default", "ciacola-doc-code-fit-fillwidth", "ciacola-doc-code-fit-compact")
        press(segment("ciacola-doc-code-fit-default"))
        assertEquals(listOf(null, null), listOf("snippet", "other").map { store.code(it).fit })
        runOnIdle { store.undo() }
        assertEquals(listOf(null, "compact"), listOf("snippet", "other").map { store.code(it).fit }, "one undo step")
    }

    @Test
    fun aBlockWithAFitThatIsNotOnTheListSelectsNoneAndCanBePicked() {
        // The stage draws `shrinkToWidth`, and any other value like a block without a fit.
        for (fit in listOf("shrinkToWidth", "contain")) runComposeUiTest {
            val (store, c) = setup()
            c.selectNode(null)
            assertTrue(c.setCodeField("fit", JsonPrimitive(fit), "Edit code fit", nodeId = "snippet"))
            show(c)
            runOnIdle { c.selectNode("snippet") }
            waitForIdle()
            assertNoneSelected("ciacola-doc-code-fit-default", "ciacola-doc-code-fit-fillwidth", "ciacola-doc-code-fit-compact")
            assertEquals(fit, store.code().fit, "showing the block does not change it")
            press(segment("ciacola-doc-code-fit-default"))
            assertNull(store.code().fit)
        }
    }

    @Test
    fun aBlockWithoutALanguageShowsTheKotlinThatTheStageDraws() = runComposeUiTest {
        val (store, c) = setup()
        assertTrue(c.setCodeField("language", JsonNull, "Edit code language"))
        assertNull(store.code().language)
        show(c)
        onNodeWithTag("ciacola-doc-code-language", useUnmergedTree = true).assert(hasText("Kotlin") or hasAnyDescendant(hasText("Kotlin")))
        onNodeWithTag("ciacola-doc-code-language", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Python").assertExists()
        onNodeWithText("Plain text").assertDoesNotExist()
    }

    @Test
    fun fitCompactUsesTheCompactRoleAndDefaultClearsIt() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        onNodeWithTag("ciacola-doc-code-fit-compact", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("compact", store.code().fit)
        onNodeWithTag("ciacola-doc-code-fit-default", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(store.code().fit)
        onNodeWithTag("ciacola-doc-code-size-notice", useUnmergedTree = true).assertExists()
    }

    @Test
    fun escPutsTheHighlightedLinesBackAndKeepsTheSelection() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val field = onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("2")
        waitForIdle()
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("snippet", c.selectedNodeId)
        runOnIdle { c.selectNode(null) }
        waitForIdle()
        assertEquals(emptyList(), store.code().highlightLines)
        assertTrue(!store.canUndo, "nothing was saved")
    }

    @Test
    fun highlightedLinesCommitOnEnterAndABadEntryIsNotWritten() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val field = onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true)
        field.performClick()
        // Authors count lines from 1; the deck stores 0-based line indices (DECK-SCHEMA).
        field.performTextReplacement("2-3")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(1, 2), store.code().highlightLines)
        field.performTextReplacement("two")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(1, 2), store.code().highlightLines, "a bad entry changes nothing")
    }

    @Test
    fun theSourceCommitsInOneUndoAndEscapeReverts() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun z() = 26")
        source.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals("fun z() = 26", store.code().value)
        store.undo()
        assertEquals("fun a() = 1\nfun b() = 2\nfun c() = 3\nfun d() = 4", store.code().value, "one undo step")

        source.performClick()
        source.performTextReplacement("never written")
        source.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("fun a() = 1\nfun b() = 2\nfun c() = 3\nfun d() = 4", store.code().value)
    }

    @Test
    fun withTwoBlocksSelectedTheSourceAndHighlightAreLockedAndTheSecondBlockKeepsItsCode() = runComposeUiTest {
        val (store, c) = setup(withSecond = true)
        c.selectNodes(setOf("snippet", "other"), primaryId = "snippet")
        show(c)
        // Writing one block's source or lines to every selected block would overwrite the others.
        onNodeWithTag("ciacola-doc-code-single-notice", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true).assertIsNotEnabled()
        onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true).assertIsNotEnabled()

        // Language still applies to every selected block.
        onNodeWithTag("ciacola-doc-code-language", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Python").performClick()
        waitForIdle()
        assertEquals("python", store.code("snippet").language)
        assertEquals("python", store.code("other").language)
        assertEquals("val other = true", store.code("other").value, "the second block keeps its own code")
        assertEquals(listOf(0), store.code("other").highlightLines, "and its own lines")
    }

    @Test
    fun typingAndThenSelectingASecondBlockSavesOnlyTheFirstBlock() = runComposeUiTest {
        val (store, c) = setup(withSecond = true)
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun edited() = 0")
        // Shift-click adds a block while the source still holds the edit: leaving it saves.
        runOnIdle { c.selectNodes(setOf("snippet", "other"), primaryId = "snippet") }
        waitForIdle()
        assertEquals("fun edited() = 0", store.code("snippet").value)
        assertEquals("val other = true", store.code("other").value, "the block added to the selection keeps its code")
    }

    @Test
    fun typingAndThenClickingAnotherBlockSavesTheEditToTheFirstBlockOnly() = runComposeUiTest {
        val (store, c) = setup(withSecond = true)
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun edited() = 0")
        // A plain click on another block: still one selected, but a different one.
        runOnIdle { c.selectNode("other") }
        waitForIdle()
        assertEquals("fun edited() = 0", store.code("snippet").value, "leaving the field saves to the block it was typed for")
        assertEquals("val other = true", store.code("other").value, "the newly selected block keeps its code")
        onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true).assertTextEquals("val other = true")

        val lines = onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true)
        lines.performClick()
        lines.performTextReplacement("1")
        runOnIdle { c.selectNode("snippet") }
        waitForIdle()
        assertEquals(listOf(0), store.code("other").highlightLines, "the lines go to the block they were typed for")
        assertEquals(emptyList(), store.code("snippet").highlightLines, "and not to the block selected after")
    }

    @Test
    fun theSameEditTypedAgainAfterAnUndoIsSavedAgain() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun x() = 0")
        source.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        runOnIdle { store.undo() }
        waitForIdle()
        source.performTextReplacement("fun x() = 0")
        source.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals("fun x() = 0", store.code().value, "the edit the undo took back can be made again")

        val lines = onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true)
        lines.performClick()
        lines.performTextReplacement("2")
        lines.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        runOnIdle { store.undo() }
        waitForIdle()
        lines.performTextReplacement("2")
        lines.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(1), store.code().highlightLines, "and the same for highlighted lines")
    }

    private fun DeckDocumentStore.codeAt(beat: Int) =
        checkNotNull(JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.first(), beat).code)

    @Test
    fun codeAndLinesTypedOnOneBuildStayOnThatBuildWhenTheBuildChanges() = runComposeUiTest {
        val (store, c) = setup(beats = 2)
        val original = store.code().value
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun later() = 1")
        // The build changes (a timeline click, playback) while the field still holds the edit.
        runOnIdle { c.selectLocation("s1", 0) }
        waitForIdle()
        assertEquals("fun later() = 1", store.codeAt(1).value)
        assertEquals(original, store.codeAt(0).value, "the build shown after keeps its code")

        runOnIdle {
            c.selectLocation("s1", 1)
            c.editAllBuilds = false
        }
        waitForIdle()
        val lines = onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true)
        lines.performClick()
        lines.performTextReplacement("1")
        runOnIdle { c.selectLocation("s1", 0) }
        waitForIdle()
        assertEquals(listOf(0), store.codeAt(1).highlightLines)
        assertEquals(emptyList(), store.codeAt(0).highlightLines, "and its highlighted lines")
    }

    @Test
    fun linesForAllBuildsLeaveTheBuildWithOtherCode() = runComposeUiTest {
        val (store, c) = setup(beats = 2)
        c.setHighlightLines(listOf(0), checkNotNull(c.nodeEditTarget(listOf("snippet"))))
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        c.setCodeSource("fun x() = 1\nfun y() = 2\nfun z() = 3", checkNotNull(c.nodeEditTarget(listOf("snippet"))))
        c.editAllBuilds = true
        show(c)
        val lines = onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true)
        lines.performClick()
        lines.performTextReplacement("3")
        lines.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(2), store.codeAt(1).highlightLines)
        assertEquals(listOf(0), store.codeAt(0).highlightLines, "the first build shows other code")
        runOnIdle { store.undo() }
        // The rewritten lines kept the highlight of the lines they replaced.
        assertEquals(listOf(listOf(0), listOf(0)), listOf(0, 1).map { store.codeAt(it).highlightLines }, "one undo step")
    }

    @Test
    fun leavingTheFieldAfterAnUndoDoesNotWriteTheUndoneCodeAgain() = runComposeUiTest {
        val (store, c) = setup()
        val original = store.code().value
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun x() = 0")
        source.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals("fun x() = 0", store.code().value)
        // Undo from the app bar or the menu: the field keeps the focus.
        runOnIdle { store.undo() }
        waitForIdle()
        source.assertTextEquals(original)
        onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(original, store.code().value)
    }

    @Test
    fun aFieldWithNothingTypedDoesNotUndoAChangeMadeElsewhere() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true).performClick()
        waitForIdle()
        runOnIdle { c.setCodeField("value", JsonPrimitive("fun reloaded() = 1"), "Edit code", "snippet") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-code-highlight", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("fun reloaded() = 1", store.code().value)
    }

    @Test
    fun highlightedLinesFollowTheirCodeInTheSameUndoStep() = runComposeUiTest {
        val (store, c) = setup()
        val original = store.code().value
        c.setCodeField("highlightLines", highlightLinesJson(listOf(2)), "Edit highlighted lines", "snippet")
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("import x\n$original")
        source.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(listOf(3), store.code().highlightLines, "a line added above moves the highlight down")
        runOnIdle { store.undo() }
        waitForIdle()
        assertEquals(original, store.code().value)
        assertEquals(listOf(2), store.code().highlightLines, "one undo step")
    }

    @Test
    fun otherLineBreaksInTheSourceAreSavedAsLineFeeds() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val source = onNodeWithTag("ciacola-doc-code-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("fun x() = 1\r\nfun y() = 2\rval s = \"a\u000Bb\u2028c\u2029d\"")
        source.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        // These can be meant in code, as in a string, so they stay.
        assertEquals("fun x() = 1\nfun y() = 2\nval s = \"a\u000Bb\u2028c\u2029d\"", store.code().value)
    }
}
