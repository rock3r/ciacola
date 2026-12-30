package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.HotReloadCompositionRecovery
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.SpecimenFailure
import dev.sebastiano.ciacola.document.SpecimenFailures
import dev.sebastiano.ciacola.welcome.StudioRestart
import java.io.File
import javax.swing.SwingUtilities
import org.jetbrains.compose.reload.DelicateHotReloadApi
import org.jetbrains.compose.reload.isHotReloadActive
import org.jetbrains.compose.reload.staticHotReloadScope
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.HotReload")

/** What the Studio App Bar shows about Compose Hot Reload. */
sealed interface HotReloadStatus {
    /** Hot reload is on and nothing has happened yet. */
    data object Idle : HotReloadStatus

    /** A build or class reload is running. */
    data object Reloading : HotReloadStatus

    /** The last reload succeeded at [atMillis]. [count] counts reloads in this run. */
    data class Reloaded(val atMillis: Long, val count: Int) : HotReloadStatus

    /** The last build or reload failed. */
    data class Failed(val summary: String) : HotReloadStatus
}

/** One problem shown in the hot-reload banner. */
@Immutable
data class HotReloadProblem(
    val kind: Kind,
    val exceptionType: String,
    val source: String,
    val message: String?,
    val stackTrace: String,
) {
    enum class Kind { Reload, Specimen, Composition }

    val title: String
        get() = when (kind) {
            Kind.Reload -> "Hot reload failed: $exceptionType"
            Kind.Specimen -> "Specimen failed: $exceptionType"
            Kind.Composition -> "Studio stopped updating: $exceptionType"
        }
}

/**
 * State behind the hot-reload status indicator and problem banner. Every method is safe to call from
 * any thread outside composition: writes go through a mutable snapshot.
 */
@Stable
class HotReloadSupervisor(private val clock: () -> Long = System::currentTimeMillis) {
    var status: HotReloadStatus by mutableStateOf(HotReloadStatus.Idle)
        private set

    var problem: HotReloadProblem? by mutableStateOf(null)
        private set

    // The reload or specimen problem that an open composition problem covers. Only the composition
    // problem has its own window, and Studio's window is stuck then, so nothing may take its place.
    private var problemBehind: HotReloadProblem? by mutableStateOf(null)

    private var reloadCount = 0
    private var statusBeforeBuild: HotReloadStatus = HotReloadStatus.Idle
    private var reloadRequestedSinceBuildStart = false

    // What was already reported, kept apart from [problem]: Dismiss clears the problem, but an error
    // that is still there must not open it again. Only a new or changed error, a reload or Retry does.
    private var reportedCompositionError: Throwable? = null
    private val reportedSpecimenFailures = mutableSetOf<Pair<String, Int>>()

    fun onBuildStarted() = update {
        if (status != HotReloadStatus.Reloading) statusBeforeBuild = status
        reloadRequestedSinceBuildStart = false
        status = HotReloadStatus.Reloading
    }

    fun onReloadRequested() = update {
        reloadRequestedSinceBuildStart = true
        status = HotReloadStatus.Reloading
    }

    /** A build finished. Without a reload request, it changed no class, so the old status returns. */
    fun onBuildFinished() = update {
        if (status == HotReloadStatus.Reloading && !reloadRequestedSinceBuildStart) status = statusBeforeBuild
    }

    fun onCodeReloaded() = update {
        reloadCount += 1
        status = HotReloadStatus.Reloaded(atMillis = clock(), count = reloadCount)
        // New code replaces whatever failed before: reload and specimen problems are stale now.
        problemBehind = null
        if (problem?.kind != HotReloadProblem.Kind.Composition) problem = null
        reportedSpecimenFailures.clear()
    }

    fun onReloadFailed(message: String?, stackTrace: List<StackTraceElement>?) = update {
        val summary = message?.lineSequence()?.firstOrNull()?.take(160) ?: "Unknown error"
        status = HotReloadStatus.Failed(summary)
        showBehindCompositionProblem(
            HotReloadProblem(
                kind = HotReloadProblem.Kind.Reload,
                exceptionType = message?.substringBefore(':')?.substringAfterLast('.')?.takeIf { it.isNotBlank() && ' ' !in it }
                    ?: "ReloadError",
                source = stackTrace?.firstOrNull()?.fileName ?: "class reload",
                message = message,
                stackTrace = buildString {
                    appendLine(message ?: "Reload failed")
                    stackTrace?.forEach { appendLine("\tat $it") }
                }.trimEnd(),
            ),
        )
    }

    fun onBuildFailed(taskId: String, messages: List<String>) = update {
        status = HotReloadStatus.Failed("Build failed: $taskId")
        showBehindCompositionProblem(
            HotReloadProblem(
                kind = HotReloadProblem.Kind.Reload,
                exceptionType = "BuildFailure",
                source = taskId,
                message = messages.firstOrNull(),
                stackTrace = messages.joinToString("\n").ifBlank { "The task $taskId failed." },
            ),
        )
    }

    /** Shows [failure] unless the same specimen already reported a failure for the same code. */
    fun onSpecimenFailed(failure: SpecimenFailure) = update {
        if (!reportedSpecimenFailures.add(failure.specimenId to failure.codeGeneration)) return@update
        showBehindCompositionProblem(
            HotReloadProblem(
                kind = HotReloadProblem.Kind.Specimen,
                exceptionType = failure.exceptionType,
                source = "specimen ${failure.specimenId}" + (sourceFileOf(failure.error)?.let { " ($it)" } ?: ""),
                message = failure.error.message,
                stackTrace = failure.error.stackTraceToString().trimEnd(),
            ),
        )
    }

    /** Shows the reload or specimen problem [shown], after the composition problem when one is open. */
    private fun showBehindCompositionProblem(shown: HotReloadProblem) {
        if (problem?.kind == HotReloadProblem.Kind.Composition) problemBehind = shown else problem = shown
    }

    /** Closes the open problem and shows the one that it covered, if any. */
    private fun closeOpenProblem() {
        problem = problemBehind
        problemBehind = null
    }

    /**
     * The composition error that a recomposer still holds after a poll, or `null` when none is left.
     * Each error opens the problem once: after Dismiss it stays closed until the error clears or
     * changes. When the reported error clears, its problem closes too, and the one it covered shows.
     */
    fun onCompositionErrorPolled(error: Throwable?) = update {
        if (error == null) {
            if (reportedCompositionError != null && problem?.kind == HotReloadProblem.Kind.Composition) closeOpenProblem()
            reportedCompositionError = null
        } else if (error !== reportedCompositionError) {
            showCompositionError(error)
        }
    }

    fun onCompositionError(error: Throwable) = update { showCompositionError(error) }

    private fun showCompositionError(error: Throwable) {
        reportedCompositionError = error
        if (problem?.kind != HotReloadProblem.Kind.Composition) problemBehind = problem
        problem = HotReloadProblem(
            kind = HotReloadProblem.Kind.Composition,
            exceptionType = error::class.simpleName ?: "Throwable",
            source = sourceFileOf(error) ?: "Studio window",
            message = error.message,
            stackTrace = error.stackTraceToString().trimEnd(),
        )
    }

    /** Closes the problem and shows the one it covered. Its error stays reported, so polling does not open it again. */
    fun dismissProblem() = update { closeOpenProblem() }

    /** Closes the problem before a Retry and forgets every reported error, so one that persists shows again. */
    fun onRetry() = update {
        problem = null
        problemBehind = null
        reportedCompositionError = null
        reportedSpecimenFailures.clear()
    }

    private inline fun update(crossinline block: () -> Unit) {
        Snapshot.withMutableSnapshot { block() }
    }
}

/** First app source frame of [error], as `File.kt:42`, or `null`. Render plumbing frames are skipped. */
internal fun sourceFileOf(error: Throwable): String? {
    val frames = generateSequence(error) { it.cause }.flatMap { it.stackTrace.asSequence() }
    val frame = frames.firstOrNull { element ->
        element.className.startsWith("dev.sebastiano.ciacola.") &&
            !element.className.startsWith("dev.sebastiano.ciacola.document.render.") &&
            element.fileName != null
    } ?: return null
    return "${frame.fileName}:${frame.lineNumber}"
}

/**
 * Hot-reload integration of the Studio app: registry refresh, failure recovery, status and restart.
 *
 * [install] does nothing unless the app runs under Compose Hot Reload (`compose.reload.isActive`),
 * so normal and packaged runs keep their exact behaviour.
 */
object StudioHotReload {
    /** `true` when this process runs under Compose Hot Reload. */
    val isActive: Boolean = isHotReloadActive

    val supervisor = HotReloadSupervisor()

    @Volatile
    private var restartRequested = false

    @Volatile
    private var installed = false

    /** Registers the reload hooks. Call once from `main`, before the first window composes. */
    @OptIn(DelicateHotReloadApi::class)
    fun install() {
        if (!isActive || installed) return
        installed = true
        SpecimenCodeReloads.isHotReloadSession = true
        SpecimenCodeReloads.installFreshLookup(AllSpecimensLookup)
        SpecimenFailures.onFailureReported = SpecimenFailureListener
        // Runs on the UI thread right after the classes are redefined and before any recomposition.
        // Named classes (not lambdas) keep these callbacks valid when this file itself is reloaded.
        staticHotReloadScope.invokeAfterHotReload(AfterReloadListener)
        HotReloadOrchestrationBridge.subscribe(supervisor)
        log.info("Hot reload hooks installed")
    }

    /** Rebuilds specimen registries from the current code, then clears recorded failures. */
    fun retry() {
        SpecimenFailures.clear()
        supervisor.onRetry()
        HotReloadCompositionRecovery.recover(beforeRetry = { refreshSpecimensAfterHotReload() })
    }

    /** Text that tells the user what [requestRestart] does in this run. */
    val restartDescription: String
        get() = if (relaunchArgFile() != null) {
            "Restart App quits Studio cleanly and starts it again with the same hot-reload settings."
        } else {
            "Restart App quits Studio cleanly. Start it again with ./gradlew :deck:hotRunDesktopAsync."
        }

    /** Asks `main` to start a new app process after the current one has quit cleanly. */
    fun requestRestart() {
        restartRequested = true
    }

    /**
     * Starts the replacement process when [requestRestart] was called. `main` calls it after the
     * application has quit. It repeats the relaunch that the Hot Reload DevTools perform: the same
     * Java binary with the same argument file and the same output redirections. [restart] tells the new
     * process which deck was open.
     */
    internal fun relaunchIfRequested(restart: StudioRestart) {
        if (!restartRequested) return
        val argFile = relaunchArgFile() ?: return
        runCatching {
            val java = File(System.getProperty("java.home"), "bin/java").absolutePath
            val builder = ProcessBuilder(java, "@$argFile")
            System.getProperty("compose.reload.stdinFile")?.let { builder.redirectInput(File(it)) }
            System.getProperty("compose.reload.stdoutFile")?.let { builder.redirectOutput(File(it)) }
            System.getProperty("compose.reload.stderrFile")?.let { builder.redirectError(File(it)) }
            restart.writeTo(builder.environment(), System.currentTimeMillis())
            builder.start()
            log.info("Started a new app process for the hot-reload restart")
        }.onFailure { log.warn("Could not restart the app: {}", it::class.simpleName) }
    }

    private fun relaunchArgFile(): String? =
        System.getProperty("compose.reload.argfile")?.takeIf { File(it).isFile }

    /**
     * Matches the current composition errors to on-screen specimens and shows their error cards.
     *
     * @return `true` when at least one error was matched to a specimen.
     */
    internal fun recoverOnScreenSpecimenFailures(): Boolean {
        val failures = HotReloadCompositionRecovery.recoverSpecimenFailures()
        for (failure in failures) {
            log.warn("Specimen {} failed with {}", failure.specimenId, failure.exceptionType)
            supervisor.onSpecimenFailed(failure)
        }
        return failures.isNotEmpty()
    }

    /** Handles a specimen failure on the UI thread, after the failed frame has unwound. */
    internal fun handleSpecimenFailure(failure: SpecimenFailure) {
        val alreadyShown = SpecimenFailures.all.any {
            it.specimenId == failure.specimenId && it.codeGeneration == failure.codeGeneration
        }
        log.warn("Specimen {} failed with {}", failure.specimenId, failure.exceptionType)
        supervisor.onSpecimenFailed(failure)
        if (alreadyShown) return // The card itself is in place; never loop on recovery.
        HotReloadCompositionRecovery.recover(beforeRetry = { SpecimenFailures.markFailed(failure) })
    }

    private object AllSpecimensLookup : (String) -> SpecimenDeclaration? {
        override fun invoke(id: String): SpecimenDeclaration? = AllDocumentDecks.allSpecimens.find(id)
    }

    private object SpecimenFailureListener : (SpecimenFailure) -> Unit {
        override fun invoke(failure: SpecimenFailure) {
            SwingUtilities.invokeLater(SpecimenFailureTask(failure))
        }
    }

    private class SpecimenFailureTask(private val failure: SpecimenFailure) : Runnable {
        override fun run() = handleSpecimenFailure(failure)
    }

    private object AfterReloadListener : () -> Unit {
        override fun invoke() {
            refreshSpecimensAfterHotReload()
            supervisor.onCodeReloaded()
        }
    }
}

/**
 * Listens to the hot-reload orchestration messages for build and reload progress. The orchestration
 * classes come from the hot-reload agent, which is only on the class path of a hot-reload run, so
 * this bridge uses reflection and gives up quietly when anything is missing.
 */
private object HotReloadOrchestrationBridge {
    fun subscribe(supervisor: HotReloadSupervisor) {
        runCatching {
            val loader = ClassLoader.getSystemClassLoader()
            val handle = Class.forName("org.jetbrains.compose.reload.agent.OrchestrationKt", true, loader)
                .getMethod("getOrchestration").invoke(null)
            val handleType = Class.forName("org.jetbrains.compose.reload.orchestration.OrchestrationHandle", true, loader)
            val messages = handleType.getMethod("getMessages").invoke(handle)
            val broadcastType = Class.forName("org.jetbrains.compose.reload.core.Broadcast", true, loader)
            Class.forName("org.jetbrains.compose.reload.core.BroadcastKt", true, loader)
                .getMethod("invokeOnValue", broadcastType, Function1::class.java)
                .invoke(null, messages, MessageListener(supervisor))
        }.onFailure { log.info("Hot reload progress is not available: {}", it::class.simpleName) }
    }

    private class MessageListener(private val supervisor: HotReloadSupervisor) : (Any?) -> Unit {
        override fun invoke(message: Any?) {
            if (message == null) return
            runCatching { handle(message) }
        }

        private fun handle(message: Any) {
            when (message.javaClass.simpleName) {
                "BuildStarted" -> supervisor.onBuildStarted()
                "BuildFinished" -> supervisor.onBuildFinished()
                "ReloadClassesRequest" -> supervisor.onReloadRequested()
                "BuildTaskResult" -> {
                    val failed = message.call("isSuccess") == false && message.call("isSkipped") != true
                    if (failed) {
                        val failures = (message.call("getFailures") as? List<*>).orEmpty()
                        val lines = failures.mapNotNull { f -> f?.let { (it.call("getMessage") ?: it.call("getDescription"))?.toString() } }
                        supervisor.onBuildFailed(message.call("getTaskId")?.toString() ?: "build", lines)
                    }
                }
                "ReloadClassesResult" -> if (message.call("isSuccess") == false) {
                    @Suppress("UNCHECKED_CAST")
                    val trace = message.call("getErrorStacktrace") as? List<StackTraceElement>
                    supervisor.onReloadFailed(message.call("getErrorMessage")?.toString(), trace)
                }
            }
        }

        private fun Any.call(name: String): Any? = javaClass.getMethod(name).invoke(this)
    }
}
