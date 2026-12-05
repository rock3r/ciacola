package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Slide operations: each one applied, undone and redone through [DeckDocumentStore], plus their fix-ups. */
class DeckSlideEditsTest {

    private fun text(id: String, value: String, match: String? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(100.0, 100.0, 400.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain(value)),
        builds = builds,
    )

    /** a → hub (zoom into b) → b (magic move into c) → c → hub-return (reprise of hub). */
    private fun deck() = DeckDocument(
        id = "slide-ops",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        palettes = mapOf("warm" to SlidePaletteSpec(canvas = "#331100")),
        loopPeriodsMs = mapOf("b/title/time" to 4000L, "shaders.x/time" to 9000L),
        loopConfigs = mapOf("b/title/time" to LoopConfigSpec(iterations = 2)),
        slides = listOf(
            SlideSpec(id = "a", title = "Opening", nodes = listOf(text("title", "A"))),
            SlideSpec(
                id = "hub",
                title = "Agenda",
                nodes = listOf(NodeSpec(id = "toB", frame = FrameSpec(100.0, 100.0, 480.0, 270.0), zoom = ZoomPayload(target = "b"))),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toB"),
            ),
            SlideSpec(
                id = "b",
                title = "Basics",
                beats = listOf(BeatSpec(), BeatSpec(notes = "two")),
                nodes = listOf(
                    text("title", "B", match = "hero"),
                    text("caption", "Caption", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "title"))),
                    NodeSpec(
                        id = "arrow",
                        connector = ConnectorPayload(from = "title", to = "caption"),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove),
            ),
            SlideSpec(id = "c", title = "Closing", nodes = listOf(text("title", "C", match = "hero"))),
            SlideSpec(id = "hub-return", reprise = "hub"),
        ),
    )

    private fun loadedStore(doc: DeckDocument = deck()) = DeckDocumentStore().apply { loadInitial(doc) }

    private fun DeckDocument.ids() = slides.map { it.id }

    /** Applies [transform] as one store edit, then checks undo restores the original and redo the edit. */
    private fun assertOneUndoStep(transform: (DeckDocument) -> DeckDocument): DeckDocument {
        val store = loadedStore()
        val before = store.document
        assertTrue(store.edit("Slide edit", transform), "edit was rejected: ${store.lastRejectedEditErrors}")
        val after = store.document
        store.undo()
        assertEquals(before, store.document)
        store.redo()
        assertEquals(after, store.document)
        return after
    }

    @Test
    fun deleteRemovesTheSlideInOneUndoStep() {
        val after = assertOneUndoStep { DeckSlideEdits.deleteSlide(it, "c").first }
        assertEquals(listOf("a", "hub", "b", "hub-return"), after.ids())
    }

    @Test
    fun deleteRetargetsZoomsAndDropsLoopKeys() {
        val (after, report) = DeckSlideEdits.deleteSlide(deck(), "b")
        assertEquals("c", after.slides.single { it.id == "hub" }.nodes.single().zoom!!.target)
        assertEquals(listOf("hub/toB"), report.retargetedZooms)
        assertEquals(setOf("shaders.x/time"), after.loopPeriodsMs.keys)
        assertTrue(after.loopConfigs.isEmpty())
        assertEquals(listOf("b/title/time"), report.removedLoopKeys)
        // The hub zooms into the slide that took b's place, so the zoom navigation still lints clean.
        val zoomIssues = mutableListOf<DocumentIssue>().also { ZoomNavigationValidation.validate(after, it) }
        assertTrue(zoomIssues.none { it.code == "ZOOM_TARGET_UNKNOWN" || it.code == "ZOOM_TARGET_MISMATCH" }, "$zoomIssues")
    }

    @Test
    fun deletingAHubTurnsItsReprisesIntoOrdinarySlides() {
        val (after, report) = DeckSlideEdits.deleteSlide(deck(), "hub")
        val former = after.slides.single { it.id == "hub-return" }
        assertNull(former.reprise)
        assertEquals(listOf("toB"), former.nodes.map { it.id })
        assertNull(former.settledFromBeat)
        assertEquals(listOf("hub-return"), report.materializedReprises)
        val issues = mutableListOf<DocumentIssue>().also { ZoomNavigationValidation.validate(after, it) }
        assertTrue(issues.none { it.code.startsWith("REPRISE_") }, "$issues")
    }

    @Test
    fun deleteReportsAMagicMoveThatNowMorphsIntoAnotherSlide() {
        val doc = deck().let { d ->
            d.copy(slides = d.slides.map { if (it.id == "a") it.copy(transition = TransitionSpec(type = TransitionType.MagicMove)) else it })
        }
        val report = DeckSlideEdits.deleteReport(doc, "hub")
        assertEquals("a" to "b", report.relinkedMagicMove)
        assertTrue(report.hasReferences)
        assertFalse(DeckSlideEdits.deleteReport(doc, "a").hasReferences)
    }

    @Test
    fun theLastPlayingSlideCannotBeDeletedOrSkipped() {
        val single = DeckDocument(id = "one", slides = listOf(SlideSpec(id = "only"), SlideSpec(id = "hidden", skipped = true)))
        assertFalse(DeckSlideEdits.canDeleteSlide(single, "only"))
        assertTrue(DeckSlideEdits.canDeleteSlide(single, "hidden"))
        assertFailsWith<IllegalArgumentException> { DeckSlideEdits.deleteSlide(single, "only") }
        assertFalse(DeckSlideEdits.canSkipSlide(single, "only"))
        assertFailsWith<IllegalArgumentException> { DeckSlideEdits.setSkipped(single, "only", true) }
    }

    @Test
    fun duplicateInsertsACopyAfterTheSourceInOneUndoStep() {
        val after = assertOneUndoStep { DeckSlideEdits.duplicateSlide(it, "b").first }
        assertEquals(listOf("a", "hub", "b", "b-copy", "c", "hub-return"), after.ids())
    }

    @Test
    fun duplicateGivesEveryNodeAFreshUniqueIdAndKeepsMatchKeys() {
        val (after, newId) = DeckSlideEdits.duplicateSlide(deck(), "b")
        val copy = after.slides.single { it.id == newId }
        val allIds = after.slides.flatMap { s -> s.nodes.map { it.id } }
        val copyIds = copy.nodes.map { it.id }
        assertEquals(listOf("title-copy", "caption-copy", "arrow-copy"), copyIds)
        // No copied id is used on any other slide, so nothing pairs with it by id alone.
        assertTrue(copyIds.all { id -> allIds.count { it == id } == 1 })
        assertEquals("hero", copy.nodes.first().match)
        // References inside the slide follow the new ids.
        assertEquals("title-copy", copy.nodes[1].builds.single().after)
        assertEquals(ConnectorPayload(from = "title-copy", to = "caption-copy"), copy.nodes[2].connector)
        assertEquals("two", copy.beats[1].notes)
        assertEquals(4000L, after.loopPeriodsMs["$newId/title-copy/time"])
        assertEquals(2, after.loopConfigs["$newId/title-copy/time"]?.iterations)
        // A second copy gets its own ids again.
        val (twice, secondId) = DeckSlideEdits.duplicateSlide(after, "b")
        assertEquals("b-copy-2", secondId)
        assertEquals(listOf("title-copy-2", "caption-copy-2", "arrow-copy-2"), twice.slides.single { it.id == secondId }.nodes.map { it.id })
    }

    @Test
    fun moveUpAndDownStepOverSkippedSlidesInOneUndoStep() {
        val up = assertOneUndoStep { DeckSlideEdits.moveSlideBy(it, "b", -1)!! }
        assertEquals(listOf("a", "b", "hub", "c", "hub-return"), up.ids())
        val down = assertOneUndoStep { DeckSlideEdits.moveSlideBy(it, "a", 1)!! }
        assertEquals(listOf("hub", "a", "b", "c", "hub-return"), down.ids())
        assertNull(DeckSlideEdits.moveSlideBy(deck(), "a", -1))
        assertFalse(DeckSlideEdits.canMoveSlideBy(deck(), "hub-return", 1))

        val withSkipped = DeckSlideEdits.setSkipped(deck(), "hub", true)
        // b jumps over the playing slide a, and the skipped hub stays where it was relative to a.
        assertEquals(listOf("b", "a", "hub", "c", "hub-return"), DeckSlideEdits.moveSlideBy(withSkipped, "b", -1)!!.ids())
        assertEquals(listOf("a", "hub", "c", "b", "hub-return"), DeckSlideEdits.moveSlideNextTo(deck(), "b", "c", after = true).ids())
    }

    @Test
    fun skipAndUnskipAreOneUndoStepEach() {
        val skipped = assertOneUndoStep { DeckSlideEdits.setSkipped(it, "c", true) }
        assertTrue(skipped.slides.single { it.id == "c" }.skipped)
        val store = loadedStore(skipped)
        assertTrue(store.edit("Unskip") { DeckSlideEdits.setSkipped(it, "c", false) })
        assertFalse(store.document.slides.single { it.id == "c" }.skipped)
        store.undo()
        assertTrue(store.document.slides.single { it.id == "c" }.skipped)
    }

    @Test
    fun renameSetsAndClearsTheTitleInOneUndoStep() {
        val renamed = assertOneUndoStep { DeckSlideEdits.setTitle(it, "a", "  Hello  ") }
        assertEquals("Hello", renamed.slides.first().title)
        assertNull(DeckSlideEdits.setTitle(deck(), "a", " ").slides.first().title)
    }

    @Test
    fun slidePropertiesAreOneUndoStepEach() {
        val bg = assertOneUndoStep { DeckSlideEdits.setBackground(it, "a", Fill.Solid("#FB3640")) }
        assertEquals(Fill.Solid("#FB3640"), bg.slides.first().background)
        val palette = assertOneUndoStep { DeckSlideEdits.setPalette(it, "a", "warm") }
        assertEquals("warm", palette.slides.first().palette)
        assertFailsWith<IllegalArgumentException> { DeckSlideEdits.setPalette(deck(), "a", "missing") }
        val auto = assertOneUndoStep { DeckSlideEdits.setBeatAutoAdvance(it, "b", 1, 1500) }
        assertEquals(1500, auto.slides.single { it.id == "b" }.beats[1].autoAdvanceMs)
        assertNull(DeckSlideEdits.setBeatAutoAdvance(auto, "b", 1, null).slides.single { it.id == "b" }.beats[1].autoAdvanceMs)
        assertNotNull(DeckSlideEdits.setBackground(deck(), "a", null))
    }

    @Test
    fun duplicateRenamesNodeReferencesInsideChangePatches() {
        val patch = buildJsonObject {
            putJsonObject("connector") { put("from", "caption"); put("to", "title") }
            putJsonObject("loupe") { put("target", "title"); put("zoom", 2.0) }
            putJsonObject("particles") {
                putJsonArray("fields") { addJsonObject { put("target", "caption") } }
                putJsonObject("physics") { putJsonArray("bodies") { addJsonObject { put("text", "title"); put("node", "elsewhere") } } }
            }
        }
        val source = deck().let { doc ->
            doc.copy(
                slides = doc.slides.map { slide ->
                    if (slide.id != "b") slide else slide.copy(
                        nodes = slide.nodes.map { if (it.id == "arrow") it.copy(builds = listOf(Build.Change(beat = 1, set = patch))) else it },
                    )
                },
            )
        }
        val (after, newId) = DeckSlideEdits.duplicateSlide(source, "b")
        fun changeSet(slideId: String): JsonObject =
            (after.slides.single { it.id == slideId }.nodes.single { it.id.startsWith("arrow") }.builds.single() as Build.Change).set
        val copied = changeSet(newId)
        val connector = copied.getValue("connector").jsonObject
        assertEquals("caption-copy", connector.getValue("from").jsonPrimitive.content)
        assertEquals("title-copy", connector.getValue("to").jsonPrimitive.content)
        val loupe = copied.getValue("loupe").jsonObject
        assertEquals("title-copy", loupe.getValue("target").jsonPrimitive.content)
        assertEquals(JsonPrimitive(2.0), loupe.getValue("zoom"))
        val particles = copied.getValue("particles").jsonObject
        assertEquals("caption-copy", particles.getValue("fields").jsonArray.single().jsonObject.getValue("target").jsonPrimitive.content)
        val body = particles.getValue("physics").jsonObject.getValue("bodies").jsonArray.single().jsonObject
        assertEquals("title-copy", body.getValue("text").jsonPrimitive.content)
        assertEquals("elsewhere", body.getValue("node").jsonPrimitive.content, "ids outside the slide stay as they are")
        assertEquals(patch, changeSet("b"), "the original slide keeps its patch")
    }
}
