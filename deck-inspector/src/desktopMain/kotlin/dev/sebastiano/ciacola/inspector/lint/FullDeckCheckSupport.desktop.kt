package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocumentIssue
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

/**
 * The thread that runs full-deck checks, away from the UI thread.
 *
 * It is one low-priority daemon thread. One thread is enough: a controller runs one engine call at a
 * time, and one thread keeps the CPU time of each check slice on one clock (see [LintSliceRecorder]).
 * The thread stops after [IDLE_KEEP_ALIVE_SECONDS] without work and starts again for the next check.
 */
internal object DeckCheckDispatcher {
    private const val IDLE_KEEP_ALIVE_SECONDS: Long = 30L

    private val executor = ThreadPoolExecutor(
        1,
        1,
        IDLE_KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        java.lang.Thread.ofPlatform()
            .name("ciacola-deck-check-", 0)
            .daemon(true)
            .priority(java.lang.Thread.MIN_PRIORITY)
            .factory(),
    ).apply { allowCoreThreadTimeOut(true) }

    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
}

/** What a full-deck check reads from the controller, captured on the UI thread before the check starts. */
internal class FullDeckCheckInput(
    val document: DeckDocument,
    val deckDir: Path?,
    val assetsDir: Path?,
    val externalEditWarnings: List<DocumentIssue>,
)

/** Thrown on the check's thread when an edit made the checked document stale. */
internal class StaleFullDeckCheck : RuntimeException(null, null, false, false)

/**
 * Carries the progress of a full-deck check from its thread to [scope], the UI side that owns the
 * progress state. Updates that arrive faster than [scope] runs them merge into one: only the latest
 * value is applied. After [close], pending updates are dropped.
 */
internal class FullDeckProgressSink(
    private val scope: CoroutineScope,
    private val apply: (Float) -> Unit,
) {
    private val latest = AtomicReference<Float?>(null)
    private val closed = AtomicBoolean(false)

    fun post(value: Float) {
        if (closed.get()) return
        if (latest.getAndSet(value) == null) {
            scope.launch {
                val next = latest.getAndSet(null)
                if (next != null && !closed.get()) apply(next)
            }
        }
    }

    fun close() {
        closed.set(true)
    }
}
