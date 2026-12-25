package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideSearchTextProvider
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.overview.OverviewMatchSnippet
import dev.bnorm.storyboard.easel.overview.OverviewSlideSearchText
import dev.bnorm.storyboard.easel.overview.OverviewState
import dev.bnorm.storyboard.easel.overview.filterOverviewSlideColumns
import dev.bnorm.storyboard.easel.overview.overviewMatchSnippet
import dev.bnorm.storyboard.easel.overview.overviewSlideLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class QuickJumpTextSearchTest {
    private val state = OverviewState.of(
        Storyboard.build(title = "TextSearch") {
            repeat(30) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
        },
    )

    private val titles: (Int) -> String? = { idx ->
        when (idx) {
            2 -> "Vanishing points"
            else -> null
        }
    }

    private val searchText: (Int) -> OverviewSlideSearchText? = { idx ->
        when (idx) {
            23 -> OverviewSlideSearchText(body = "TAKE ADVANTAGE\nOF COMPOSE!")
            5 -> OverviewSlideSearchText(body = "Plain body", notes = "Remember to pause for the vanity metrics before the demo starts")
            9 -> OverviewSlideSearchText(body = "Nothing to see here")
            else -> null
        }
    }

    @Test
    fun titleThatStartsWithTheSlideNumberKeepsItsWords() {
        val titled: (Int) -> String? = { listOf("Slide 10", "Slide 2nd chance", "Slide 3 · Results", "Slide 4").getOrNull(it) }
        val labels = state.columns.take(4).map { overviewSlideLabel(it, titled) }
        assertEquals(listOf("Slide 10", "Slide 2nd chance", "Results", "Slide 4"), labels)
    }

    @Test
    fun titleWithADotInItIsShownInFull() {
        val expected = listOf("node.js", "build.gradle", "kotlinx.coroutines", "jetbrains.com", "node.js")
        val titled: (Int) -> String? = { (expected.dropLast(1) + "Slide 5 · node.js").getOrNull(it) }
        assertEquals(expected, state.columns.take(5).map { overviewSlideLabel(it, titled) })
    }

    @Test
    fun decimalNumberAfterSlideIsPartOfTheTitle() {
        val titled: (Int) -> String? = { listOf("Slide 1.5 improvements", "Slide 2,5 times faster").getOrNull(it) }
        val labels = state.columns.take(2).map { overviewSlideLabel(it, titled) }
        assertEquals(listOf("Slide 1.5 improvements", "Slide 2,5 times faster"), labels)
    }

    @Test
    fun rawKeysAndNumberPrefixesAreStillCleaned() {
        val titled: (Int) -> String? = {
            listOf("Slide 1: Title", "slides.s07SomeName", "njpt.s01", "shaders.trippyKaleidoscope").getOrNull(it)
        }
        val labels = state.columns.take(4).map { overviewSlideLabel(it, titled) }
        assertEquals(listOf("Title", "S 07Some Name", "S 01", "Trippy Kaleidoscope"), labels)
    }

    @Test
    fun bodyTextMatchesRankAfterTitlesAndBeforeNotes() {
        val matches = filterOverviewSlideColumns(state.columns, "van", titles, searchText).map { it.index }
        assertEquals(listOf(2, 23, 5), matches, "title match first, then body text, then notes")
    }

    @Test
    fun withoutSearchTextOnlyTitlesAndNumbersMatch() {
        assertEquals(listOf(2), filterOverviewSlideColumns(state.columns, "van", titles).map { it.index })
    }

    @Test
    fun bodyMatchingIgnoresCaseAndLineBreaks() {
        val matches = filterOverviewSlideColumns(state.columns, "advantage of compose", titles, searchText)
        assertEquals(listOf(23), matches.map { it.index })
    }

    @Test
    fun snippetShowsTheBodyMatchOnOneLine() {
        assertEquals(
            OverviewMatchSnippet(text = "TAKE ADVANTAGE OF COMPOSE!", fromNotes = false, match = 5..13),
            overviewMatchSnippet(state.columns[23], "advantage", titles, searchText),
        )
    }

    @Test
    fun snippetFromNotesKeepsTheMatchNearTheStart() {
        val snippet = overviewMatchSnippet(state.columns[5], "vanity", titles, searchText)
        assertEquals(OverviewMatchSnippet(text = "…for the vanity metrics before the demo starts", fromNotes = true, match = 9..14), snippet)
    }

    @Test
    fun snippetStaysOnTheMatchWhenLowercasingChangesLength() {
        // "İ" lowercases to two chars, so an index taken on the lowercased text would land one char late.
        val text: (Int) -> OverviewSlideSearchText? = { idx ->
            if (idx == 7) OverviewSlideSearchText(body = "İİİİ vanity") else null
        }
        assertEquals(
            OverviewMatchSnippet(text = "İİİİ vanity", fromNotes = false, match = 5..10),
            overviewMatchSnippet(state.columns[7], "vanity", titles, text),
        )
        val long: (Int) -> OverviewSlideSearchText? = { idx ->
            if (idx == 7) OverviewSlideSearchText(body = "İ".repeat(40) + " vanity metrics") else null
        }
        assertEquals(
            OverviewMatchSnippet(text = "…vanity metrics", fromNotes = false, match = 1..6),
            overviewMatchSnippet(state.columns[7], "vanity", titles, long),
        )
    }

    @Test
    fun accentsDoNotMatterInTheQueryOrTheSlide() {
        val accented: (Int) -> String? = { listOf("Perché Compose", "Perche\u0301 no", "Perche si", "Altro").getOrNull(it) }
        val text: (Int) -> OverviewSlideSearchText? = { idx ->
            when (idx) {
                10 -> OverviewSlideSearchText(body = "PERCHÉ ORA")
                11 -> OverviewSlideSearchText(body = "", notes = "Dire perche\u0301")
                else -> null
            }
        }
        for (query in listOf("perche", "perché", "perche\u0301", "PERCHÉ")) {
            val matches = filterOverviewSlideColumns(state.columns, query, accented, text).map { it.index }
            assertEquals(listOf(0, 1, 2, 10, 11), matches, "query '$query'")
        }
    }

    @Test
    fun snippetMarksTheWholeWordWhenItsAccentIsASeparateMark() {
        val text: (Int) -> OverviewSlideSearchText? = { idx ->
            if (idx == 7) OverviewSlideSearchText(body = "Una citta\u0300 vivace") else null
        }
        assertEquals(
            OverviewMatchSnippet(text = "Una citta\u0300 vivace", fromNotes = false, match = 4..9),
            overviewMatchSnippet(state.columns[7], "città", titles, text),
        )
    }

    @Test
    fun arrowsInTheStripStayOnTheResultsItShows() = runComposeUiTest {
        val deck = Storyboard.build(title = "StripArrows") {
            repeat(12) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
        }
        lateinit var animatic: Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            Box(Modifier.size(1_100.dp, 720.dp)) {
                EaselOverview(animatic = animatic, visibility = visibility, slideTitle = { "Topic ${it + 1}" }) {
                    Easel(animatic)
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        val input = onNodeWithTag("easel-overview-quick-jump-input", useUnmergedTree = true)
        input.performTextInput("topic")
        waitForIdle()
        onNodeWithTag("easel-overview-quick-jump-result-7", useUnmergedTree = true).assertExists()
        onNodeWithTag("easel-overview-quick-jump-result-8", useUnmergedTree = true).assertDoesNotExist()

        input.performKeyInput { repeat(10) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        input.performKeyInput { pressKey(Key.Enter) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(7, animatic.currentIndex.sceneIndex, "Down stops on the last result the strip shows")
    }

    @Test
    fun enterInAnEmptyFieldOpensTheCurrentSlide() = runComposeUiTest {
        val deck = Storyboard.build(title = "EmptyEnter") {
            repeat(12) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
        }
        lateinit var animatic: Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck }, initialIndex = Storyboard.Index(5, 0))
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            Box(Modifier.size(1_100.dp, 720.dp)) {
                EaselOverview(animatic = animatic, visibility = visibility, slideTitle = { "Topic ${it + 1}" }) {
                    Easel(animatic)
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        val input = onNodeWithTag("easel-overview-quick-jump-input", useUnmergedTree = true)
        input.performKeyInput { pressKey(Key.Enter) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        input.assertDoesNotExist()
        assertEquals(5, animatic.currentIndex.sceneIndex)
    }

    @Test
    fun noSnippetForTitleOrNumberMatchesOrBlankQueries() {
        assertNull(overviewMatchSnippet(state.columns[2], "vanishing", titles, searchText), "title matches need no snippet")
        assertNull(overviewMatchSnippet(state.columns[23], "24", titles, searchText), "number matches need no snippet")
        assertNull(overviewMatchSnippet(state.columns[23], "  ", titles, searchText))
        assertNull(overviewMatchSnippet(state.columns[9], "advantage", titles, searchText), "no match, no snippet")
    }

    @Test
    fun quickJumpFindsSlideTextAndShowsWhereItMatched() = runComposeUiTest {
        val deck = Storyboard.build(title = "TextSearchUi") {
            repeat(30) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
        }
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            CompositionLocalProvider(LocalOverviewSlideSearchTextProvider provides searchText) {
                Box(Modifier.size(1_100.dp, 720.dp)) {
                    EaselOverview(animatic = animatic, visibility = visibility, slideTitle = titles) {
                        Easel(animatic)
                    }
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        onNodeWithTag("easel-overview-quick-jump-input", useUnmergedTree = true).performTextInput("advantage")
        waitForIdle()

        // Grid: the body-text match shows with its snippet; the count reflects it.
        onNodeWithTag("easel-overview-quick-jump-count", useUnmergedTree = true).assertTextEquals("1/30")
        onNodeWithTag("easel-overview-grid-snippet-23", useUnmergedTree = true)
            .assertTextEquals("TAKE ADVANTAGE OF COMPOSE!")

        // Strip: the result chip carries the same snippet, and notes matches are marked.
        onNodeWithTag("easel-overview-strip-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("easel-overview-quick-jump-snippet-23", useUnmergedTree = true)
            .assertTextEquals("TAKE ADVANTAGE OF COMPOSE!")
    }
}
