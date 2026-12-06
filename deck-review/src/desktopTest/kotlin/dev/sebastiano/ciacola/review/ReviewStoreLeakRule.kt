package dev.sebastiano.ciacola.review

import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Closes the [ReviewCommentStore]s a test opens, and fails the test if it leaves any other store
 * open (#288).
 *
 * A store that nobody closes keeps its IO scope and its watcher running into the next test. If
 * the test has already deleted the store's folder by then, that IO can throw, and the next test
 * fails with `UncaughtExceptionsBeforeTest`.
 *
 * Wrap each store the test creates in [track]. The rule closes tracked stores after the test and
 * waits for their pending IO. A test that deletes the store's folder must call [closeAll] before it
 * deletes the folder. After the test, the rule compares [ReviewCommentStore.openStoreCount] with
 * the count before the test, and fails the test if the count went up.
 *
 * `:deck` and `:deck-review` each keep a copy of this file, because the two modules share no test
 * sources. Keep the copies the same.
 */
class ReviewStoreLeakRule : TestRule {
    private val tracked = ConcurrentLinkedQueue<ReviewCommentStore>()

    /** Registers [store] to be closed after the test, and returns it. */
    fun track(store: ReviewCommentStore): ReviewCommentStore = store.also(tracked::add)

    /** Closes every tracked store now and waits for its pending IO. Safe to call more than once. */
    fun closeAll() {
        while (true) {
            val store = tracked.poll() ?: break
            runBlocking { store.closeAndAwait() }
        }
    }

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val openBefore = ReviewCommentStore.openStoreCount
            try {
                base.evaluate()
            } finally {
                closeAll()
            }
            val leaked = ReviewCommentStore.openStoreCount - openBefore
            if (leaked > 0) {
                throw AssertionError(
                    "${description.displayName} left $leaked ReviewCommentStore(s) open. " +
                        "Close each store, or wrap it in ReviewStoreLeakRule.track().",
                )
            }
        }
    }
}
