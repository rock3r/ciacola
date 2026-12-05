package dev.sebastiano.ciacola.inspector.insights

import java.util.concurrent.ConcurrentHashMap

/**
 * The one place that decides when Ciacola may run a credential helper that can show an
 * authorization prompt: a 1Password `op read` or a `!command` reference.
 *
 * The gate has two jobs:
 *
 * - **No prompts while presenting.** When [isPresenting] is `true`, [resolve] never runs a helper.
 *   It returns [CredentialResolution.Deferred] instead, and callers skip the work silently until
 *   presenting ends. Studio reports presenting both with [setPresenting] (the Insights pause hook)
 *   and with [bindPresentingSignal] (a live read of the presenting state, so the gate is right even
 *   in the frame before the pause hook runs).
 * - **At most one prompt per launch.** A helper result is kept in memory for the app session, and
 *   every Insights caller (checks, visual critique, model listing) shares it. It is never written
 *   to disk and never logged. A failure is kept too: by default it is never retried automatically,
 *   only after [failureBackoffMs] when a finite backoff is set. [forget] drops one entry, for
 *   explicit user actions such as **Test connection** or editing the reference in Settings.
 *
 * The keys are the references themselves (for example an `op://` path), never the secrets.
 */
class InsightsCredentialGate(
    private val failureBackoffMs: Long = DEFAULT_FAILURE_BACKOFF_MS,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Entry(val result: CredentialResolution, val atMillis: Long)

    @Volatile
    private var presentingFlag: Boolean = false

    @Volatile
    private var presentingSignal: () -> Boolean = { false }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val locks = ConcurrentHashMap<String, Any>()

    /**
     * `true` while the deck is being presented. A signal that throws counts as presenting, so the
     * gate fails closed.
     */
    val isPresenting: Boolean
        get() = presentingFlag || runCatching { presentingSignal() }.getOrDefault(true)

    /** Records the presenting state reported by the Present-mode pause and resume hooks. */
    fun setPresenting(presenting: Boolean) {
        presentingFlag = presenting
    }

    /** Adds a live presenting check, read each time a helper could run. */
    fun bindPresentingSignal(signal: () -> Boolean) {
        presentingSignal = signal
    }

    /** Removes the live presenting check set by [bindPresentingSignal]. */
    fun unbindPresentingSignal() {
        presentingSignal = { false }
    }

    /**
     * Returns the remembered result for [reference], or runs [helper] once and remembers its result.
     *
     * Returns [CredentialResolution.Deferred] without running [helper] while presenting, or when
     * [allowPrompt] is `false` and nothing is remembered yet. Concurrent callers for the same
     * reference wait for one helper run instead of starting a second prompt. A failure that arrives
     * after presenting started (for example a helper stopped because presenting began) is dropped,
     * so it is neither shown nor kept.
     */
    fun resolve(
        reference: String,
        allowPrompt: Boolean,
        helper: () -> CredentialResolution,
    ): CredentialResolution {
        remembered(reference)?.let { return it }
        if (!allowPrompt) return DEFERRED_NOT_REQUESTED
        if (isPresenting) return DEFERRED_PRESENTING
        val lock = locks.computeIfAbsent(reference) { Any() }
        synchronized(lock) {
            remembered(reference)?.let { return it }
            if (isPresenting) return DEFERRED_PRESENTING
            val result = helper()
            if (isPresenting && result is CredentialResolution.MissingOrInvalid) return DEFERRED_PRESENTING
            entries[reference] = Entry(result, nowMillis())
            return result
        }
    }

    /** Returns the remembered result for [reference] without running anything. */
    fun remembered(reference: String): CredentialResolution? {
        val entry = entries[reference] ?: return null
        if (entry.result is CredentialResolution.MissingOrInvalid &&
            nowMillis() - entry.atMillis >= failureBackoffMs
        ) {
            entries.remove(reference, entry)
            return null
        }
        return entry.result
    }

    /** Drops the remembered result for [reference], so the next explicit action runs the helper. */
    fun forget(reference: String) {
        entries.remove(reference)
    }

    /** Drops every remembered result. */
    fun forgetAll() {
        entries.clear()
    }

    companion object {
        /** By default a failed helper result is reused for the whole session (manual retry only). */
        const val DEFAULT_FAILURE_BACKOFF_MS: Long = Long.MAX_VALUE

        private val DEFERRED_PRESENTING = CredentialResolution.Deferred(
            "Credential lookup is paused while presenting.",
        )
        private val DEFERRED_NOT_REQUESTED = CredentialResolution.Deferred(
            "Credential lookup waits for an Insights action.",
        )
    }
}
