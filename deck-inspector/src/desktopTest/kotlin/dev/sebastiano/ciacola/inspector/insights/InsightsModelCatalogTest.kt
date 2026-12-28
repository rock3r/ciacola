package dev.sebastiano.ciacola.inspector.insights

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class InsightsModelCatalogTest {

    private val jev = InsightsConfig(
        provider = InsightsProviderKind.TypeSafeJev,
        endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
        apiKey = "literal-test-key",
    )

    private fun withScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rapid edits are debounced into one fetch for the last value`() = withScope { scope ->
        val fetched = CopyOnWriteArrayList<String>()
        val catalog = InsightsModelCatalog(scope, debounceMs = 100) { config ->
            fetched += config.endpoint
            listOf("jev-1.14.0")
        }
        catalog.request(jev.copy(endpoint = "https://api.typesafe.ai/a/systemone"))
        catalog.request(jev.copy(endpoint = "https://api.typesafe.ai/b/systemone"))
        catalog.request(jev)
        catalog.awaitForTest()

        assertEquals(listOf(DEFAULT_TYPESAFE_JEV_ENDPOINT), fetched)
        assertEquals(listOf("jev-1.14.0"), catalog.models)
    }

    @Test
    fun `a stale response does not overwrite the current configuration's models`() = withScope { scope ->
        val slowGate = CompletableDeferred<Unit>()
        val catalog = InsightsModelCatalog(scope, debounceMs = 0) { config ->
            if (config.apiKey == "old-key") {
                slowGate.await()
                listOf("stale-model")
            } else {
                listOf("fresh-model")
            }
        }
        catalog.request(jev.copy(apiKey = "old-key"))
        delay(50)
        catalog.request(jev.copy(apiKey = "new-key"))
        catalog.awaitForTest()
        slowGate.complete(Unit)
        delay(50)

        assertEquals(listOf("fresh-model"), catalog.models)
    }

    @Test
    fun `listing failures leave no suggestions and do not throw`() = withScope { scope ->
        val catalog = InsightsModelCatalog(scope, debounceMs = 0) { config ->
            if (config.apiKey == "boom") error("network down") else null
        }
        catalog.request(jev.copy(apiKey = "boom"))
        catalog.awaitForTest()
        assertEquals(emptyList<String>(), catalog.models)

        catalog.request(jev.copy(apiKey = "other"))
        catalog.awaitForTest()
        assertEquals(emptyList<String>(), catalog.models)
    }

    @Test
    fun `a failed listing is tried again on the next request for the same configuration`() = withScope { scope ->
        var serverRuns = false
        val catalog = InsightsModelCatalog(scope, debounceMs = 0) { if (serverRuns) listOf("local-model") else null }
        catalog.request(jev)
        catalog.awaitForTest()
        assertEquals(emptyList<String>(), catalog.models, "the server does not run yet")

        // The user starts the server and opens the settings again: the configuration is the same.
        serverRuns = true
        catalog.request(jev)
        catalog.awaitForTest()
        assertEquals(listOf("local-model"), catalog.models)
    }

    @Test
    fun `same configuration is not fetched twice unless forced, and invalid endpoints clear the list`() =
        withScope { scope ->
            var calls = 0
            val catalog = InsightsModelCatalog(scope, debounceMs = 0) {
                calls++
                listOf("m")
            }
            catalog.request(jev)
            catalog.awaitForTest()
            catalog.request(jev.copy(model = "typed-but-irrelevant"))
            catalog.awaitForTest()
            assertEquals(1, calls)

            catalog.request(jev, force = true)
            catalog.awaitForTest()
            assertEquals(2, calls)

            catalog.request(jev.copy(provider = InsightsProviderKind.Custom, endpoint = ""))
            assertEquals(emptyList<String>(), catalog.models)
        }
}
