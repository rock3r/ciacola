package dev.sebastiano.ciacola.review

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** The open-store count and the rule that uses it to catch a test that leaves a store open (#288). */
class ReviewStoreLeakRuleTest {

    private fun newStore(dir: Path) = ReviewCommentStore(
        storyboardDir = dir,
        workspaceRoot = dir,
        envProvider = { null },
        systemPropertyProvider = { null },
    )

    private fun withTempDir(block: (Path) -> Unit) {
        val dir = Files.createTempDirectory("review-store-leak-rule")
        try {
            block(dir)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun ReviewStoreLeakRule.run(name: String, body: () -> Unit) =
        apply(
            object : Statement() {
                override fun evaluate() = body()
            },
            Description.createTestDescription(ReviewStoreLeakRuleTest::class.java, name),
        ).evaluate()

    @Test
    fun openStoreCountGoesUpOnCreateAndDownOnTheFirstCloseOnly() = withTempDir { dir ->
        val before = ReviewCommentStore.openStoreCount
        val store = newStore(dir)
        assertEquals(before + 1, ReviewCommentStore.openStoreCount)
        runBlocking { store.closeAndAwait() }
        assertEquals(before, ReviewCommentStore.openStoreCount)
        store.close()
        assertEquals(before, ReviewCommentStore.openStoreCount, "a second close must not count twice")
    }

    @Test
    fun theRuleFailsATestThatLeavesAStoreOpen() = withTempDir { dir ->
        var leaked: ReviewCommentStore? = null
        try {
            val failure = assertFailsWith<AssertionError> {
                ReviewStoreLeakRule().run("leaksAStore") { leaked = newStore(dir) }
            }
            assertTrue(
                failure.message.orEmpty().contains("leaksAStore") &&
                    failure.message.orEmpty().contains("left 1 ReviewCommentStore(s) open"),
                "unexpected message: ${failure.message}",
            )
        } finally {
            leaked?.let { runBlocking { it.closeAndAwait() } }
        }
    }

    @Test
    fun theRuleClosesTrackedStoresAndThenPasses() = withTempDir { dir ->
        val before = ReviewCommentStore.openStoreCount
        val rule = ReviewStoreLeakRule()
        lateinit var store: ReviewCommentStore
        rule.run("tracksItsStore") { store = rule.track(newStore(dir)) }
        assertTrue(store.closed.get(), "the rule must close a tracked store after the test")
        assertEquals(before, ReviewCommentStore.openStoreCount)
    }
}
