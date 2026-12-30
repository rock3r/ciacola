package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** An animation in a group that is not on the slide: what the Issues panel says, and where its row leads. */
@OptIn(ExperimentalTestApi::class)
class HiddenContainerIssueRowTest {

    private val code = "BUILD_CONTAINER_NOT_ON_SLIDE"

    private fun doc(childBuild: Build, groupBuild: Build) = DeckDocument(
        id = "hidden-group",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "intro"),
            SlideSpec(
                id = "s2",
                beats = List(4) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "grp-1",
                        name = "Price card",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 900.0, h = 400.0),
                        stack = ContainerPayload(
                            children = listOf(
                                NodeSpec(
                                    id = "txt-1",
                                    frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 120.0),
                                    text = TextPayload(value = RichTextValue.Plain("Half price"), size = 60.0),
                                    builds = listOf(childBuild),
                                ),
                            ),
                        ),
                        builds = listOf(groupBuild),
                    ),
                ),
            ),
        ),
    )

    private val shakesTooEarly = doc(
        Build.Emphasis(beat = 2, effect = "jiggle", durationMs = 300),
        Build.Enter(beat = 3, effect = "dissolve", durationMs = 300),
    )

    @Test
    fun theDeckCheckAndTheSlideCheckNameTheStepAndTheElement() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            val checks = mapOf(
                "deck" to engine.lintFullDeck(shakesTooEarly, includeStructuralInsights = false),
                "slide" to engine.lintSingleSlide(shakesTooEarly, 1, includeStructuralInsights = false),
            )
            for ((check, report) in checks) {
                val issue = report.issues.filter { it.code == code }.let { found ->
                    assertEquals(1, found.size, "$check: ${report.issues}")
                    found.single()
                }
                assertEquals(LintSeverity.Warning, issue.severity, check)
                assertEquals(listOf("s2", 2, "txt-1"), listOf(issue.slideId, issue.beatIndex, issue.nodeId), check)
            }
        }
    }

    @Test
    fun theSentenceUsesTheNamesAndStepsThatTheTimelineShows() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            fun sentence(deck: DeckDocument) = runBlocking {
                engine.lintSingleSlide(deck, 1, includeStructuralInsights = false).issues.filter { it.code == code }
                    .map { plainLintSentence(it, deck) }
            }
            assertEquals(
                listOf(
                    "The Emphasis animation of \u201CHalf price\u201D on Build Step 3 doesn\u2019t show: " +
                        "\u201CPrice card\u201D, which contains it, isn\u2019t on the slide then.",
                ),
                sentence(shakesTooEarly),
            )
            val onFirstStep = doc(
                Build.Exit(beat = 0, effect = "dissolve", durationMs = 300),
                Build.Enter(beat = 1, effect = "dissolve", durationMs = 300),
            )
            assertEquals(
                listOf(
                    "The Exit animation of \u201CHalf price\u201D on Build Step 1 doesn\u2019t show: " +
                        "\u201CPrice card\u201D, which contains it, isn\u2019t on the slide then.",
                ),
                sentence(onFirstStep),
            )
        }
    }

    @Test
    fun clickingTheRowLeadsToTheStepAndTheElement() = runComposeUiTest {
        val store = DeckDocumentStore(shakesTooEarly, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val jumps = mutableListOf<DocumentLintIssue>()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1100.dp, 500.dp)) {
                    DocumentDeckLintPanel(
                        controller = controller,
                        currentSlideIndex = 1,
                        autoAuditCurrentSlide = false,
                        onJumpToIssue = { jumps += it },
                    )
                }
            }
        }
        runBlocking { controller.lintSlideNow(slideIndex = 1, themeNames = listOf("dark")) }
        waitForIdle()
        val issue = controller.issues.single { it.code == code }
        onNodeWithTag("ciacola-doc-lint-sentence-${issue.id}", useUnmergedTree = true)
            .assertTextEquals(plainLintSentence(issue, store.document))
        onNodeWithTag("ciacola-doc-lint-issue-${issue.id}", useUnmergedTree = true).performClick()
        waitForIdle()
        val jump = jumps.single()
        assertEquals(listOf("s2", 2, "txt-1"), listOf(jump.slideId, jump.beatIndex, jump.selectableNodeId(store.document)))
    }
}
