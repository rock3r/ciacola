package dev.sebastiano.ciacola.studio

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.LintSeverityFilter
import dev.sebastiano.ciacola.inspector.lint.plainLintSentence
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.createWritableDecksTempCopy
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule

/**
 * End-to-end Spectre test verifying Insights inside the Issues dock (`F8`), stage `I1` overlay
 * tags, click `Send to Review`, and the `Hide` -> `Show Hidden` -> `Unhide` round-trip.
 */
@OptIn(ExperimentalPathApi::class)
class InsightsIssuesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun insightsFilterOverlaySendToReviewAndHideUnhideEndToEnd(): Unit =
        runSpectreTest(timeout = 90.seconds) {
            // Hide writes a sidecar next to the deck file; the bundled deck is read-only.
            val decks = createWritableDecksTempCopy("ciacola-insights-hide-decks-")
            try {
                val studio = qa.launchStudio(
                    preset = DeckThemePreset.StageDark,
                    windowSize = DpSize(1360.dp, 880.dp),
                    timelineDocked = true,
                    deckId = "foundation",
                    decksDir = decks,
                )

                with(studio) {
                    settle()

                    // Add a slide headline that reliably triggers Tier 1 EmojiAsIcon insight cleanly.
                    onUi {
                        store.edit("Inject insight headline") { doc ->
                            val slides = doc.slides.toMutableList()
                            val first = slides.first()
                            val nodes = first.nodes + NodeSpec(
                                id = "spectre-emoji-headline",
                                frame = FrameSpec(x = 140.0, y = 260.0, w = 820.0, h = 88.0),
                                text = TextPayload(
                                    value = RichTextValue.Plain("\uD83D\uDE80 Ship cleanly"),
                                    color = "foreground",
                                    size = 56.0,
                                    style = "title",
                                ),
                            )
                            slides[0] = first.copy(nodes = nodes)
                            doc.copy(slides = slides)
                        }
                        studioWorkspace.showIssuesDock()
                        lintController.startFullDeckAudit(CoroutineScope(Dispatchers.Main), listOf("dark"))
                    }

                    automator.waitUntil(description = "Full-deck audit finishes with insight", timeout = 20.seconds) {
                        !lintController.isAuditing && lintController.insightCount > 0
                    }
                    settle()

                    val insight = lintController.issues.first {
                        it.severity == LintSeverity.Insight && it.nodeId == "spectre-emoji-headline"
                    }

                    // Jump to the insight's slide & beat so the stage displays its active beat overlay, then filter to Insights.
                    val insightsFilter = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-filter-insightsonly"))
                    automator.click(insightsFilter)
                    settle()
                    assertEquals(LintSeverityFilter.InsightsOnly, lintController.severityFilter)
                    onUi {
                        studioWorkspace.openNodeInElementInspector(
                            nodeId = insight.nodeId,
                            animatic = animatic,
                            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main),
                            sceneIndex = store.document.slides.filterNot { it.skipped }.indexOfFirst { it.id == insight.slideId },
                            beatIndex = insight.beatIndex,
                        )
                    }
                    settle()
                    automator.waitUntil(description = "Stage overlay badge for insight renders", timeout = 10.seconds) {
                        automator.findOneByTestTag("ciacola-lint-stage-tag-${insight.id}") != null
                    }
                    assertNotNull(automator.findOneByTestTag("ciacola-lint-stage-tag-${insight.id}"))

                    // Hover row -> open ⋯ menu -> click Send to Review.
                    val row = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-issue-${insight.id}"))
                    automator.moveTo(row)
                    settle()
                    val moreBtn = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-more-${insight.id}"))
                    automator.click(moreBtn)
                    automator.waitUntil(description = "More actions popup renders Send to Review", timeout = 8.seconds) {
                        automator.findByText("Send to Review", exact = true).isNotEmpty()
                    }
                    val reviewItem = automator.findByText("Send to Review", exact = true).first()
                    awtClick(reviewItem.centerOnScreen)

                    automator.waitUntil(description = "Review comment queued from Insight", timeout = 12.seconds) {
                        reviewStore.comments.toList().any {
                            it.nodeId == "spectre-emoji-headline" &&
                                it.note == plainLintSentence(insight, store.document)
                        }
                    }

                    // Reopen ⋯ menu -> Hide: the row leaves at once, with no dialog.
                    automator.moveTo(row)
                    settle()
                    val moreBtn2 = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-more-${insight.id}"))
                    automator.click(moreBtn2)
                    automator.waitUntil(description = "More actions popup renders Hide", timeout = 8.seconds) {
                        automator.findByText("Hide", exact = true).isNotEmpty()
                    }
                    val hideItem = automator.findByText("Hide", exact = true).first()
                    awtClick(hideItem.centerOnScreen)
                    automator.waitUntil(description = "Insight hidden", timeout = 8.seconds) {
                        lintController.issues.none { it.id == insight.id }
                    }
                    assertTrue(
                        lintController.effectiveIgnoreStore()!!.load().ignores.any {
                            it.scope == InsightsIgnoreScope.Element && it.nodeId == "spectre-emoji-headline"
                        },
                    )

                    // Show Hidden -> the dimmed row offers Unhide.
                    val showHidden = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-show-hidden"))
                    automator.click(showHidden)
                    settle()
                    val unhideBtn = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-unhide-${insight.id}"))
                    automator.click(unhideBtn)

                    automator.waitUntil(description = "Insight unhidden", timeout = 15.seconds) {
                        lintController.effectiveIgnoreStore()!!.load().ignores.none { it.nodeId == "spectre-emoji-headline" } &&
                            lintController.issues.any { it.nodeId == "spectre-emoji-headline" }
                    }
                    assertTrue(lintController.insightCount > 0)
                }
            } finally {
                decks.deleteRecursively()
            }
        }
}
