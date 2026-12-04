package dev.sebastiano.ciacola.inspector.insights

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class InsightsFieldInputTest {

    @Test
    fun `pasted values lose surrounding whitespace, one quote pair, and backticks`() {
        val ref = "op://Private/Insights/test api key"
        assertEquals(ref, normalizeInsightsFieldInput("  \"$ref\"  "))
        assertEquals(ref, normalizeInsightsFieldInput("'$ref'"))
        assertEquals(ref, normalizeInsightsFieldInput("“$ref”"))
        assertEquals(ref, normalizeInsightsFieldInput("‘$ref’"))
        assertEquals(ref, normalizeInsightsFieldInput("`$ref`"))
        assertEquals(ref, normalizeInsightsFieldInput("```$ref```"))
        assertEquals(ref, normalizeInsightsFieldInput("`\"$ref\"`"))
        assertEquals(ref, normalizeInsightsFieldInput("\" $ref \""))
        assertEquals(ref, normalizeInsightsFieldInput("\n$ref\t"))
    }

    @Test
    fun `quotes that are not a surrounding matching pair are kept`() {
        assertEquals("\"abc", normalizeInsightsFieldInput("\"abc"))
        assertEquals("abc'", normalizeInsightsFieldInput("abc'"))
        assertEquals("\"abc'", normalizeInsightsFieldInput("\"abc'"))
        assertEquals("a\"b\"c", normalizeInsightsFieldInput("a\"b\"c"))
        // Only one pair is removed.
        assertEquals("\"abc\"", normalizeInsightsFieldInput("\"\"abc\"\""))
        assertEquals("`abc", normalizeInsightsFieldInput("`abc"))
        assertEquals("", normalizeInsightsFieldInput("\"\""))
        assertEquals("", normalizeInsightsFieldInput("   "))
    }

    @Test
    fun `config normalization cleans the endpoint, model, and api key fields`() {
        val config = InsightsConfig(
            provider = InsightsProviderKind.TypeSafeJev,
            endpoint = "\"https://api.typesafe.ai/v1/systemone\"",
            model = "“jev-1.14.0”",
            apiKey = " \"op://Private/Insights/test api key\" ",
        ).normalized()
        assertEquals("https://api.typesafe.ai/v1/systemone", config.endpoint)
        assertEquals("jev-1.14.0", config.model)
        assertEquals("op://Private/Insights/test api key", config.apiKey)
        assertEquals("jev-1.14.0", config.resolvedRequestModel())
        assertEquals("https://api.typesafe.ai/v1/systemone", config.resolvedEndpointUrl())
    }

    @Test
    fun `a quoted op reference saved earlier still resolves through 1Password`() {
        val commands = mutableListOf<List<String>>()
        val resolver = InsightsCredentialResolver(
            env = { null },
            commandRunner = InsightsCommandRunner { cmd, _ ->
                commands += cmd
                InsightsCommandOutput(exitCode = 0, stdout = "secret-token\n", stderr = "")
            },
        )
        // Bypass normalized() to simulate a value that reaches the resolver unchanged.
        val raw = InsightsConfig(
            provider = InsightsProviderKind.TypeSafeJev,
            endpoint = DEFAULT_TYPESAFE_JEV_ENDPOINT,
            model = "jev-1.14.0",
            apiKey = "“op://Private/Insights/test api key”",
        )
        val resolved = resolver.resolve(raw)
        assertIs<CredentialResolution.BearerToken>(resolved)
        assertEquals("secret-token", resolved.token)
        assertTrue(commands.single().contains("op://Private/Insights/test api key"), "Command: ${commands.single()}")
    }
}
