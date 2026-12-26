package dev.sebastiano.ciacola.inspector.lint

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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

/** Slow playback was measured on the slide as it was: the finding goes when what the slide plays changes. */
class PlaybackInsightLeavesWithItsSlideTest {

    private val deck = DeckDocument(
        id = "playback-insight",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s",
                nodes = listOf(
                    NodeSpec(
                        id = "body",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Slow"), size = 40.0),
                    ),
                ),
            ),
        ),
    )

    private val measured = DocumentDeckPlaybackInsights.buildIssues(
        document = deck,
        hotspots = listOf(
            PlaybackHotspotReport(
                slideId = "s", beatIndex = 0, sampleCount = 18, activeWindowMs = 540.0, p95FrameMs = 28.5, p95RenderWorkMs = 26.0,
                maxFrameMs = 31.0, effectiveFps = 35.1, maxConsecutiveSlowFrames = 6, reason = PlaybackDropReason.ConsecutiveSlowFrames,
            ),
        ),
        themeName = "dark",
    )

    /** How many of the measured findings are left after [edit], once a check of the slide and once a check of the deck has run. */
    private fun leftAfter(edit: (SlideSpec) -> SlideSpec): List<Int> = runBlocking {
        val checks = listOf<suspend DocumentDeckLintController.(CoroutineScope) -> Unit>(
            { lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) },
            { scope -> startFullDeckAudit(scope, themeNames = listOf("dark")).join() },
        )
        checks.map { check ->
            val controller = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
            try {
                controller.mergePlaybackPerformanceInsights(measured)
                controller.store.edit("Edit") { doc -> doc.copy(slides = doc.slides.map(edit)) }
                controller.check(this)
                controller.allIssues.count { it.source == DocumentLintSource.PlaybackPerformance }
            } finally {
                controller.close()
            }
        }
    }

    @Test
    fun `the finding goes when an element of the slide is removed`() =
        assertEquals(listOf(0, 0), leftAfter { it.copy(nodes = emptyList()) })

    @Test
    fun `the finding stays when only the speaker notes change`() =
        assertEquals(listOf(1, 1), leftAfter { it.copy(beats = listOf(BeatSpec(notes = "Breathe"))) })
}
