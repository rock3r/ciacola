package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking

/** A hidden Insight stays hidden when its element gets another id. */
class HideRuleFollowingTest {
    private val dir = Files.createTempDirectory("hide-rule-following-")
    private val sidecar = dir.resolve("talk.insights-ignores.json")
    private val rules = InsightsIgnoreStore(sidecar, warn = {})
    private val controllers = mutableListOf<DocumentDeckLintController>()

    @AfterTest
    fun tearDown() {
        controllers.forEach { it.close() }
        dir.toFile().deleteRecursively()
    }

    // The emoji title gives an Insight that Hide can act on.
    private fun title(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = 120.0, w = 820.0, h = 90.0),
        text = TextPayload(
            value = RichTextValue.Plain("🚀 Ship faster without ceremony"),
            color = "foreground",
            size = 64.0,
            style = "title",
        ),
    )

    /** Slides `s1` and `s2` both have an element `title`; `again` is a reprise of `s1`. */
    private fun controller(ownerContext: CoroutineContext = Dispatchers.Unconfined): DocumentDeckLintController {
        val document = DeckDocument(
            id = "talk",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = mapOf("background" to "#111827", "foreground" to "#F8FAFC"),
                ),
            ),
            slides = listOf(
                SlideSpec(id = "s1", title = "Opening", background = Fill.Solid("background"), nodes = listOf(title("title"))),
                SlideSpec(id = "s2", title = "Second", background = Fill.Solid("background"), nodes = listOf(title("title"))),
                SlideSpec(id = "again", reprise = "s1"),
            ),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, deckDir = dir, ignoreStore = rules, ownerContext = ownerContext)
        store.onDocumentCommitted = { before, after, _ -> controller.followDeckChange(before, after) }
        return controller.also { controllers += it }
    }

    private fun DocumentDeckLintController.rename(from: String, to: String) =
        assertTrue(store.edit("Rename element id") { NodeKeyEdits.renameNode(it, "s1", from, to) })

    private fun DocumentDeckLintController.check() = runBlocking { lintSlideNow(0, listOf("dark")) }

    private fun rule(nodeId: String?, slideId: String? = "s1", rule: String = "RULE", note: String? = null) = InsightsIgnoreEntry(
        rule = rule,
        scope = when {
            nodeId != null -> InsightsIgnoreScope.Element
            slideId != null -> InsightsIgnoreScope.Slide
            else -> InsightsIgnoreScope.Deck
        },
        slideId = slideId,
        nodeId = nodeId,
        note = note,
    )

    private fun save(vararg entries: InsightsIgnoreEntry) = entries.forEach { assertTrue(rules.addIgnore(it)) }
    private fun saved() = rules.load().ignores.toSet()
    private fun savedNodeIds() = rules.load().ignores.map { it.nodeId }

    @Test
    fun aHiddenInsightStaysHiddenThroughARenameItsUndoAndItsRedo() {
        val controller = controller()
        controller.check()
        val insight = controller.issues.first { it.code == StructuralInsightRules.EMOJI_AS_ICON && it.slideId == "s1" }
        assertTrue(controller.hideInsight(insight) is InsightsIgnoreUpdateResult.Updated)

        fun assertHiddenOn(id: String) {
            assertEquals(listOf<String?>(id), savedNodeIds())
            // Before the next check, the list still has the finding of the last one.
            repeat(2) {
                assertTrue(controller.issues.none { it.code == insight.code && it.slideId == "s1" }, "not listed on $id")
                assertEquals(listOf<String?>(id), controller.hiddenIssues.filter { it.code == insight.code }.map { it.nodeId })
                controller.check()
            }
        }
        controller.rename("title", "hero")
        assertHiddenOn("hero")
        controller.store.undo()
        assertHiddenOn("title")
        controller.store.redo()
        assertHiddenOn("hero")
    }

    @Test
    fun onlyTheRulesOfTheRenamedElementChange() {
        val others = listOf(rule("title", slideId = "s2"), rule(null), rule(null, slideId = null))
        save(rule("title"), rule("title", slideId = "again"), *others.toTypedArray())
        controller().rename("title", "hero")
        assertEquals((others + rule("hero") + rule("hero", slideId = "again")).toSet(), saved())
    }

    @Test
    fun undoLeavesTheRulesOfADeletedElementOnTheIdThatTheRenameTook() {
        val before = listOf(
            rule("title", note = "own"),
            rule("gone", note = "of the deleted element"),
            rule("gone", rule = "ONLY_GONE"),
            rule("title", rule = "ONLY_TITLE"),
        )
        save(*before.toTypedArray())
        val controller = controller()
        controller.rename("title", "gone")
        assertEquals(setOf(rule("gone", note = "own"), rule("gone", rule = "ONLY_GONE"), rule("gone", rule = "ONLY_TITLE")), saved())
        controller.store.undo()
        assertEquals(before.toSet(), saved())
    }

    @Test
    fun aRenameThatCouldNotBeSavedHidesInStudioAndIsSavedLater() {
        save(rule("title"))
        val controller = controller()
        check(sidecar.toFile().setWritable(false)) { "could not make the test file read-only" }
        try {
            controller.rename("title", "hero")
            assertEquals("hero", controller.store.document.slides.first().nodes.single().id, "the deck keeps the new id")
            assertNotNull(controller.hideRulesNotice)
            assertEquals(listOf<String?>("title"), savedNodeIds())
            assertEquals(listOf<String?>("hero"), controller.hideRules.ignores.map { it.nodeId })
        } finally {
            sidecar.toFile().setWritable(true)
        }
        controller.rename("hero", "headline")
        assertNull(controller.hideRulesNotice)
        assertEquals(listOf<String?>("headline"), savedNodeIds())
    }

    /** An Id field saves when it is disposed, which can be while the deck closes. */
    @Test
    fun aRenameWhileTheDeckClosesIsSaved() {
        save(rule("title"))
        val neverRuns = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        val controller = controller(ownerContext = neverRuns)
        controller.rename("title", "hero")
        controller.close()
        assertEquals(listOf<String?>("hero"), savedNodeIds(), "close saves the rename that still waits")
        controller.rename("hero", "headline")
        assertEquals(listOf<String?>("headline"), savedNodeIds(), "a rename after close is saved at once")
    }
}
