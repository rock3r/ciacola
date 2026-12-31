package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalPathApi::class)
class ModelSuggestionCredentialTest {

    @Test
    fun `Windows forms of a key reference are not the key itself`() {
        for (reference in listOf("%API_KEY%", "%USERPROFILE%\\api.key", "\\\\server\\share\\api.key")) {
            assertTrue(isExternalCredentialSpec(reference), reference)
        }
        for (key in listOf("sk-100%ab%cd", "sk-ab\\\\cd")) assertFalse(isExternalCredentialSpec(key), key)
    }

    @Test
    fun `typing an op or command key never resolves it until the value is committed`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-model-suggest-")
        val commands = CopyOnWriteArrayList<List<String>>()
        val tokens = CopyOnWriteArrayList<String?>()
        val resolver = InsightsCredentialResolver(
            env = { null },
            commandRunner = { cmd, _ ->
                commands += cmd
                InsightsCommandOutput(exitCode = 0, stdout = "resolved-token\n", stderr = "")
            },
        )
        val controller = StudioInsightsController(
            lintController = DocumentDeckLintController(
                DeckDocumentStore(
                    DeckDocument(id = "d", title = "D", slides = listOf(SlideSpec(id = "s1", title = "S1"))),
                    initialLoad = DeckLoadState.Loaded,
                ),
            ),
            appPaths = CiacolaAppPaths(
                configDir = tmp.resolve("config"),
                cacheDir = tmp.resolve("cache"),
                logDir = tmp.resolve("logs"),
                dataDir = tmp.resolve("data"),
            ),
            credentialResolver = resolver,
            modelLister = InsightsModelLister(
                credentialResolver = resolver,
                transport = { _, token, _ ->
                    tokens += token
                    InsightsHttpTextResponse(200, """{"data":[{"id":"jev-1.14.0"}]}""")
                },
            ),
        )
        try {
            controller.selectProvider(InsightsProviderKind.TypeSafeJev)
            controller.awaitCredentialRefreshForTest()
            commands.clear()

            // Half-typed references, as the field reports them while the user types.
            for (draft in listOf("op://Priv", "op://Private/Insights/test api", "!securi", "!security find")) {
                controller.requestModelSuggestions(DEFAULT_TYPESAFE_JEV_ENDPOINT, draft)
                controller.modelCatalog.awaitForTest()
            }
            assertEquals(emptyList<List<String>>(), commands.toList(), "No credential command may run for uncommitted input")
            assertEquals(emptyList<String?>(), tokens.toList(), "Without a committed key, nothing is listed")
            assertEquals(emptyList<String>(), controller.modelCatalog.models)

            // Committing the reference makes it the saved key; listing may now resolve it.
            val committed = "op://Private/Insights/test api key"
            controller.updateApiKey("\"$committed\"")
            controller.awaitCredentialRefreshForTest()
            controller.requestModelSuggestions(DEFAULT_TYPESAFE_JEV_ENDPOINT, "\"$committed\"")
            controller.modelCatalog.awaitForTest()
            assertTrue(commands.any { committed in it }, "Committed reference resolves: $commands")
            assertEquals(listOf<String?>("resolved-token"), tokens.toList())
            assertEquals(listOf("jev-1.14.0"), controller.modelCatalog.models)

            // A new half-typed reference falls back to the committed key, never to the draft.
            commands.clear()
            controller.requestModelSuggestions(DEFAULT_TYPESAFE_JEV_ENDPOINT, "!echo half")
            controller.modelCatalog.awaitForTest()
            assertTrue(commands.none { cmd -> cmd.any { "echo half" in it } }, "Draft command ran: $commands")
        } finally {
            controller.close()
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `a literal key typed in the field is used before it is committed`() = runBlocking {
        val tmp = Files.createTempDirectory("ciacola-model-suggest-literal-")
        val tokens = CopyOnWriteArrayList<String?>()
        val controller = StudioInsightsController(
            lintController = DocumentDeckLintController(
                DeckDocumentStore(
                    DeckDocument(id = "d", title = "D", slides = listOf(SlideSpec(id = "s1", title = "S1"))),
                    initialLoad = DeckLoadState.Loaded,
                ),
            ),
            appPaths = CiacolaAppPaths(
                configDir = tmp.resolve("config"),
                cacheDir = tmp.resolve("cache"),
                logDir = tmp.resolve("logs"),
                dataDir = tmp.resolve("data"),
            ),
            credentialResolver = InsightsCredentialResolver(env = { null }),
            modelLister = InsightsModelLister(
                credentialResolver = InsightsCredentialResolver(env = { null }),
                transport = { _, token, _ ->
                    tokens += token
                    InsightsHttpTextResponse(200, """{"data":[{"id":"jev-1.14.0"}]}""")
                },
            ),
        )
        try {
            controller.selectProvider(InsightsProviderKind.TypeSafeJev)
            controller.requestModelSuggestions(DEFAULT_TYPESAFE_JEV_ENDPOINT, "literal-test-key")
            controller.modelCatalog.awaitForTest()
            assertEquals(listOf<String?>("literal-test-key"), tokens.toList())
            assertEquals(listOf("jev-1.14.0"), controller.modelCatalog.models)
        } finally {
            controller.close()
            tmp.deleteRecursively()
        }
    }
}
