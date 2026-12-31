package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

/**
 * Slow playback is measured during a show, and its findings stay when a slide or the deck is checked again. They
 * get the places that their slides have then. The move keeps the neighbours of `b` and `e`, as in [VisualInsightPositionTest].
 */
class PlaybackInsightPositionTest {

    private val deck = DeckDocument(
        id = "playback-positions",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf("a", "b", "c", "d", "e", "f").map { SlideSpec(id = it) },
    )

    private val measured = DocumentDeckPlaybackInsights.buildIssues(
        document = deck,
        hotspots = listOf("b", "e").map { id ->
            PlaybackHotspotReport(
                slideId = id, beatIndex = 0, sampleCount = 18, activeWindowMs = 540.0, p95FrameMs = 28.5, p95RenderWorkMs = 26.0,
                maxFrameMs = 31.0, effectiveFps = 35.1, maxConsecutiveSlowFrames = 6, reason = PlaybackDropReason.ConsecutiveSlowFrames,
            )
        },
        themeName = "dark",
    )

    private val unmoved = listOf("b" to 1, "e" to 4)
    private val moved = listOf("e" to 1, "b" to 4)

    /** The places of the playback findings, in the order of the list, after [steps]. */
    private fun placesAfter(steps: suspend DocumentDeckLintController.(CoroutineScope) -> Unit): List<Pair<String, Int>> = runBlocking {
        val controller = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        try {
            controller.steps(this)
            controller.allIssues.filter { it.source == DocumentLintSource.PlaybackPerformance }.map { it.slideId to it.slideIndex }
        } finally {
            controller.close()
        }
    }

    private fun DocumentDeckLintController.moveSlides() {
        store.edit("Move") { doc -> doc.copy(slides = listOf("d", "e", "f", "a", "b", "c").map { id -> doc.slides.first { it.id == id } }) }
    }

    private suspend fun DocumentDeckLintController.checkSlideNow() {
        lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
    }

    private suspend fun DocumentDeckLintController.checkDeckNow(scope: CoroutineScope) =
        startFullDeckAudit(scope, themeNames = listOf("dark")).join()

    @Test
    fun `new findings are listed at the new places of slides that moved`() = assertEquals(
        moved,
        placesAfter {
            moveSlides()
            mergePlaybackPerformanceInsights(measured)
        },
    )

    @Test
    fun `a slide check moves the findings that it keeps`() = assertEquals(
        moved,
        placesAfter {
            mergePlaybackPerformanceInsights(measured)
            moveSlides()
            checkSlideNow()
        },
    )

    @Test
    fun `a deck check moves the findings that it keeps`() = assertEquals(
        moved,
        placesAfter { scope ->
            mergePlaybackPerformanceInsights(measured)
            moveSlides()
            checkDeckNow(scope)
        },
    )

    @Test
    fun `slides that move during a slide check take their findings with them`() = assertEquals(
        moved,
        placesAfter { scope ->
            checkDeckNow(scope)
            mergePlaybackPerformanceInsights(measured)
            afterSingleSlideCheck = { moveSlides() }
            checkSlideNow()
        },
    )

    @Test
    fun `findings keep their places when no slide moved`() = assertEquals(
        unmoved,
        placesAfter { scope ->
            mergePlaybackPerformanceInsights(measured)
            checkSlideNow()
            checkDeckNow(scope)
            checkSlideNow()
        },
    )
}
