package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Model names offered by the configured Insights provider, for the Model field's suggestions.
 *
 * [request] is called while the user edits the provider, endpoint, or API key. It waits
 * [debounceMs] for the edits to settle, cancels any older request, and ignores results that
 * arrive for a configuration that is no longer current. When listing fails, [models] stays empty
 * and no error is shown: the Model field stays a plain text field. The next [request] then tries
 * again, for example when the settings open after the user started a local server.
 */
@Stable
class InsightsModelCatalog(
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val fetchModels: suspend (InsightsConfig) -> List<String>?,
) {
    /** Fetched model names, or empty when listing is unavailable or still running. */
    var models: List<String> by mutableStateOf(emptyList())
        private set

    private data class Key(
        val provider: InsightsProviderKind,
        val endpointUrl: String,
        val apiKey: String?,
    )

    private val lock = Any()
    private var currentKey: Key? = null
    private var job: Job? = null
    private val cache = HashMap<Key, List<String>>()

    /**
     * Lists models for [config] after the debounce delay. A repeated call for the same provider,
     * endpoint, and key does nothing unless [force] is `true` or the last listing failed.
     */
    fun request(config: InsightsConfig, force: Boolean = false) {
        val normalized = config.normalized()
        val endpoint = runCatching { normalized.resolvedEndpointUrl() }.getOrNull()
        synchronized(lock) {
            if (endpoint == null) {
                currentKey = null
                job?.cancel()
                models = emptyList()
                return
            }
            val key = Key(normalized.provider, endpoint, normalized.apiKey)
            if (key == currentKey && !force) return
            currentKey = key
            job?.cancel()
            val cached = cache[key]
            if (cached != null && !force) {
                models = cached
                return
            }
            models = emptyList()
            job = scope.launch {
                delay(debounceMs)
                val fetched = try {
                    fetchModels(normalized)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (_: Exception) {
                    null
                }
                synchronized(lock) {
                    if (currentKey != key) return@launch
                    if (fetched != null) cache[key] = fetched else currentKey = null
                    models = fetched.orEmpty()
                }
            }
        }
    }

    /** Cancels the pending request. */
    fun cancel() {
        synchronized(lock) {
            job?.cancel()
            job = null
        }
    }

    /** Waits for the pending request, for tests. */
    suspend fun awaitForTest() {
        synchronized(lock) { job }?.join()
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 500L
    }
}

/**
 * Asks [StudioInsightsController.modelCatalog] for suggestions while the user edits the settings.
 *
 * [endpointDraft] is used as typed. [apiKeyDraft] is used as typed only when it is a literal key
 * (or blank). An external reference (`op://`, `!command`, `env:`, a file path) runs a command or
 * reads outside state when resolved, so a half-typed reference must never be resolved: until it
 * is committed, the saved API key is used instead.
 */
fun StudioInsightsController.requestModelSuggestions(endpointDraft: String, apiKeyDraft: String) {
    val committed = config
    val draftKey = normalizeInsightsFieldInput(apiKeyDraft).ifEmpty { null }
    val apiKey = when {
        draftKey == null -> null
        draftKey == committed.apiKey -> draftKey
        isExternalCredentialSpec(draftKey) -> committed.apiKey
        else -> draftKey
    }
    modelCatalog.request(committed.copy(endpoint = endpointDraft, apiKey = apiKey))
}
