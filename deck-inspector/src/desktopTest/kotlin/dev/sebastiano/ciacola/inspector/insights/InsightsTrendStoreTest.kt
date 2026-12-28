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
            themeNames = listOf("dark"),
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
            themeNames = listOf("dark"),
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
        val store = InsightsTrendStore(root, retention = 4)
        val doc = deck(slide("a", "One"))
        fun snap(
            at: Long,
            issues: List<DocumentLintIssue>,
            origin: String = InsightsTrend.ORIGIN_STUDIO,
            level: InsightsLevel = InsightsLevel.All,
            themes: List<String> = listOf("light", "dark"),
        ) = InsightsTrend.snapshot(doc, issues, origin, level, themes, recordedAtMillis = at)

        assertNull(store.record(snap(1, listOf(issue("x:a", "a"), issue("y:a", "a")))), "First snapshot has no delta")
        // CLI, Structure and single-theme runs never diff against the Studio All history for both themes.
        assertNull(store.record(snap(2, emptyList(), origin = InsightsTrend.ORIGIN_CLI)))
        assertNull(store.record(snap(3, emptyList(), level = InsightsLevel.Structure)))
        assertNull(store.record(snap(4, emptyList(), themes = listOf("dark"))))
        val delta = assertNotNull(store.record(snap(5, listOf(issue("x:a", "a")), themes = listOf("dark", "light"))))
        assertEquals(1L, delta.previousRecordedAtMillis)
        assertEquals(1, delta.resolvedCount)
        assertEquals(0, delta.newCount)

        val kept = store.list(doc.id)
        assertEquals(listOf(2L, 3L, 4L, 5L), kept.map { it.recordedAtMillis }, "Oldest snapshot pruned")
        assertEquals(snap(5, listOf(issue("x:a", "a"))), kept.last())
        assertEquals(listOf("dark", "light"), kept.last().themes)
        assertEquals("trend_deck", store.deckDir(doc.id).name, "Deck ID is made file-name safe")

        // Unreadable and newer-format files are ignored rather than failing the history.
        Files.writeString(store.deckDir(doc.id).resolve("0000000000006-studio-all.json"), "{ not json")
        Files.writeString(
            store.deckDir(doc.id).resolve("0000000000007-studio-all.json"),
            """{"format": 99, "deckId": "trend/deck"}""",
        )
        assertEquals(listOf(2L, 3L, 4L, 5L), store.list(doc.id).map { it.recordedAtMillis })
    }

    @Test
    fun `many command line checks do not remove the snapshot that the next Studio check compares with`() =
        withTempDir { root ->
            val store = InsightsTrendStore(root, retention = 3)
            val doc = deck(slide("a", "One"))
            fun record(at: Long, origin: String, vararg issues: DocumentLintIssue) = store.record(
                InsightsTrend.snapshot(doc, issues.toList(), origin, InsightsLevel.All, listOf("dark"), at),
            )

            record(1, InsightsTrend.ORIGIN_STUDIO, issue("x:a", "a"))
            for (at in 2L..6L) record(at, InsightsTrend.ORIGIN_CLI)
            assertEquals(listOf(1L, 4L, 5L, 6L), store.list(doc.id).map { it.recordedAtMillis })

            val delta = assertNotNull(record(7, InsightsTrend.ORIGIN_STUDIO), "the earlier Studio check is still there")
            assertEquals(1L, delta.previousRecordedAtMillis)
            assertEquals(1, delta.resolvedCount)
            assertEquals(listOf(5L, 6L, 7L), store.list(doc.id).map { it.recordedAtMillis }, "it goes once a newer one exists")
        }

    @Test
    fun `a deck does not delete the history of another deck that shares its folder`() = withTempDir { root ->
        val store = InsightsTrendStore(root, retention = 2)
        val first = deck(slide("a", "One")).copy(id = "発表")
        val second = first.copy(id = "講演")
        assertEquals(store.deckDir(first.id), store.deckDir(second.id), "both ids give the same folder name")
        fun record(document: DeckDocument, at: Long) = store.record(
            InsightsTrend.snapshot(document, emptyList(), InsightsTrend.ORIGIN_STUDIO, InsightsLevel.All, listOf("dark"), at),
        )

        record(first, 1)
        record(first, 2)
        for (at in 3L..5L) record(second, at)

        assertEquals(listOf(1L, 2L), store.list(first.id).map { it.recordedAtMillis })
        assertEquals(listOf(4L, 5L), store.list(second.id).map { it.recordedAtMillis }, "its own history is pruned")
    }
}
