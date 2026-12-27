package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DocumentSlideSectionTest {

    private fun setup(slides: Int = 2): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val base = arrangeTestDocument()
        val extra = (2..slides).map { SlideSpec(id = "s$it", beats = listOf(BeatSpec())) }
        val store = DeckDocumentStore(base.copy(slides = base.slides + extra), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        return store to c
    }

    private fun androidx.compose.ui.test.ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1200.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    @Test
    fun theSlideSectionShowsWhenNothingIsSelectedAndHidesForAnElement() = runComposeUiTest {
        val (_, c) = setup()
        show(c)
        onNodeWithTag("ciacola-doc-slide-section", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-slide-background-kind", useUnmergedTree = true).assertExists()
        // No root palettes: the picker has nothing to offer.
        onNodeWithTag("ciacola-doc-slide-palette", useUnmergedTree = true).assertIsNotEnabled()

        runOnIdle { c.selectNode("a") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-slide-section", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun renamingTheSlideIsOneUndoStep() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val title = onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true)
        title.performClick()
        title.performTextReplacement("Opening")
        title.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Opening", store.document.slides.first().title)
        runOnIdle { store.undo() }
        assertNull(store.document.slides.first().title)
    }

    @Test
    fun skippedAndAutoAdvanceAreUndoableEdits() = runComposeUiTest {
        val (store, c) = setup()
        show(c)

        onNodeWithTag("ciacola-doc-slide-auto-advance", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(2000, store.document.slides.first().beats[0].autoAdvanceMs)
        val ms = onNodeWithTag("ciacola-scrub-input-ciacola-doc-slide-auto-advance-ms", useUnmergedTree = true)
        ms.performClick()
        ms.performTextReplacement("1500")
        ms.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(1500, store.document.slides.first().beats[0].autoAdvanceMs)
        runOnIdle { store.undo() }
        assertEquals(2000, store.document.slides.first().beats[0].autoAdvanceMs)

        onNodeWithTag("ciacola-doc-slide-skipped", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(store.document.slides.first().skipped)
        runOnIdle { store.undo() }
        assertFalse(store.document.slides.first().skipped)
    }

    @Test
    fun aColorOfAReturnSlideShowsInThePaletteOfTheSlideItReturnsTo() = runComposeUiTest {
        val base = arrangeTestDocument()
        val hub = base.slides.first().copy(palette = "warm")
        val back = SlideSpec(id = "back", reprise = hub.id, background = Fill.Solid("accent"))
        val document = base.copy(slides = listOf(hub, back), palettes = mapOf("warm" to SlidePaletteSpec(accent = "#FF8800")))
        val c = DocumentElementInspectorController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        c.selectLocation("back", 0)
        show(c)
        val swatch = onNodeWithTag("ciacola-slide-background-swatch", useUnmergedTree = true).captureToImage().toPixelMap()
        assertEquals(Color(0xFFFF8800), swatch[swatch.width / 2, swatch.height / 2])
    }

    @Test
    fun theOnlyPlayingSlideCannotBeSkipped() = runComposeUiTest {
        val (_, c) = setup(slides = 1)
        show(c)
        onNodeWithTag("ciacola-doc-slide-skipped", useUnmergedTree = true).assertIsNotEnabled()
    }

    /**
     * Types [text] into the field tagged [tag] without committing it, then moves the stage to s2.
     * Moving disposes the field, and a disposed field saves its pending text.
     */
    private fun androidx.compose.ui.test.ComposeUiTest.typeThenMoveToS2(c: DocumentElementInspectorController, tag: String, text: String) {
        val field = onNodeWithTag(tag, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        runOnIdle { c.selectLocation("s2", 0) }
        waitForIdle()
    }

    @Test
    fun aPendingTitleRenamesItsOwnSlideWhenTheStageMovesOn() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        typeThenMoveToS2(c, "ciacola-doc-slide-title", "Pending")
        assertEquals("Pending", store.document.slides.single { it.id == "s1" }.title)
        assertNull(store.document.slides.single { it.id == "s2" }.title, "the slide the stage moved to keeps its title")
    }

    @Test
    fun aPendingImageSourceSavesToItsOwnSlideWhenTheStageMovesOn() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle {
            store.edit("Image background") { doc ->
                doc.copy(slides = doc.slides.map { if (it.id == "s1") it.copy(background = Fill.Image(ImageFillSpec(src = "old.png"))) else it })
            }
        }
        show(c)
        typeThenMoveToS2(c, "ciacola-doc-slide-image-src", "new.png")
        assertEquals("new.png", (store.document.slides.single { it.id == "s1" }.background as Fill.Image).image.src)
        assertNull(store.document.slides.single { it.id == "s2" }.background, "the slide the stage moved to keeps no background")
    }

    private fun gradientBackground(store: DeckDocumentStore) = store.edit("Gradient background") { doc ->
        val stops = listOf(GradientStop(0.0, "#112233"), GradientStop(1.0, "#445566"))
        doc.copy(slides = doc.slides.map { if (it.id == "s1") it.copy(background = Fill.Gradient(GradientSpec(stops = stops))) else it })
    }

    /** The stage draws a gradient without an angle at 180°, so the field must show that, and 0 is a new value. */
    @Test
    fun aGradientWithoutAnAngleShowsTheOneItIsDrawnAt() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { gradientBackground(store) }
        show(c)
        val angle = onNodeWithTag("ciacola-scrub-input-ciacola-doc-slide-gradient-angle", useUnmergedTree = true)
        angle.performClick()
        angle.performTextReplacement("0")
        angle.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(0.0, (store.document.slides.first().background as Fill.Gradient).gradient.angle)
    }

    @Test
    fun switchingAGradientBackToAColorKeepsItsFirstColor() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { gradientBackground(store) }
        show(c)
        onNodeWithTag("ciacola-doc-slide-background-kind", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Color").performClick()
        waitForIdle()
        assertEquals(Fill.Solid("#112233"), store.document.slides.first().background)
    }

    private fun DeckDocumentStore.backgroundOf(slideId: String) = document.slides.single { it.id == slideId }.background

    private fun androidx.compose.ui.test.ComposeUiTest.pickBackground(kind: String) {
        onNodeWithTag("ciacola-doc-slide-background-kind", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText(kind).performClick()
        waitForIdle()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.assertShownBackground(kind: String) {
        onNode(hasText(kind) and hasAnyAncestor(hasTestTag("ciacola-doc-slide-background-kind")), useUnmergedTree = true).assertExists()
    }

    @Test
    fun anImageBackgroundReplacesTheOldOneOnlyWhenItsFileIsNamed() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { gradientBackground(store) }
        val gradient = store.backgroundOf("s1")
        show(c)
        pickBackground("Image")
        assertShownBackground("Image")
        assertEquals(gradient, store.backgroundOf("s1"), "no file yet")

        val source = onNodeWithTag("ciacola-doc-slide-image-src", useUnmergedTree = true)
        source.performClick()
        source.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(gradient, store.backgroundOf("s1"), "an empty name is no file")
        source.performTextReplacement("photo.png")
        source.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(Fill.Image(ImageFillSpec(src = "photo.png", fit = "cover")), store.backgroundOf("s1"))

        runOnIdle { store.undo() }
        waitForIdle()
        assertEquals(gradient, store.backgroundOf("s1"), "one undo step")
        assertShownBackground("Gradient")
    }

    @Test
    fun leavingAnImageWithoutAFileKeepsTheColor() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { store.setBackground(Fill.Solid("#ABCDEF")) }
        show(c)
        pickBackground("Image")
        pickBackground("Color")
        assertShownBackground("Color")
        assertEquals(Fill.Solid("#ABCDEF"), store.backgroundOf("s1"))
    }

    @Test
    fun anImageNameTypedForOneSlideStaysOnItWhenTheStageMovesOn() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { store.setBackground(Fill.Solid("#ABCDEF")) }
        show(c)
        pickBackground("Image")
        typeThenMoveToS2(c, "ciacola-doc-slide-image-src", "photo.png")
        assertShownBackground("Theme")
        assertNull(store.backgroundOf("s2"))
        assertEquals("photo.png", (store.backgroundOf("s1") as Fill.Image).image.src)
        runOnIdle { store.undo() }
        assertEquals(Fill.Solid("#ABCDEF"), store.backgroundOf("s1"), "one undo step")
    }

    @Test
    fun anUndoBeforeTheImageIsNamedShowsTheBackgroundOfTheSlide() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle {
            store.setBackground(Fill.Solid("#112233"))
            gradientBackground(store)
        }
        show(c)
        pickBackground("Image")
        val source = onNodeWithTag("ciacola-doc-slide-image-src", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("pho")
        waitForIdle()
        runOnIdle { store.undo() }
        waitForIdle()
        assertEquals(Fill.Solid("#112233"), store.backgroundOf("s1"))
        assertShownBackground("Color")
    }

    @Test
    fun emptyingTheSourceKeepsTheImage() = runComposeUiTest {
        val (store, c) = setup()
        val image = Fill.Image(ImageFillSpec(src = "old.png"))
        runOnIdle { store.setBackground(image) }
        show(c)
        val source = onNodeWithTag("ciacola-doc-slide-image-src", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("")
        source.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(image, store.backgroundOf("s1"))
    }

    /** Types an angle without saving it, then runs [change], as an undo or a reload of the file would. */
    private fun androidx.compose.ui.test.ComposeUiTest.typeAngleThen(c: DocumentElementInspectorController, change: () -> Unit) {
        show(c)
        val angle = onNodeWithTag("ciacola-scrub-input-ciacola-doc-slide-gradient-angle", useUnmergedTree = true)
        angle.performClick()
        angle.performTextReplacement("45")
        waitForIdle()
        runOnIdle { change() }
        waitForIdle()
    }

    private fun DeckDocumentStore.setBackground(background: Fill) = edit("Other change") { doc ->
        doc.copy(slides = doc.slides.map { if (it.id == "s1") it.copy(background = background) else it })
    }

    @Test
    fun aTypedAngleKeepsStopsThatChangedMeanwhile() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { gradientBackground(store) }
        val stops = listOf(GradientStop(0.0, "#ABCDEF"), GradientStop(1.0, "#445566"))
        typeAngleThen(c) { store.setBackground(Fill.Gradient(GradientSpec(stops = stops))) }
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-slide-gradient-angle", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(Fill.Gradient(GradientSpec(angle = 45.0, stops = stops)), store.document.slides.first().background)
    }

    @Test
    fun aTypedAngleDoesNotBringBackAGradientThatIsGone() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { gradientBackground(store) }
        typeAngleThen(c) { store.setBackground(Fill.Solid("#ABCDEF")) }
        assertEquals(Fill.Solid("#ABCDEF"), store.document.slides.first().background)
    }

    @Test
    fun aTypedImageSourceDoesNotBringBackAnImageThatIsGone() = runComposeUiTest {
        val (store, c) = setup()
        runOnIdle { store.setBackground(Fill.Image(ImageFillSpec(src = "old.png"))) }
        show(c)
        val source = onNodeWithTag("ciacola-doc-slide-image-src", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("new.png")
        waitForIdle()
        runOnIdle { store.setBackground(Fill.Solid("#ABCDEF")) }
        waitForIdle()
        assertEquals(Fill.Solid("#ABCDEF"), store.document.slides.first().background)
    }

    @Test
    fun aTypedAdvanceTimeDoesNotTurnAutoAdvanceBackOn() = runComposeUiTest {
        val (store, c) = setup()
        fun setAutoAdvance(ms: Int?) = store.edit("Other change") { doc -> DeckSlideEdits.setBeatAutoAdvance(doc, "s1", 0, ms) }
        runOnIdle { setAutoAdvance(2000) }
        show(c)
        val ms = onNodeWithTag("ciacola-scrub-input-ciacola-doc-slide-auto-advance-ms", useUnmergedTree = true)
        ms.performClick()
        ms.performTextReplacement("1500")
        waitForIdle()
        runOnIdle { setAutoAdvance(null) }
        waitForIdle()
        assertNull(store.document.slides.first().beats[0].autoAdvanceMs)
    }

    @Test
    fun undoInTheTitleAfterADeckSwitchNeverBringsTheOtherDecksTitle() = runComposeUiTest {
        fun deck(title: String): DocumentElementInspectorController {
            val base = arrangeTestDocument()
            val slides = base.slides.map { it.copy(title = title) }
            val store = DeckDocumentStore(base.copy(slides = slides), initialLoad = DeckLoadState.Loaded)
            return DocumentElementInspectorController(store).also { it.selectLocation("s1", 0) }
        }
        val second = deck("Second deck")
        var shown by mutableStateOf(deck("First deck"))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1200.dp)) { DocumentElementInspectorUi(controller = shown, onCopyText = { true }) }
            }
        }
        waitForIdle()
        // Both decks have a slide "s1".
        runOnIdle { shown = second }
        waitForIdle()
        val title = onNodeWithTag("ciacola-doc-slide-title", useUnmergedTree = true)
        title.assertTextEquals("Second deck")
        title.performClick()
        title.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        title.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Second deck", second.store.document.slides.first().title)
        assertFalse(second.store.canUndo, "nothing was edited in the second deck")
    }

    private val start = GradientStop(at = 0.0, color = "#000000")
    private val middle = GradientStop(at = 0.5, color = "#808080")
    private val end = GradientStop(at = 1.0, color = "#FFFFFF")

    /** The slide with a gradient of [stops], after [edit] ran with a reload that leaves the stops it is given. */
    private fun androidx.compose.ui.test.ComposeUiTest.stopsAfter(
        vararg stops: GradientStop,
        edit: androidx.compose.ui.test.ComposeUiTest.(reload: (List<GradientStop>) -> Unit) -> Unit,
    ): List<GradientStop> {
        val (store, c) = setup()
        fun withStops(list: List<GradientStop>) = DeckSlideEdits.setBackground(store.document, "s1", Fill.Gradient(GradientSpec(stops = list)))
        store.applyExternalChange(withStops(stops.toList()))
        show(c)
        edit { list ->
            runOnIdle { store.applyExternalChange(withStops(list)) }
            waitForIdle()
        }
        runOnIdle { c.selectLocation("s2", 0) }
        waitForIdle()
        return (store.document.slides.first().background as Fill.Gradient).gradient.stops
    }

    private fun androidx.compose.ui.test.ComposeUiTest.typeInto(tag: String, text: String) {
        val field = onNodeWithTag(tag, useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
    }

    @Test
    fun aTypedStopPositionStaysWithItsStopWhenAReloadAddsOneBeforeIt() = runComposeUiTest {
        val stops = stopsAfter(start, end) { reload ->
            typeInto("ciacola-scrub-input-ciacola-doc-slide-gradient-at-1", "90")
            reload(listOf(start, middle, end))
        }
        assertEquals(listOf(start, middle, end.copy(at = 0.9)), stops)
    }

    @Test
    fun aTypedStopPositionIsDroppedWhenAReloadRemovesItsStop() = runComposeUiTest {
        val stops = stopsAfter(start, middle, end) { reload ->
            typeInto("ciacola-scrub-input-ciacola-doc-slide-gradient-at-1", "90")
            reload(listOf(start, end))
        }
        assertEquals(listOf(start, end), stops)
    }

    @Test
    fun aHexTypedForAStopStaysWithItWhenAReloadAddsOneBeforeIt() = runComposeUiTest {
        val stops = stopsAfter(start, end) { reload ->
            onNodeWithTag("ciacola-slide-gradient-stop-1-token-dropdown", useUnmergedTree = true).performClick()
            waitForIdle()
            typeInto("ciacola-slide-gradient-stop-1-input", "#FF0000")
            reload(listOf(start, middle, end))
        }
        assertEquals(listOf(start, middle, end.copy(color = "#FF0000")), stops)
    }

    @Test
    fun aHexTypedForAStopIsDroppedWhenAReloadRemovesIt() = runComposeUiTest {
        val stops = stopsAfter(start, middle, end) { reload ->
            onNodeWithTag("ciacola-slide-gradient-stop-1-token-dropdown", useUnmergedTree = true).performClick()
            waitForIdle()
            typeInto("ciacola-slide-gradient-stop-1-input", "#FF0000")
            reload(listOf(start, end))
        }
        assertEquals(listOf(start, end), stops)
    }
}
