package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalPathApi::class)
class InsightsTrendStoreTest {

    private fun slide(id: String, text: String) = SlideSpec(
        id = id,
        title = id,
        beats = listOf(BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id:body",
                frame = FrameSpec(x = 80.0, y = 140.0, w = 900.0, h = 120.0),
                text = TextPayload(value = RichTextValue.Plain(text), style = "body"),
            ),
        ),
    )

    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "trend/deck", title = "Trend", slides = slides.toList())

    private fun issue(id: String, slideId: String, source: DocumentLintSource = DocumentLintSource.StructuralInsight) =
        DocumentLintIssue(
            id = id,
            code = id.substringBefore(':'),
            severity = LintSeverity.Insight,
            source = source,
            slideIndex = 0,
            slideId = slideId,
            title = id,
            detail = "",
        )

    private fun withTempDir(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("insights-trend-test")
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `snapshots hash slides, skip optional-run findings and diff resolved and new findings`() {
        val before = deck(slide("a", "One"), slide("b", "Two"))
        val after = deck(slide("a", "One"), slide("b", "Two, edited"))
        val first = InsightsTrend.snapshot(
            document = before,
            issues = listOf(
                issue("x:a", "a"),
                issue("y:b", "b"),
                issue("v:a", "a", DocumentLintSource.VisualInsight),
                issue("p:b", "b", DocumentLintSource.PlaybackPerformance),
            ),
            origin = InsightsTrend.ORIGIN_STUDIO,
            level = InsightsLevel.Structure,
            recordedAtMillis = 1_000,
        )
        assertEquals(listOf("x:a", "y:b"), first.findings.map { it.id })
        assertEquals(mapOf("insight/StructuralInsight" to 2), first.openByCategory)
        assertEquals(InsightsTrend.slideHash(before.slides[0]), first.slideHashes["a"])

        val second = InsightsTrend.snapshot(
            document = after,
            issues = listOf(issue("x:a", "a"), issue("z:b", "b", DocumentLintSource.CopyInsight)),
            origin = InsightsTrend.ORIGIN_STUDIO,
            level = InsightsLevel.Structure,
            recordedAtMillis = 2_000,
        )
        assertNotEquals(first.deckFingerprint, second.deckFingerprint)
        val delta = InsightsTrend.delta(first, second)
        assertEquals(1, delta.resolvedCount)
        assertEquals(1, delta.newCount)
        assertEquals(2, delta.openCount)
        assertEquals(1, delta.unchangedSlideCount)
        assertEquals(1, delta.changedSlideCount)
        assertEquals(mapOf("insight/StructuralInsight" to 1), delta.resolvedByCategory)
        assertEquals("1 resolved · 1 new since last check", InsightsTrend.summary(delta))
        assertEquals("No change since last check", InsightsTrend.summary(InsightsTrend.delta(second, second)))
    }

    @Test
    fun `store round-trips, compares only like with like and prunes to the retention limit`() = withTempDir { root ->
        val store = InsightsTrendStore(root, retention = 3)
        val doc = deck(slide("a", "One"))
        fun snap(at: Long, issues: List<DocumentLintIssue>, origin: String = InsightsTrend.ORIGIN_STUDIO, level: InsightsLevel = InsightsLevel.All) =
            InsightsTrend.snapshot(doc, issues, origin, level, recordedAtMillis = at)

        assertNull(store.record(snap(1, listOf(issue("x:a", "a"), issue("y:a", "a")))), "First snapshot has no delta")
        // A CLI run and a Structure run never diff against the Studio All history.
        assertNull(store.record(snap(2, emptyList(), origin = InsightsTrend.ORIGIN_CLI)))
        assertNull(store.record(snap(3, emptyList(), level = InsightsLevel.Structure)))
        val delta = assertNotNull(store.record(snap(4, listOf(issue("x:a", "a")))))
        assertEquals(1L, delta.previousRecordedAtMillis)
        assertEquals(1, delta.resolvedCount)
        assertEquals(0, delta.newCount)

        val kept = store.list(doc.id)
        assertEquals(listOf(2L, 3L, 4L), kept.map { it.recordedAtMillis }, "Oldest snapshot pruned")
        assertEquals(snap(4, listOf(issue("x:a", "a"))), kept.last())
        assertEquals("trend_deck", store.deckDir(doc.id).name, "Deck ID is made file-name safe")

        // Unreadable and newer-format files are ignored rather than failing the history.
        Files.writeString(store.deckDir(doc.id).resolve("0000000000005-studio-all.json"), "{ not json")
        Files.writeString(
            store.deckDir(doc.id).resolve("0000000000006-studio-all.json"),
            """{"format": 99, "deckId": "trend/deck"}""",
        )
        assertEquals(listOf(2L, 3L, 4L), store.list(doc.id).map { it.recordedAtMillis })
    }
}
