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
import dev.sebastiano.ciacola.inspector.lint.stableSuppressedEntryKey
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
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
 * tags, click `Send to Review`, and `Suppress…` -> `Suppressed` -> `Restore` round-trip.
 */
class InsightsIssuesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun insightsFilterOverlaySendToReviewAndSuppressRestoreEndToEnd(): Unit =
        runSpectreTest(timeout = 90.seconds) {
            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                windowSize = DpSize(1360.dp, 880.dp),
                timelineDocked = true,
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

                // Reopen ⋯ menu -> Suppress… -> save -> verify Suppressed -> Restore.
                automator.moveTo(row)
                settle()
                val moreBtn2 = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-more-${insight.id}"))
                automator.click(moreBtn2)
                automator.waitUntil(description = "More actions popup renders Suppress…", timeout = 8.seconds) {
                    automator.findByText("Suppress…", exact = true).isNotEmpty()
                }
                val suppressItem = automator.findByText("Suppress…", exact = true).first()
                awtClick(suppressItem.centerOnScreen)
                automator.waitUntil(description = "Suppress popup opens", timeout = 8.seconds) {
                    automator.findOneByTestTag("ciacola-suppress-confirm") != null
                }

                val confirmBtn = checkNotNull(automator.findOneByTestTag("ciacola-suppress-confirm"))
                awtClick(confirmBtn.centerOnScreen)
                automator.waitUntil(description = "Insight suppressed", timeout = 8.seconds) {
                    lintController.issues.none { it.id == insight.id }
                }

                val suppressedToggle = checkNotNull(automator.findOneByTestTag("ciacola-doc-lint-suppressed-toggle"))
                automator.click(suppressedToggle)
                settle()

                val savedEntry = lintController.effectiveIgnoreStore()!!.load().ignores.first {
                    it.scope == InsightsIgnoreScope.Element && it.nodeId == "spectre-emoji-headline"
                }
                val key = stableSuppressedEntryKey(savedEntry)
                val suppressedRow = checkNotNull(automator.findOneByTestTag("ciacola-suppressed-row-$key"))
                automator.moveTo(suppressedRow)
                settle()
                val restoreBtn = checkNotNull(automator.findOneByTestTag("ciacola-suppressed-restore-$key"))
                automator.click(restoreBtn)

                automator.waitUntil(description = "Insight restored", timeout = 15.seconds) {
                    lintController.effectiveIgnoreStore()!!.load().ignores.none { it.nodeId == "spectre-emoji-headline" } &&
                        lintController.issues.any { it.nodeId == "spectre-emoji-headline" }
                }
                assertTrue(lintController.insightCount > 0)
            }
        }
}
