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
    fun `Cloudflare model search suggests the callable name, not the internal id`() = runBlocking {
        // Shape of GET /accounts/{id}/ai/models/search: every entry has a UUID `id` and a `name`.
        val body = """
            {
              "success": true,
              "errors": [],
              "messages": [],
              "result": [
                {
                  "id": "f8703a00-ed54-4f98-bdc3-cd9a813286f3",
                  "source": 1,
                  "name": "@cf/cloudflare/clef",
                  "description": "Decision model",
                  "task": {"id": "c329a1f9-323d-4e91-b2aa-582dd4188d34", "name": "Text Classification"},
                  "properties": [{"property_id": "beta", "value": "true"}]
                },
                {
                  "id": "0f002249-7d86-4698-aabf-8529ed86cefb",
                  "source": 1,
                  "name": "@cf/cloudflare/clef-flash",
                  "task": {"id": "c329a1f9-323d-4e91-b2aa-582dd4188d34", "name": "Text Classification"}
                }
              ],
              "result_info": {"count": 2, "page": 1, "per_page": 50, "total_count": 2}
            }
        """.trimIndent()
        val expected = listOf("@cf/cloudflare/clef", "@cf/cloudflare/clef-flash")
        assertEquals(expected, InsightsModelLister.parseModelList(body, InsightsProviderKind.CloudflareWorkersAi))

        val lister = InsightsModelLister(
            credentialResolver = InsightsCredentialResolver(env = { null }),
            transport = InsightsModelListTransport { _, _, _ -> InsightsHttpTextResponse(200, body) },
        )
        val config = InsightsConfig(
            provider = InsightsProviderKind.CloudflareWorkersAi,
            endpoint = "https://api.cloudflare.com/client/v4/accounts/abc123/ai/run",
            apiKey = "literal-test-key",
        )
        assertEquals(expected, lister.listModels(config))

        // OpenAI-style lists keep using `id`, which is the callable name there.
        assertEquals(
            listOf("jev-1.14.0"),
            InsightsModelLister.parseModelList("""{"data":[{"id":"jev-1.14.0","name":"Jev 1.14"}]}"""),
        )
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
