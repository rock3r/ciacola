package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

/** A finding on the words of a text is about its words: it stays when the text moves, and goes when they change. */
class CopyInsightFollowsTextTest {

    private val deck = DeckDocument(
        id = "copy-follows-text",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(notes = "Certainly! Here is the plan.")),
                nodes = listOf(
                    NodeSpec(
                        id = "body",
                        frame = FrameSpec(x = 100.0, y = 200.0, w = 900.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Certainly! Here is the plan."), size = 40.0),
                    ),
                ),
            ),
        ),
    )

    private fun finding(nodeId: String?, bounds: Rect): DocumentLintIssue {
        val draft = DocumentLintIssue(
            id = "copy-insight:s:0:${nodeId ?: "speaker-notes"}:check", code = "check", severity = LintSeverity.Insight,
            source = DocumentLintSource.CopyInsight, slideIndex = 0, slideId = "s", nodeId = nodeId, title = "Copy", detail = "Copy.",
            stageBounds = bounds,
        )
        return draft.copy(evaluatedContentFingerprint = assertNotNull(copyInsightContentFingerprint(deck, draft)))
    }

    private val onText = finding("body", Rect(100f, 200f, 1000f, 320f))
    private val onNotes = finding(null, Rect.Zero)

    /** The findings on words after [edit], once a check of the slide and once a check of the deck has run. */
    private fun assertAfter(edit: (NodeSpec) -> NodeSpec?, expected: Map<String?, Rect>) = runBlocking {
        val checks = listOf<suspend DocumentDeckLintController.(CoroutineScope) -> Unit>(
            { lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) },
            { scope -> startFullDeckAudit(scope, themeNames = listOf("dark")).join() },
        )
        for (check in checks) {
            val controller = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
            try {
                controller.check(this)
                controller.replaceCopyInsights(listOf(onText, onNotes))
                assertEquals(mapOf(null to Rect.Zero, "body" to onText.stageBounds), controller.copyFindings())
                controller.store.edit("Edit") { doc ->
                    doc.copy(slides = doc.slides.map { slide -> slide.copy(nodes = slide.nodes.mapNotNull(edit)) })
                }
                controller.check(this)
                assertEquals(expected, controller.copyFindings())
            } finally {
                controller.close()
            }
        }
    }

    private fun DocumentDeckLintController.copyFindings(): Map<String?, Rect> =
        allIssues.filter { it.source == DocumentLintSource.CopyInsight }.associate { it.nodeId to it.stageBounds }

    @Test
    fun `a finding stays when its text moves, and its outline follows`() = assertAfter(
        edit = { it.copy(frame = it.frame?.copy(x = 500.0, y = 600.0)) },
        expected = mapOf(null to Rect.Zero, "body" to Rect(500f, 600f, 1400f, 720f)),
    )

    @Test
    fun `a finding goes when its words change`() = assertAfter(
        edit = { it.copy(text = it.text?.copy(value = RichTextValue.Plain("The plan has three steps."))) },
        expected = emptyMap(),
    )

    @Test
    fun `a finding goes when its text is deleted`() = assertAfter(edit = { null }, expected = emptyMap())

    @Test
    fun `the result of a check that ran while the text moved shows at the new place`() = runBlocking {
        val controller = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        try {
            controller.store.edit("Move") { doc ->
                DocumentThemeResolver.updateNodeInSlide(doc, "s", "body") { it.copy(frame = it.frame?.copy(x = 500.0)) }
            }
            controller.replaceCopyInsights(listOf(onText))
            assertEquals(mapOf<String?, Rect>("body" to Rect(500f, 200f, 1400f, 320f)), controller.copyFindings())
        } finally {
            controller.close()
        }
    }
}
