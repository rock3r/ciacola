package dev.sebastiano.ciacola.review

import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Closeable JVM [WatchService] directory watcher for [targetDir] (the deck's `.storyboard/` dir).
 *
 * - Blocking [WatchService.take] runs on [Dispatchers.IO] so it never stalls the store's
 *   single-lane [ioDispatcher].
 * - Event coalescing/debouncing, watch registration updates, and fallback reconciliation run on
 *   [ioDispatcher].
 * - Handles non-existent [targetDir] gracefully by watching its nearest existing ancestor until
 *   [targetDir] is created, falls back to an ancestor if [targetDir] is later removed, and detects
 *   directory inode replacement via [BasicFileAttributes.fileKey].
 * - While paused (e.g. during presentation), suppresses signal queuing and periodic directory
 *   stat polling, waking cleanly when resumed.
 */
internal class ReviewStoryboardWatcher(
    targetDir: Path,
    private val watchedFileNames: Set<String>,
    private val ioDispatcher: CoroutineDispatcher,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val fallbackPollIntervalMs: Long = DEFAULT_FALLBACK_POLL_INTERVAL_MS,
    private val useWatchService: Boolean = true,
    private val newWatchService: () -> WatchService = { FileSystems.getDefault().newWatchService() },
    private val onDebouncing: (suspend () -> Unit)? = null,
    private val onReconcile: suspend () -> Unit,
) : AutoCloseable {

    private val normalizedTargetDir: Path = targetDir.toAbsolutePath().normalize()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher + CoroutineName("ReviewStoryboardWatcher"))
    private val closed = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val immediateRequested = AtomicBoolean(false)
    private val dirtyWhilePaused = AtomicBoolean(false)
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val resumeChannel = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var watchService: WatchService? = null

    @Volatile
    private var currentRegisteredDir: Path? = null

    @Volatile
    private var currentRegisteredFileKey: Any? = null

    @Volatile
    private var currentWatchKey: WatchKey? = null

    @Volatile
    private var parentWatchKey: WatchKey? = null

    @Volatile
    private var currentParentDir: Path? = null

    @Volatile
    private var reconcilerJob: Job? = null

    @Volatile
    private var takeJob: Job? = null

    val isClosed: Boolean
        get() = closed.get()

    val isPaused: Boolean
        get() = paused.get()

    val isActive: Boolean
        get() = reconcilerJob?.isActive == true || takeJob?.isActive == true || watchService != null

    val isRegistered: Boolean
        get() = !closed.get() && (!useWatchService || currentWatchKey?.isValid == true)

    fun start(initiallyPaused: Boolean = false) {
        if (closed.get()) return
        paused.set(initiallyPaused)
        if (reconcilerJob != null) return

        reconcilerJob = scope.launch(ioDispatcher) {
            if (closed.get()) return@launch
            // The system can refuse one (Linux limits them per user). The fallback poll then works alone.
            val service = if (useWatchService) runCatching { newWatchService() }.getOrNull() else null
            watchService = service
            if (closed.get()) {
                runCatching { service?.close() }
                watchService = null
                return@launch
            }
            if (service != null) {
                syncWatchRegistration(service)
            }
            if (!paused.get() && !closed.get()) {
                try {
                    onReconcile()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Errors during individual file reads are handled by the store; keep watching.
                }
            }
            if (service != null) {
                takeJob = scope.launch(Dispatchers.IO + CoroutineName("ReviewWatchServiceTake")) {
                    runWatchTakeLoop(service)
                }
            }
            try {
                runReconcilerLoop(service)
            } finally {
                runCatching { currentWatchKey?.cancel() }
                runCatching { parentWatchKey?.cancel() }
                currentWatchKey = null
                parentWatchKey = null
                currentRegisteredDir = null
                currentRegisteredFileKey = null
                currentParentDir = null
                runCatching { service?.close() }
                watchService = null
            }
        }
    }

    fun pause() {
        paused.set(true)
    }

    fun resume() {
        if (paused.compareAndSet(true, false)) {
            if (dirtyWhilePaused.getAndSet(false)) {
                signals.trySend(Unit)
            }
            resumeChannel.trySend(Unit)
        }
    }

    fun triggerImmediate() {
        if (closed.get()) return
        paused.set(false)
        immediateRequested.set(true)
        dirtyWhilePaused.set(false)
        signals.trySend(Unit)
        resumeChannel.trySend(Unit)
    }

    internal suspend fun awaitStopped() {
        takeJob?.join()
        reconcilerJob?.join()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { currentWatchKey?.cancel() }
        runCatching { parentWatchKey?.cancel() }
        currentWatchKey = null
        parentWatchKey = null
        currentRegisteredDir = null
        currentRegisteredFileKey = null
        currentParentDir = null
        runCatching { watchService?.close() }
        watchService = null
        signals.close()
        resumeChannel.close()
        scope.cancel()
    }

    private suspend fun runReconcilerLoop(service: WatchService?) {
        while (scope.isActive && !closed.get()) {
            if (paused.get()) {
                try {
                    resumeChannel.receive()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    break
                }
                continue
            }

            val immediate = immediateRequested.getAndSet(false)
            var receivedSignal = false
            if (!immediate) {
                val received = try {
                    withTimeoutOrNull(fallbackPollIntervalMs) {
                        signals.receive()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    break
                }
                receivedSignal = received != null
                if (closed.get()) break
                if (paused.get()) {
                    if (receivedSignal) dirtyWhilePaused.set(true)
                    continue
                }
                if (receivedSignal && !immediateRequested.getAndSet(false)) {
                    onDebouncing?.invoke()
                    if (debounceMs > 0L) {
                        delay(debounceMs)
                    }
                }
            }
            // Drain any conflated wakeup accumulated while debouncing.
            val drainedSignal = signals.tryReceive().isSuccess
            val hadImmediate = immediate || immediateRequested.getAndSet(false)

            if (closed.get()) break
            if (paused.get()) {
                if (receivedSignal || drainedSignal || hadImmediate) {
                    dirtyWhilePaused.set(true)
                }
                continue
            }

            if (service != null) {
                syncWatchRegistration(service)
            }
            if (!paused.get() && !closed.get()) {
                try {
                    onReconcile()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Errors during individual file reads are handled by the store; keep watching.
                }
            }
        }
    }

    private fun runWatchTakeLoop(service: WatchService) {
        while (!closed.get()) {
            val key = try {
                service.take()
            } catch (_: ClosedWatchServiceException) {
                break
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                if (closed.get()) break
                continue
            }

            val watchedDir = key.watchable() as? Path
            val events = key.pollEvents()
            val valid = key.reset()

            if (!closed.get() && shouldTriggerReconcile(watchedDir, events, valid)) {
                if (paused.get()) {
                    dirtyWhilePaused.set(true)
                } else {
                    signals.trySend(Unit)
                }
            }
        }
    }

    private fun shouldTriggerReconcile(
        watchedDir: Path?,
        events: List<WatchEvent<*>>,
        keyStillValid: Boolean,
    ): Boolean {
        if (!keyStillValid) return true
        for (event in events) {
            val kind = event.kind()
            if (kind == StandardWatchEventKinds.OVERFLOW) return true
            val child = event.context() as? Path ?: return true
            if (watchedDir == normalizedTargetDir) {
                if (child.fileName?.toString() in watchedFileNames) {
                    return true
                }
            } else if (watchedDir == normalizedTargetDir.parent) {
                if (child.fileName == normalizedTargetDir.fileName) {
                    return true
                }
            } else if (watchedDir != null) {
                val resolved = watchedDir.resolve(child).normalize()
                if (normalizedTargetDir.startsWith(resolved) || Files.isDirectory(normalizedTargetDir)) {
                    return true
                }
            } else {
                return true
            }
        }
        return false
    }

    /**
     * Ensures [service] is registered on [normalizedTargetDir] when it exists, or on its nearest
     * existing ancestor otherwise. Also compares [BasicFileAttributes.fileKey] so directory inode
     * replacements (`mv dir dir.bak && mkdir dir`) re-register on the new inode.
     */
    private fun syncWatchRegistration(service: WatchService): Boolean {
        if (closed.get()) return false
        val desiredDir = findDeepestExistingDirectory(normalizedTargetDir) ?: return false
        val desiredFileKey = readDirFileKey(desiredDir)
        val existingKey = currentWatchKey
        val desiredParent = if (desiredDir == normalizedTargetDir) normalizedTargetDir.parent else null

        val targetNeedsRegister = desiredDir != currentRegisteredDir ||
            existingKey?.isValid != true ||
            desiredFileKey != currentRegisteredFileKey
        val parentNeedsRegister = desiredParent != currentParentDir ||
            (desiredParent != null && parentWatchKey?.isValid != true)

        // Cancel stale WatchKeys BEFORE registering new ones: WatchService.register on the same
        // Path (e.g. transitioning from parent ancestor watch to targetDir + parentWatchKey) can
        // return the same WatchKey instance, which a later cancel() would otherwise invalidate.
        if (targetNeedsRegister) {
            runCatching { existingKey?.cancel() }
            currentWatchKey = null
            currentRegisteredDir = null
            currentRegisteredFileKey = null
        }
        if (parentNeedsRegister) {
            runCatching { parentWatchKey?.cancel() }
            parentWatchKey = null
            currentParentDir = null
        }

        if (targetNeedsRegister) {
            val newKey = runCatching {
                desiredDir.register(
                    service,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE,
                )
            }.getOrNull()
            currentWatchKey = newKey
            currentRegisteredDir = if (newKey != null) desiredDir else null
            currentRegisteredFileKey = if (newKey != null) desiredFileKey else null
        }
        if (parentNeedsRegister || (desiredParent != null && parentWatchKey?.isValid != true)) {
            parentWatchKey = if (desiredParent != null && Files.isDirectory(desiredParent)) {
                runCatching {
                    desiredParent.register(
                        service,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_DELETE,
                    )
                }.getOrNull()
            } else {
                null
            }
            currentParentDir = if (parentWatchKey != null) desiredParent else null
        }
        return targetNeedsRegister && currentWatchKey != null && desiredDir == normalizedTargetDir
    }

    private fun readDirFileKey(dir: Path): Any? =
        runCatching { Files.readAttributes(dir, BasicFileAttributes::class.java).fileKey() }.getOrNull()

    private fun findDeepestExistingDirectory(path: Path): Path? {
        var current: Path? = path
        while (current != null) {
            if (Files.isDirectory(current)) return current
            current = current.parent
        }
        return null
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 60L
        const val DEFAULT_FALLBACK_POLL_INTERVAL_MS: Long = 7_500L
    }
}
