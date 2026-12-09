package dev.bnorm.storyboard.easel.export

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.nio.file.Path
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope

/** How an export run ended, as reported to an [ExportObserver]. */
enum class ExportOutcome { Succeeded, NoFileChosen, Cancelled, Failed }

/**
 * Receives one call when an export starts writing its file and one when the export run ends, for
 * example to write an app log. Both calls run on the export's thread, and an exception thrown by
 * the observer is ignored.
 */
interface ExportObserver {
    /** [kind] is `"PDF"`, `"MP4"` or `"Image"`; [details] lists the export parameters (size, pages, fps). */
    fun onExportStarted(kind: String, target: Path, details: String)

    /** [target] is `null` when no file was chosen; [error] is set when [outcome] is [ExportOutcome.Failed]. */
    fun onExportEnded(kind: String, target: Path?, durationMs: Long, outcome: ExportOutcome, error: Throwable?)
}

/**
 * Coordinates mutual exclusion, progress state, and cancellation across storyboard exporters
 * (PDF, MP4 video) so only one export runs at a time.
 */
class ExportCoordinator {
    var status by mutableStateOf<ExportStatus?>(null)
        internal set

    private var running by mutableStateOf(false)
    private var activeJob: Job? = null

    /** Told when each export starts and ends; `null` reports nothing. */
    var observer: ExportObserver? = null

    private var activeKind: String = ""
    private var activeTarget: Path? = null

    /** `true` from the moment an export is requested (file dialog included) until it ends. */
    val isExporting: Boolean get() = running

    /** Clears an [ExportStatus.Failed] status; a running export's progress is left alone. */
    fun dismissFailure() {
        if (status is ExportStatus.Failed) status = null
    }

    /** Requests cancellation of the currently running export, if any. */
    fun cancel() {
        activeJob?.cancel()
    }

    /**
     * Runs [block] unless an export is already running. Callers live on the UI thread, so the
     * check-and-set cannot race. Cancellation clears [status] and rethrows [CancellationException];
     * I/O and runtime errors are surfaced via [ExportStatus.Failed].
     */
    internal suspend fun runExclusive(
        kind: String,
        failureMessage: (Exception) -> String,
        block: suspend (updateStatus: (ExportStatus?) -> Unit) -> Unit,
    ) {
        if (running) return
        running = true
        status = null
        activeKind = kind
        activeTarget = null
        val startNanos = System.nanoTime()
        var outcome = ExportOutcome.Failed
        var error: Throwable? = null
        try {
            coroutineScope {
                val job = coroutineContext[Job]
                activeJob = job
                try {
                    block { next -> status = next }
                } finally {
                    if (activeJob === job) activeJob = null
                }
            }
            outcome = if (activeTarget == null) ExportOutcome.NoFileChosen else ExportOutcome.Succeeded
        } catch (e: CancellationException) {
            outcome = ExportOutcome.Cancelled
            status = null
            throw e
        } catch (e: IOException) {
            error = e
            status = ExportStatus.Failed(failureMessage(e))
        } catch (e: RuntimeException) {
            error = e
            status = ExportStatus.Failed(failureMessage(e))
        } catch (e: Throwable) {
            error = e
            throw e
        } finally {
            running = false
            val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
            runCatching { observer?.onExportEnded(kind, activeTarget, durationMs, outcome, error) }
        }
    }

    /** Called by an exporter once it knows the file it writes and its parameters. */
    internal fun reportStarted(target: Path, details: String) {
        activeTarget = target
        runCatching { observer?.onExportStarted(activeKind, target, details) }
    }
}
