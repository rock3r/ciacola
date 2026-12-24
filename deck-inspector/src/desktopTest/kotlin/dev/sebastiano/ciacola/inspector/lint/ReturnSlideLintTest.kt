package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A return slide stores no elements: the deck check reads what the stage draws, and lists only what its hub does not. */
class ReturnSlideLintTest {

    private fun text(id: String, y: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(200.0, y, 1200.0, 100.0),
        text = TextPayload(value = RichTextValue.Plain("Label of $id"), color = color, size = 60.0),
    )

    private fun hub(titleColor: String = "#FFFFFF", background: String = "#111111") = SlideSpec(
        id = "hub",
        background = Fill.Solid(background),
        nodes = listOf(text("title", y = 200.0, color = titleColor), text("subtitle", y = 600.0, color = titleColor)),
    )

    private fun deck(hub: SlideSpec, returning: SlideSpec) = DeckDocument(
        id = "return-slide-lint",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(hub, SlideSpec(id = "between"), returning),
    )

    private fun returning(overrides: Map<String, JsonObject> = emptyMap(), background: String? = null) =
        SlideSpec(id = "back", reprise = "hub", overrides = overrides, background = background?.let { Fill.Solid(it) })

    private val unreadableTitle = mapOf("title" to patch("text", "color", JsonPrimitive("#151515")))
    private val movedSubtitle = mapOf("subtitle" to patch("frame", "y", JsonPrimitive(640)))

    private fun patch(payload: String, field: String, value: JsonPrimitive) =
        JsonObject(mapOf(payload to JsonObject(mapOf(field to value))))

    private fun fullCheck(document: DeckDocument, code: String): List<DocumentLintIssue> =
        DocumentDeckLintEngine().use { engine -> runBlocking { engine.lintFullDeck(document) } }.issues.filter { it.code == code }

    private fun List<DocumentLintIssue>.places() = map { it.slideId to it.nodeId }.toSet()

    @Test
    fun `text that an override makes unreadable is found on the return slide only`() {
        val document = deck(hub(), returning(unreadableTitle))
        val found = fullCheck(document, "LOW_CONTRAST")
        assertEquals(setOf<Pair<String, String?>>("back" to "title"), found.places())
        assertEquals(setOf(2), found.map { it.slideIndex }.toSet())

        val single = DocumentDeckLintEngine().use { engine -> runBlocking { engine.lintSingleSlide(document, slideIndex = 2) } }
        assertEquals(found.places(), single.issues.filter { it.code == "LOW_CONTRAST" }.places(), "a check of the slide alone")
    }

    @Test
    fun `an own background that makes the text unreadable is found`() {
        val found = fullCheck(deck(hub(), returning(background = "#FFFFFF")), "LOW_CONTRAST")
        assertEquals(setOf<Pair<String, String?>>("back" to "title", "back" to "subtitle"), found.places())
    }

    @Test
    fun `an element that an override moves off the slide is found`() {
        val found = fullCheck(deck(hub(), returning(mapOf("title" to patch("frame", "x", JsonPrimitive(1900))))), "STAGE_OUT_OF_BOUNDS")
        assertEquals(setOf<Pair<String, String?>>("back" to "title"), found.places())
    }

    @Test
    fun `an issue of the hub is not listed again on its return slide`() {
        val hubOnly = setOf<Pair<String, String?>>("hub" to "title", "hub" to "subtitle")
        val unreadableHub = hub(titleColor = "#151515")
        assertEquals(hubOnly, fullCheck(deck(unreadableHub, returning()), "LOW_CONTRAST").places())
        val unrelated = mapOf("title" to patch("text", "align", JsonPrimitive("start")))
        assertEquals(hubOnly, fullCheck(deck(unreadableHub, returning(unrelated)), "LOW_CONTRAST").places())
    }

    @Test
    fun `the issues of a skipped hub are listed on its return slide`() {
        val document = deck(hub(titleColor = "#151515").copy(skipped = true), returning())
        assertEquals(
            setOf<Pair<String, String?>>("back" to "title", "back" to "subtitle"),
            fullCheck(document, "LOW_CONTRAST").places(),
        )
    }

    @Test
    fun `an issue that the hub has in one theme only is listed for the other theme`() {
        // Dark text on the theme's background: unreadable in the dark theme, readable in the light one.
        // The return slide has the dark one as its own background, so it looks the same in both.
        val themedHub = hub(titleColor = "#151515").copy(background = null)
        val dark = DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111111"))
        val light = dark.copy(colors = mapOf("canvas" to "#F8FAFC"))
        val document = deck(themedHub, returning(background = "#111111")).copy(themes = mapOf("dark" to dark, "light" to light))
        val both = listOf("dark", "light")
        val expected = setOf<Pair<String, String?>>("back" to "title", "back" to "subtitle")
        fun List<DocumentLintIssue>.onReturnSlide() = filter { it.code == "LOW_CONTRAST" && it.slideId == "back" }.places()

        assertEquals(expected, fullCheck(document, "LOW_CONTRAST").onReturnSlide(), "a check of the whole deck")
        DocumentDeckLintEngine().use { engine ->
            val single = runBlocking { engine.lintSingleSlide(document, slideIndex = 2, themeNames = both) }
            assertEquals(expected, single.issues.onReturnSlide(), "a check of the slide alone")
            val ofHub = runBlocking {
                engine.lintReturnSlidesOf(document, hubIndex = 0, both, deckDir = null, assetsDir = null, includeStructuralInsights = false)
            }
            assertEquals(expected, ofHub.getValue("back").onReturnSlide(), "a check after an edit of the hub")
        }
    }

    @Test
    fun `an issue on a return slide names the element and offers no fix or selection`() {
        // Not the foreground color of the theme, so that the fix of the hub changes something.
        val document = deck(hub(titleColor = "#FFEE88"), returning(unreadableTitle))
        val issue = fullCheck(document, "LOW_CONTRAST").first()
        assertEquals("back", issue.slideId)
        assertEquals(lintNodeName(document, "hub", "title"), lintNodeName(document, "back", "title"))
        assertNull(lintFixPatch(issue, document))
        assertEquals(emptyList(), lintGroupModels(listOf(issue), document).single().rows.single().fixes)
        assertNull(issue.selectableNodeId(document))
        // The same issue on the hub has all of them.
        val onHub = issue.copy(slideId = "hub", slideIndex = 0)
        assertNotNull(lintFixPatch(onHub, document))
        assertEquals("title", onHub.selectableNodeId(document))
    }

    @Test
    fun `an edit of the hub updates the issues of its return slide after a deck check`() = runBlocking {
        // Light return slide: white text is unreadable there, dark text is not.
        val returning = returning(movedSubtitle, background = "#F5F5F5")
        val lightText = deck(hub(), returning)
        val darkText = deck(hub(titleColor = "#111111", background = "#FFFFFF"), returning)
        val controller = DocumentDeckLintController(DeckDocumentStore(darkText, initialLoad = DeckLoadState.Loaded))
        fun unreadable() = controller.allIssues.filter { it.code == "LOW_CONTRAST" }.places()
        try {
            controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()
            assertEquals(emptySet(), unreadable())

            controller.store.edit("Edit") { lightText }
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertEquals(setOf<Pair<String, String?>>("back" to "title", "back" to "subtitle"), unreadable(), "a new issue")

            controller.store.edit("Edit") { darkText }
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertEquals(emptySet(), unreadable(), "a solved issue")
        } finally {
            controller.close()
        }
    }
}
