package dev.sebastiano.ciacola.document

import androidx.compose.runtime.ControlledComposition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.RecomposerInfo
import java.lang.reflect.Method

/**
 * Brings Compose out of the error state that a failed composition leaves behind in a hot-reload run.
 *
 * In hot-reload mode, a [Recomposer] does not crash on a composition error. It records the error and
 * stops recomposing until somebody resets it. Compose only exposes that reset to tooling, so this
 * object calls the same two recomposer methods that the hot-reload runtime calls for its own
 * "retry" action: `resetErrorState()` and then `retryFailedCompositions()`.
 *
 * Use it only in hot-reload runs. Every call is best effort: when the methods are missing (another
 * Compose version), the calls do nothing and return `false`.
 */
object HotReloadCompositionRecovery {

    /** Errors that running recomposers hold right now (empty when every recomposer is healthy). */
    fun currentErrors(): List<Throwable> =
        Recomposer.runningRecomposers.value.mapNotNull { info -> info.currentErrorCause() }

    /**
     * Resets the error state of every running recomposer, runs [beforeRetry] while they accept
     * snapshot changes again, and then recomposes the compositions that failed.
     *
     * [beforeRetry] is the place to write the state that makes the retry succeed, for example the
     * failure that swaps a broken specimen for its error card.
     *
     * @return `true` when at least one recomposer was in an error state.
     */
    fun recover(beforeRetry: () -> Unit = {}): Boolean {
        val recomposers = Recomposer.runningRecomposers.value.toList()
        var hadError = false
        for (info in recomposers) {
            if (info.invokeNoArg("resetErrorState") != null) hadError = true
        }
        beforeRetry()
        for (info in recomposers) {
            // The recomposer dropped its pending invalidations when it recorded the error, and the
            // failed pass did not record its state reads. Recompose everything once, so the screen
            // catches up with every state change made since the error.
            if (hadError) info.knownCompositions().forEach { it.invalidateAll() }
            info.invokeNoArg("retryFailedCompositions")
        }
        return hadError
    }

    /**
     * Matches each current recomposer error to an on-screen specimen. When at least one error
     * matches, records the failures (so those specimens show their error card) and recovers.
     *
     * This covers a specimen whose `content {}` recomposed on its own and threw: the renderer's own
     * wrapper does not run in that case, so it cannot report the failure.
     *
     * @return the failures that were matched; empty when nothing matched and nothing changed.
     */
    fun recoverSpecimenFailures(): List<SpecimenFailure> {
        val matched = currentErrors().mapNotNull { error ->
            SpecimenFailures.attribute(error)?.let { declaration ->
                SpecimenFailure(declaration.id, declaration.codeGeneration, error)
            }
        }.distinctBy { it.specimenId }
        if (matched.isEmpty()) return emptyList()
        recover(beforeRetry = { matched.forEach(SpecimenFailures::markFailed) })
        return matched
    }

    /** Test hook: turns the hot-reload error handling of every [Recomposer] on or off. */
    fun setHotReloadModeForTesting(enabled: Boolean) {
        val companion = Recomposer.Companion
        companion.javaClass.methods
            .singleOrNull { it.name.contains("setHotReloadEnabled") }
            ?.invoke(companion, enabled)
    }

    private fun RecomposerInfo.currentErrorCause(): Throwable? {
        val errorState = invokeNoArg("getErrorState") as? kotlinx.coroutines.flow.StateFlow<*> ?: return null
        val info = errorState.value ?: return null
        return runCatching { info.javaClass.getMethod("getCause").apply { isAccessible = true }.invoke(info) }
            .getOrNull() as? Throwable
    }

    private fun RecomposerInfo.knownCompositions(): List<ControlledComposition> {
        val recomposer = runCatching {
            javaClass.getDeclaredField("this\$0").apply { isAccessible = true }.get(this)
        }.getOrNull() ?: return emptyList()
        return (recomposer.invokeNoArg("knownCompositions") as? List<*>)
            ?.filterIsInstance<ControlledComposition>()
            .orEmpty()
    }

    private fun Any.invokeNoArg(name: String): Any? {
        val method = findMethod(javaClass, name) ?: return null
        return runCatching { method.invoke(this) }.getOrNull()
    }

    private fun findMethod(type: Class<*>, name: String): Method? {
        var current: Class<*>? = type
        while (current != null) {
            current.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }?.let { method ->
                return runCatching { method.apply { isAccessible = true } }.getOrNull()
            }
            current = current.superclass
        }
        return null
    }
}
