package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** The API key of one Insights provider never goes to another one. */
@OptIn(ExperimentalPathApi::class)
class ProviderSwitchApiKeyTest {
    private val root: Path = Files.createTempDirectory("ciacola-provider-switch-")
    private val paths = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )
    private val sentKeys = CopyOnWriteArrayList<String?>()
    private val resolver = InsightsCredentialResolver(env = { null })
    private val controller = StudioInsightsController(
        lintController = DocumentDeckLintController(
            DeckDocumentStore(
                DeckDocument(id = "d", title = "D", slides = listOf(SlideSpec(id = "s1", title = "S1"))),
                initialLoad = DeckLoadState.Loaded,
            ),
        ),
        appPaths = paths,
        credentialResolver = resolver,
        modelLister = InsightsModelLister(
            credentialResolver = resolver,
            transport = { _, token, _ ->
                sentKeys += token
                InsightsHttpTextResponse(200, """{"data":[{"id":"jev-1.14.0"}]}""")
            },
        ),
    )

    @AfterTest
    fun tearDown() {
        controller.close()
        root.deleteRecursively()
    }

    private suspend fun listModels(endpoint: String) {
        controller.awaitCredentialRefreshForTest()
        controller.requestModelSuggestions(endpoint, controller.config.apiKey.orEmpty())
        controller.modelCatalog.awaitForTest()
    }

    @Test
    fun `another provider does not get the key of the one before it`() = runBlocking {
        controller.selectProvider(InsightsProviderKind.TypeSafeJev)
        controller.updateApiKey(KEY)
        listModels(DEFAULT_TYPESAFE_JEV_ENDPOINT)
        assertEquals(listOf<String?>(KEY), sentKeys.toList(), "its own provider gets the key")

        controller.selectProvider(InsightsProviderKind.Custom)
        sentKeys.clear()
        listModels(OTHER_ENDPOINT)

        assertEquals(emptyList(), sentKeys.filter { it == KEY })
        assertNull(controller.config.apiKey)
        assertNull(InsightsConfigStore(paths).load().apiKey, "the saved settings do not pair them either")
    }

    @Test
    fun `each provider has its own key again when the author goes back to it`() = runBlocking {
        controller.selectProvider(InsightsProviderKind.TypeSafeJev)
        controller.updateApiKey(KEY)
        controller.selectProvider(InsightsProviderKind.Custom)
        controller.updateApiKey("other-test-key")

        controller.selectProvider(InsightsProviderKind.TypeSafeJev)
        assertEquals(KEY, controller.config.apiKey)
        controller.selectProvider(InsightsProviderKind.Custom)
        assertEquals("other-test-key", controller.config.apiKey)
        controller.awaitCredentialRefreshForTest()
    }

    @Test
    fun `the key stays while the provider stays`() = runBlocking {
        controller.selectProvider(InsightsProviderKind.TypeSafeJev)
        controller.updateApiKey(KEY)

        controller.updateModel("jev-1.14.0")
        controller.selectProvider(InsightsProviderKind.TypeSafeJev)

        assertEquals(KEY, controller.config.apiKey)
        assertEquals(KEY, InsightsConfigStore(paths).load().apiKey)
        controller.awaitCredentialRefreshForTest()
    }

    private companion object {
        const val KEY = "literal-test-key"
        const val OTHER_ENDPOINT = "https://insights.example.com/v1/systemone"
    }
}
