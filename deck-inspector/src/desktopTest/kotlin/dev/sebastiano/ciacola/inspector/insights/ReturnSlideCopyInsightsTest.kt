package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckCopyInsights
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule

/** A return slide stores no elements: the copy check reads what the stage draws, and lists only what its hub does not. */
class ReturnSlideCopyInsightsTest {
    @get:Rule
    val folders = TestFoldersRule()

    private fun text(id: String, y: Double, words: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 80.0, y = y, w = 900.0, h = 120.0),
        text = TextPayload(value = RichTextValue.Plain(words), style = "body"),
    )

    private val hub = SlideSpec(
        id = "hub",
        nodes = listOf(text("title", y = 100.0, words = "Three steps"), text("body", y = 400.0, words = "Certainly! Filler on the hub.")),
    )

    private val fillerTitle = mapOf(
        "title" to JsonObject(mapOf("text" to JsonObject(mapOf("value" to JsonPrimitive("Certainly! Filler on the way back."))))),
    )

    private fun deck(returning: SlideSpec, hub: SlideSpec = this.hub) = DeckDocument(
        id = "return-slide-copy",
        title = "Return slide copy",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(hub, SlideSpec(id = "between"), returning),
    )

    private fun client() = ScriptedCopyClient { checkId, state ->
        "Certainly" in state && (checkId == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER || checkId == SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY)
    }

    /** Checks [document] in Studio and with the evaluator of the command line, and expects findings on the same places. */
    private fun assertFindings(document: DeckDocument, vararg expected: Pair<String, String?>) {
        fun List<DocumentLintIssue>.places() = map { it.slideId to it.nodeId }.sortedBy { it.toString() }
        val sorted = expected.toList().sortedBy { it.toString() }
        withInsightsStudio(folders, document, client()) {
            insights.checkDeck(scope)
            insights.awaitCopyCheckForTest()
            assertEquals(sorted, copyFindings().places(), "Studio")
        }
        val root = Files.createTempDirectory("ciacola-return-slide-copy-")
        folders.deleteAfterTest(root)
        val paths = testAppPaths(root)
        val config = InsightsConfig(
            provider = InsightsProviderKind.Local,
            endpoint = DEFAULT_LOCAL_SYSTEM_ONE_ENDPOINT,
            model = "clef-flash-local",
        )
        SystemOneInsightsEvaluator(client = client(), verdictCache = InsightsVerdictCache(paths), logger = InsightsLogger(paths)).use { evaluator ->
            val found = runBlocking { DocumentDeckCopyInsights.evaluateDocument(document, config, evaluator) }
            assertEquals(sorted, found.places(), "command line")
        }
    }

    @Test
    fun `a text that an override changes is checked on the return slide`() = assertFindings(
        deck(SlideSpec(id = "back", reprise = "hub", overrides = fillerTitle)),
        "hub" to "body",
        "back" to "title",
    )

    @Test
    fun `a text that the return slide shows like its hub is listed on the hub only`() =
        assertFindings(deck(SlideSpec(id = "back", reprise = "hub")), "hub" to "body")

    @Test
    fun `the texts of a skipped hub are checked on its return slide`() = assertFindings(
        deck(SlideSpec(id = "back", reprise = "hub", overrides = fillerTitle), hub = hub.copy(skipped = true)),
        "back" to "body",
        "back" to "title",
    )

    @Test
    fun `the notes of a return slide are compared with the text that it shows`() = assertFindings(
        deck(SlideSpec(id = "back", reprise = "hub", beats = listOf(BeatSpec(notes = "Certainly! Filler on the hub.")))),
        "hub" to "body",
        "back" to null,
    )

    @Test
    fun `a finding on a return slide goes when the override that caused it goes`() =
        withInsightsStudio(folders, deck(SlideSpec(id = "back", reprise = "hub", overrides = fillerTitle)), client()) {
            insights.checkSlide(scope, slideIndex = 2)
            insights.awaitCopyCheckForTest()
            assertEquals(listOf<Pair<String, String?>>("back" to "title"), copyFindings().map { it.slideId to it.nodeId })

            store.edit("Clear the override") { deck(SlideSpec(id = "back", reprise = "hub")) }
            lint.lintSlideNow(slideIndex = 2)
            assertEquals(emptyList(), copyFindings())
        }
}
