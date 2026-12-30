package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pure JVM matrix covering every insert, replace, and delete position across repeated text
 * (`"aaaa"`, `"日日日"`, `"abab"`) through [InPlaceComposition], [InPlaceTextSession], and
 * [DocumentElementInspectorController]. Checks text, marks, formatting runs, and `stagger.manual`
 * delays against an independent character-level oracle rather than re-running the same controller
 * call as a reference.
 */
class InPlaceRepeatedTextEditMatrixTest {

    @Test
    fun everyEditInRepeatedTextKeepsMarksFormatsAndDelaysOnTheirCharacters() {
        val mismatches = mutableListOf<String>()
        var executedCases = 0

        for (text in listOf("aaaa", "日日日", "abab")) {
            val base = document(text)
            val composingTemp = if (text.any { it.code > 127 }) "に" else "?"

            for (at in 0..text.length) {
                val c = text[minOf(at, text.length - 1)].toString()
                val edit = TextRangeEdit(at, 0, c)

                val methods = listOf<Pair<String, () -> DeckDocument>>(
                    "type" to { runDirectEdit(base, text, at, edit, isOwnStep = false) },
                    "ime" to { runImeEdit(base, text, TextRange(at), composingTemp, c, edit) },
                    "paste" to { runDirectEdit(base, text, at, edit, isOwnStep = true) },
                )
                for ((method, run) in methods) {
                    executedCases++
                    val actual = run()
                    verifyAgainstOracle("$text insert '$c' at $at via $method", text, edit, actual, mismatches)
                }
            }

            for (at in text.indices) {
                val r = text[(at + 1) % text.length].toString()
                val replaceEdit = TextRangeEdit(at, 1, r)

                val replaceMethods = listOf<Pair<String, () -> DeckDocument>>(
                    "type" to { runDirectEdit(base, text, at, replaceEdit, isOwnStep = false) },
                    "ime" to { runImeEdit(base, text, TextRange(at, at + 1), composingTemp, r, replaceEdit) },
                    "paste" to { runDirectEdit(base, text, at, replaceEdit, isOwnStep = true) },
                )
                for ((method, run) in replaceMethods) {
                    executedCases++
                    val actual = run()
                    verifyAgainstOracle("$text replace at $at with '$r' via $method", text, replaceEdit, actual, mismatches)
                }

                val deleteEdit = TextRangeEdit(at, 1, "")
                val deleteMethods = listOf<Pair<String, () -> DeckDocument>>(
                    "backspace" to { runLocatedDelete(base, text, at, deleteEdit) },
                    "deleteSurrounding" to { runDirectEdit(base, text, at + 1, deleteEdit, isOwnStep = false) },
                )
                for ((method, run) in deleteMethods) {
                    executedCases++
                    val actual = run()
                    verifyAgainstOracle("$text delete at $at via $method", text, deleteEdit, actual, mismatches)
                }
            }
        }

        assertEquals(97, executedCases, "exhaustive permutation matrix count")
        assertEquals(emptyList(), mismatches, mismatches.joinToString("\n"))
    }

    private fun runDirectEdit(
        base: DeckDocument,
        oldText: String,
        caret: Int,
        edit: TextRangeEdit,
        isOwnStep: Boolean,
    ): DeckDocument {
        val session = InPlaceTextSession()
        val after = edit.applyTo(oldText)
        session.recordInput(listOf(edit), oldText, TextRange(caret), after, isOwnStep = isOwnStep) { TextRoleBase() }
        return applySession(base, session, after)
    }

    private fun runImeEdit(
        base: DeckDocument,
        oldText: String,
        initialSelection: TextRange,
        composingTemp: String,
        committed: String,
        expectedEdit: TextRangeEdit,
    ): DeckDocument {
        val session = InPlaceTextSession()
        val checkpoint = session.checkpoint(oldText, initialSelection)

        // Step 1: IME replaces the whole text with a provisional composition over initialSelection.
        val composingText = oldText.replaceRange(initialSelection.min, initialSelection.max, composingTemp)
        val composingRegion = TextRange(initialSelection.min, initialSelection.min + composingTemp.length)
        val composingLocated = InPlaceComposition.located(
            before = oldText,
            after = composingText,
            region = initialSelection,
            caretAfter = TextRange(composingRegion.max),
        )
        assertNotNull(composingLocated, "composing edit located for '$oldText' -> '$composingText'")
        assertEquals(
            TextRangeEdit(initialSelection.min, initialSelection.length, composingTemp),
            composingLocated,
            "composing edit must target exact region in repeated text",
        )
        session.recordInput(listOf(composingLocated), oldText, initialSelection, composingText) { TextRoleBase() }

        // Step 2: IME commits final text by replacing the whole text again over composingRegion.
        val finalText = expectedEdit.applyTo(oldText)
        session.markComposed(checkpoint)
        val commitLocated = InPlaceComposition.located(
            before = composingText,
            after = finalText,
            region = composingRegion,
            caretAfter = TextRange(composingRegion.min + committed.length),
        )
        assertNotNull(commitLocated, "commit edit located for '$composingText' -> '$finalText'")
        session.recordInput(listOf(commitLocated), composingText, TextRange(composingRegion.max), finalText) { TextRoleBase() }

        // Step 3: Commit settles the composition into one combined edit, mirroring the editor.
        val combined = InPlaceComposition.combined(session.editsSince(checkpoint), finalText)
        assertEquals(expectedEdit, combined, "combined IME edit must match exact position in repeated text")
        session.rollBack(checkpoint)
        session.recordInput(listOf(checkNotNull(combined)), checkpoint.text, checkpoint.selection, finalText) { TextRoleBase() }
        return applySession(base, session, finalText)
    }

    private fun runLocatedDelete(
        base: DeckDocument,
        oldText: String,
        at: Int,
        expectedEdit: TextRangeEdit,
    ): DeckDocument {
        val after = expectedEdit.applyTo(oldText)
        val located = InPlaceComposition.located(
            before = oldText,
            after = after,
            region = TextRange(at + 1),
            caretAfter = TextRange(at),
        )
        assertEquals(expectedEdit, located, "located backspace must target exact index $at in '$oldText'")
        val session = InPlaceTextSession()
        session.recordInput(listOf(checkNotNull(located)), oldText, TextRange(at + 1), after) { TextRoleBase() }
        return applySession(base, session, after)
    }

    private fun applySession(base: DeckDocument, session: InPlaceTextSession, finalText: String): DeckDocument {
        val controller = DocumentElementInspectorController(DeckDocumentStore(base, initialLoad = DeckLoadState.Loaded))
            .apply { selectLocation("s1", 0) }
        assertTrue(controller.startInlineTextEdit(HEADLINE))
        controller.previewInlineTextEdits(session.edits.toList(), finalText, session.formats.toList())
        controller.saveInlineTextEdit()
        return controller.store.document
    }

    private fun verifyAgainstOracle(
        label: String,
        oldText: String,
        edit: TextRangeEdit,
        actual: DeckDocument,
        mismatches: MutableList<String>,
    ) {
        val expectedText = edit.applyTo(oldText)
        val slide = actual.slides.first()
        val headline = slide.nodes.first { it.id == HEADLINE }.text!!
        val actualText = headline.value.plainText
        if (actualText != expectedText) {
            mismatches += "$label: text expected='$expectedText' actual='$actualText'"
            return
        }

        // Replacing a character with itself leaves oldText == finalText with no format steps;
        // previewInlineTextEdits/commitInlineTextEdits treat that as a no-op and keep the original state.
        val isNoOp = expectedText == oldText

        // Marks: each original mark s1:mark-i covers [i, i + 1).
        val expectedMarks = oldText.indices.map { i ->
            val (start, end) = if (isNoOp) {
                i to (i + 1)
            } else {
                when {
                    edit.removedLength == 0 -> {
                        if (i < edit.start) i to (i + 1) else (i + edit.insertedText.length) to (i + 1 + edit.insertedText.length)
                    }
                    i < edit.start -> i to (i + 1)
                    i == edit.start -> edit.start to (edit.start + edit.insertedText.length)
                    else -> (i + edit.deltaLength) to (i + 1 + edit.deltaLength)
                }
            }
            "s1:mark-$i" to MarkPayload(anchor = HEADLINE, start = start, end = end)
        }.toMap()
        val actualMarks = slide.nodes
            .filter { it.id.startsWith("s1:mark-") }
            .associate { it.id to it.mark }
        if (actualMarks != expectedMarks) {
            mismatches += "$label: marks expected=$expectedMarks actual=$actualMarks"
        }

        val expectedBold = if (isNoOp) {
            List(oldText.length) { it == 1 }
        } else {
            // Formatting: originally only index 1 has weight 700. Inserted text continues the preceding
            // run at an insertion boundary (or the replaced character's run on replacement).
            val insertedIsBold = when {
                edit.removedLength == 0 -> edit.start == 2
                else -> edit.start == 1
            }
            buildList {
                for (i in 0 until edit.start) add(i == 1)
                repeat(edit.insertedText.length) { add(insertedIsBold) }
                for (i in edit.oldEnd until oldText.length) add(i == 1)
            }
        }
        val actualBold = when (val value = headline.value) {
            is RichTextValue.Runs -> value.runs.flatMap { run -> List(run.text.length) { run.weight == 700 } }
            is RichTextValue.Plain -> List(value.plainText.length) { false }
        }
        if (actualBold != expectedBold) {
            mismatches += "$label: bold mask expected=$expectedBold actual=$actualBold"
        }

        // Manual delays: surviving characters keep 100 + 10 * oldIndex under their new occurrence.
        val expectedDelays = LinkedHashMap<String, Int>()
        for (i in oldText.indices) {
            if (!isNoOp && edit.removedLength > 0 && i in edit.start until edit.oldEnd) continue
            val newPos = if (isNoOp || i < edit.start) i else i + edit.deltaLength
            val ch = oldText[i]
            val occ = expectedText.substring(0, newPos).count { it == ch }
            expectedDelays["$ch#$occ"] = 100 + 10 * i
        }
        val actualDelays = headline.morph?.stagger?.manual.orEmpty()
        if (actualDelays != expectedDelays) {
            mismatches += "$label: delays expected=$expectedDelays actual=$actualDelays"
        }
    }

    private fun document(text: String): DeckDocument {
        val runs = buildList {
            if (text.isNotEmpty()) add(TextRun(text = text.substring(0, 1)))
            if (text.length >= 2) add(TextRun(text = text.substring(1, 2), weight = 700))
            if (text.length > 2) add(TextRun(text = text.substring(2)))
        }
        val seen = mutableMapOf<Char, Int>()
        val delays = text.mapIndexed { i, ch ->
            val occurrence = seen.getOrDefault(ch, 0)
            seen[ch] = occurrence + 1
            "$ch#$occurrence" to 100 + 10 * i
        }.toMap()
        val markNodes = text.indices.map { index ->
            NodeSpec(
                id = "s1:mark-$index",
                mark = MarkPayload(anchor = HEADLINE, start = index, end = index + 1),
            )
        }
        return DeckDocument(
            id = "repeated-text-edit-matrix",
            title = "Repeated text edit matrix",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = HEADLINE,
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 900.0, h = 80.0),
                            text = TextPayload(
                                value = RichTextValue.Runs(runs),
                                morph = TextMorphSpec(by = MorphBy.Character, stagger = Stagger(manual = delays)),
                            ),
                        ),
                    ) + markNodes,
                ),
            ),
        )
    }

    private companion object {
        const val HEADLINE = "s1:headline"
    }
}
