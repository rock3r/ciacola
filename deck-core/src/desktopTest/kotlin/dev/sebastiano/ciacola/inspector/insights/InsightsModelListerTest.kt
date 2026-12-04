package dev.sebastiano.ciacola.inspector.insights

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class InsightsModelListerTest {

    @Test
    fun `model list url sits next to systemone for systemone providers and under ai for Cloudflare`() {
        val jev = InsightsConfig(provider = InsightsProviderKind.TypeSafeJev, endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT)
        assertEquals("https://api.typesafe.ai/v1/models", InsightsModelLister.modelListUrlFor(jev))

        val local = InsightsConfig(provider = InsightsProviderKind.Local, endpoint = "http://127.0.0.1:11434")
        assertEquals("http://127.0.0.1:11434/v1/models", InsightsModelLister.modelListUrlFor(local))

        val customPath = InsightsConfig(provider = InsightsProviderKind.Custom, endpoint = "https://example.test/decide")
        assertNull(InsightsModelLister.modelListUrlFor(customPath))

        val cloudflare = InsightsConfig(
            provider = InsightsProviderKind.CloudflareWorkersAi,
            endpoint = "https://api.cloudflare.com/client/v4/accounts/abc123/ai/run",
        )
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc123/ai/models/search?search=clef",
            InsightsModelLister.modelListUrlFor(cloudflare),
        )
    }

    @Test
    fun `model list parser reads the common response shapes`() {
        assertEquals(
            listOf("jev-1.12.0", "jev-1.14.0"),
            InsightsModelLister.parseModelList("""{"object":"list","data":[{"id":"jev-1.14.0"},{"id":"jev-1.12.0"}]}"""),
        )
        assertEquals(
            listOf("clef-flash", "gemma"),
            InsightsModelLister.parseModelList("""{"models":[{"name":"gemma"},{"name":"clef-flash"},{"name":"gemma"}]}"""),
        )
        assertEquals(
            listOf("@cf/cloudflare/clef"),
            InsightsModelLister.parseModelList("""{"success":true,"result":[{"name":"@cf/cloudflare/clef"}]}"""),
        )
        assertEquals(listOf("a", "B"), InsightsModelLister.parseModelList("""["B","a",""]"""))
        assertEquals(emptyList<String>(), InsightsModelLister.parseModelList("""{"error":"nope"}"""))
        assertEquals(emptyList<String>(), InsightsModelLister.parseModelList("not json"))
    }

    @Test
    fun `lister sends the resolved key as a bearer token and returns the names`() = runBlocking {
        val calls = mutableListOf<Pair<String, String?>>()
        val lister = InsightsModelLister(
            credentialResolver = InsightsCredentialResolver(env = { null }),
            transport = InsightsModelListTransport { url, token, _ ->
                calls += url to token
                InsightsHttpTextResponse(200, """{"data":[{"id":"jev-1.14.0"}]}""")
            },
        )
        val config = InsightsConfig(
            provider = InsightsProviderKind.TypeSafeJev,
            endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
            apiKey = "'literal-test-key'",
        )
        assertEquals(listOf("jev-1.14.0"), lister.listModels(config))
        assertEquals(listOf<Pair<String, String?>>("https://api.typesafe.ai/v1/models" to "literal-test-key"), calls)
    }

    @Test
    fun `lister returns null when listing is unavailable`() = runBlocking {
        val config = InsightsConfig(
            provider = InsightsProviderKind.TypeSafeJev,
            endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
            apiKey = "literal-test-key",
        )
        fun lister(transport: InsightsModelListTransport) =
            InsightsModelLister(InsightsCredentialResolver(env = { null }), transport)

        assertNull(lister { _, _, _ -> InsightsHttpTextResponse(404, "{}") }.listModels(config))
        assertNull(lister { _, _, _ -> InsightsHttpTextResponse(200, """{"data":[]}""") }.listModels(config))
        assertNull(lister { _, _, _ -> throw IOException("offline") }.listModels(config))

        // No key for a remote endpoint: no request at all.
        var called = false
        val noKey = config.copy(apiKey = null)
        assertNull(lister { _, _, _ -> called = true; InsightsHttpTextResponse(200, "[]") }.listModels(noKey))
        assertEquals(false, called)
    }
}
