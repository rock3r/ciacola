package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.createWritableDecksTempCopy
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check of #512: a real pointer click on an empty transition seam in the docked
 * Timeline's header band selects that seam and opens its Type picker in the Animate inspector, as
 * Edit ▸ Add Transition… does. It runs on a writable copy of the sample deck whose second seam is
 * made empty, in the dark and in the light theme, and saves a screenshot after each click.
 */
@OptIn(ExperimentalPathApi::class)
class EmptySeamOpensTransitionPickerSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun clickEmptySeam(preset: DeckThemePreset, theme: String): Unit = runSpectreTest(timeout = 180.seconds) {
        val decks = createWritableDecksTempCopy("ciacola-empty-seam-")
        try {
            val deckFile = decks.resolve("foundation.deck.json")
            val decoded = DeckDocumentCodec.decode(
                rawText = Files.readString(deckFile),
                specimens = DeckCatalog.byId("foundation").specimens,
                migrations = DeckMigrations.Default,
            )
            val base = checkNotNull((decoded as? DeckDecodeResult.Success)?.document) { "The sample deck does not decode" }
            val fromSlide = base.slides[1].id
            val toSlide = base.slides[2].id
            val withEmptySeam = base.copy(
                slides = base.slides.map { if (it.id == fromSlide) it.copy(transition = TransitionSpec(type = TransitionType.None)) else it },
            )
            Files.writeString(deckFile, CanonicalJson.print(withEmptySeam))

            val studio = qa.launchStudio(
                preset = preset,
                deckId = "foundation",
                decksDir = decks,
                timelineDocked = true,
                timelineExpanded = true,
                worker = "empty-seam-picker-$theme",
            )
            with(studio) {
                openTimeline()
                onUi {
                    controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                    controller.fitCurrentScope(TimelineSurface.Docked)
                }
                settle()
                waitForWindowVisualIdle()
                assertNull(controller.transitionPickerRequest)

                val seam = automator.waitForNode(tag = "ciacola-header-transition-$fromSlide-$toSlide", timeout = 5.seconds)
                // A real pointer click, as a user makes it.
                awtClick(seam.centerOnScreen)
                settle()
                waitForWindowVisualIdle()
                // Saved before the checks, so a failing run still shows what the click did.
                println("EMPTY_SEAM_PICKER_EVIDENCE ${saveScreenshot("empty-seam-click-$theme").absolutePath}")

                assertEquals(DocumentTimelineSelection.TransitionHeader(fromSlide, toSlide), controller.selection)
                automator.waitForNode(tag = "ciacola-transition-browser", timeout = 5.seconds)
                assertNull(controller.transitionPickerRequest, "the picker used the request once")
            }
        } finally {
            decks.deleteRecursively()
        }
    }

    @Test
    fun clickingAnEmptySeamOpensItsTypePickerInTheDarkTheme(): Unit = clickEmptySeam(DeckThemePreset.StageDark, "dark")

    @Test
    fun clickingAnEmptySeamOpensItsTypePickerInTheLightTheme(): Unit = clickEmptySeam(DeckThemePreset.KeynoteLight, "light")
}
