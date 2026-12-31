package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.insights.InsightsCommandOutput
import dev.sebastiano.ciacola.inspector.insights.InsightsCredentialResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsHttpTextResponse
import dev.sebastiano.ciacola.inspector.insights.InsightsModelLister
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The Insights settings fields flag a value Studio cannot use while the author types, with the
 * Jewel error outline, a message under the field and an accessible error. An invalid value is not
 * saved and is not changed in silence (#221).
 */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class StudioInsightsSettingsValidationTest {

    @Test
    fun samplesMustBeAWholeNumberFromOneToSixteen() {
        assertNull(insightsSamplesDraftError("1"))
        assertNull(insightsSamplesDraftError(" 16 "))
        assertEquals(8, insightsSamplesDraftValue("8"))
        for (draft in listOf("", "0", "17", "40", "-3", "2.5", "five")) {
            assertEquals("Enter a whole number from 1 to 16", insightsSamplesDraftError(draft), "for '$draft'")
            assertNull(insightsSamplesDraftValue(draft), "for '$draft'")
        }
    }

    @Test
    fun apiKeyFlagsOnlyReferencesWithAMissingPart() {
        for (draft in listOf("", "sk-placeholder-0000", "op://Vault/Item/field", "!echo placeholder", "env:API_KEY", "~/keys/demo.key")) {
            assertNull(insightsApiKeyDraftError(draft), "for '$draft'")
        }
        assertNotNull(insightsApiKeyDraftError("op://"))
        assertNotNull(insightsApiKeyDraftError("`op://`"), "a pasted reference is cleaned before the check")
        assertNotNull(insightsApiKeyDraftError("!"))
        assertNotNull(insightsApiKeyDraftError("!   "))
        assertNotNull(insightsApiKeyDraftError("env:"))
        assertNotNull(insightsApiKeyDraftError("env:1BAD-NAME"))
    }

    @Test
    fun anOutOfRangeSamplesValueShowsAnErrorAndIsNotSaved() = runComposeUiTest {
        withSettingsPage { controller ->
            onNodeWithTag("ciacola-insights-advanced-toggle").performClick()
            waitForIdle()
            val savedSamples = controller.config.samples

            onNodeWithTag("ciacola-insights-samples-field").performClick()
            onNodeWithTag("ciacola-insights-samples-field").performTextReplacement("40")
            waitForIdle()
            onNodeWithTag("ciacola-insights-samples-error").assertTextEquals("Enter a whole number from 1 to 16")
            onNodeWithTag("ciacola-insights-samples-field").assert(hasError("Enter a whole number from 1 to 16"))

            // Leaving the field keeps the text and the error: the value is not clamped to 16 in silence.
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            waitForIdle()
            assertEquals(savedSamples, controller.config.samples)
            onNodeWithTag("ciacola-insights-samples-field").assertTextEquals("40")
            onNodeWithTag("ciacola-insights-samples-error").assertExists()

            // A valid value clears the error and is saved when the field loses focus.
            onNodeWithTag("ciacola-insights-samples-field").performClick()
            onNodeWithTag("ciacola-insights-samples-field").performTextReplacement("8")
            waitForIdle()
            onNodeWithTag("ciacola-insights-samples-error").assertDoesNotExist()
            onNodeWithTag("ciacola-insights-samples-field").assert(hasNoError())
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            waitForIdle()
            assertEquals(8, controller.config.samples)
        }
    }

    @Test
    fun anIncompleteApiKeyReferenceShowsAnErrorAndIsNotSaved() = runComposeUiTest {
        withSettingsPage { controller ->
            val savedKey = controller.config.apiKey

            onNodeWithTag("ciacola-insights-apikey-field").performClick()
            onNodeWithTag("ciacola-insights-apikey-field").performTextReplacement("op://")
            waitForIdle()
            onNodeWithTag("ciacola-insights-apikey-error")
                .assertTextEquals("Complete the 1Password reference, for example op://Vault/Item/field")
            onNodeWithTag("ciacola-insights-apikey-field").assert(hasError())
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            waitForIdle()
            assertEquals(savedKey, controller.config.apiKey)

            onNodeWithTag("ciacola-insights-apikey-field").performClick()
            onNodeWithTag("ciacola-insights-apikey-field").performTextReplacement("env:PLACEHOLDER_KEY")
            waitForIdle()
            onNodeWithTag("ciacola-insights-apikey-error").assertDoesNotExist()
            onNodeWithTag("ciacola-insights-apikey-field").assert(hasNoError())
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            waitForIdle()
            assertEquals("env:PLACEHOLDER_KEY", controller.config.apiKey)
        }
    }

    @Test
    fun anInvalidEndpointIsNamedAsTheFieldsError() = runComposeUiTest {
        withSettingsPage {
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            onNodeWithTag("ciacola-insights-endpoint-field").performTextReplacement("127.0.0.1:8080")
            waitForIdle()
            onNodeWithTag("ciacola-insights-endpoint-field").assert(hasError())
            onNodeWithTag("ciacola-insights-endpoint-field").performTextReplacement("http://127.0.0.1:8080/v1")
            waitForIdle()
            onNodeWithTag("ciacola-insights-endpoint-field").assert(hasNoError())
        }
    }

    @Test
    fun openingAndClosingThePageSavesNothing() = runComposeUiTest {
        var open by mutableStateOf(true)
        withSettingsPage(isOpen = { open }) { controller ->
            onNodeWithTag("ciacola-insights-advanced-toggle").performClick()
            waitForIdle()
            runOnIdle { open = false }
            waitForIdle()

            assertFalse(controller.config.backendConfigured, "nobody chose a backend")
            assertFalse(Files.exists(controller.configStore.configFile), "nothing was changed, so nothing is saved")
        }
    }

    @Test
    fun closingThePageSavesTheFieldThatIsStillBeingEdited() = runComposeUiTest {
        var open by mutableStateOf(true)
        withSettingsPage(isOpen = { open }) { controller ->
            onNodeWithTag("ciacola-insights-endpoint-field").performClick()
            onNodeWithTag("ciacola-insights-endpoint-field").performTextReplacement("http://127.0.0.1:8080/v1")
            waitForIdle()

            // Esc and the window's close button remove the page while the field still has focus.
            runOnIdle { open = false }
            waitForIdle()

            assertEquals("http://127.0.0.1:8080/v1", controller.config.endpoint)
            assertEquals("http://127.0.0.1:8080/v1", controller.configStore.load().endpoint)
        }
    }

    @Test
    fun enterSavesTheEndpointAndEscPutsItBack() = runComposeUiTest {
        withSettingsPage { controller ->
            enterSavesAndEscReverts("ciacola-insights-endpoint-field", "http://127.0.0.1:8080/v1", "http://127.0.0.1:9") {
                controller.config.endpoint
            }
        }
    }

    @Test
    fun enterSavesTheModelAndEscPutsItBack() = runComposeUiTest {
        withSettingsPage { controller ->
            enterSavesAndEscReverts("ciacola-insights-model-field", "my-model", "other") { controller.config.model }
        }
    }

    @Test
    fun enterSavesTheSamplesAndEscPutsThemBack() = runComposeUiTest {
        withSettingsPage { controller ->
            onNodeWithTag("ciacola-insights-advanced-toggle").performClick()
            enterSavesAndEscReverts("ciacola-insights-samples-field", "8", "40") { controller.config.samples.toString() }

            onNodeWithTag("ciacola-insights-samples-field").performTextReplacement("40")
            onNodeWithTag("ciacola-insights-samples-field").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(8, controller.config.samples, "Enter does not save a value out of range")
            onNodeWithTag("ciacola-insights-samples-field").assertTextEquals("40")
        }
    }

    @Test
    fun anotherProviderDoesNotGetTheTypedApiKey() = runComposeUiTest {
        typedApiKeyStaysWithItsProvider(typed = "placeholder-key", saved = "placeholder-key")
    }

    @Test
    fun anotherProviderDoesNotGetAnIncompleteApiKeyReference() = runComposeUiTest {
        typedApiKeyStaysWithItsProvider(typed = "op://", saved = null)
    }

    /** No key is saved before, so the saved key is the same before and after the choice of the other provider. */
    private fun ComposeUiTest.typedApiKeyStaysWithItsProvider(typed: String, saved: String?) {
        withSettingsPage { controller ->
            chooseProvider("typesafejev")
            assertNull(controller.config.apiKey)
            onNodeWithTag("ciacola-insights-apikey-field").performTextReplacement(typed)
            waitForIdle()

            chooseProvider("custom")

            assertEquals(InsightsProviderKind.Custom, controller.config.provider)
            assertNull(controller.config.apiKey)
            onNodeWithTag("ciacola-insights-apikey-field").assert(hasEditableText(""))

            chooseProvider("typesafejev")
            assertEquals(saved, controller.config.apiKey)
            onNodeWithTag("ciacola-insights-apikey-field").assert(hasEditableText(saved.orEmpty()))
        }
    }

    private fun ComposeUiTest.chooseProvider(name: String) {
        onNodeWithTag("ciacola-insights-provider-dropdown").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-insights-provider-$name", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun hasEditableText(text: String): SemanticsMatcher =
        SemanticsMatcher("has the text '$text'") { node ->
            node.config.getOrElseNullable(SemanticsProperties.EditableText) { null }?.text == text
        }

    /** Types [text] and presses Enter, then types [dropped] and presses Esc, all without leaving the field. */
    private fun ComposeUiTest.enterSavesAndEscReverts(tag: String, text: String, dropped: String, saved: () -> String) {
        val field = onNodeWithTag(tag)
        field.performClick()
        field.performTextReplacement(text)
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(text, saved(), "Enter saves the typed text")

        field.performTextReplacement(dropped)
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        field.assertTextEquals(text)
        assertEquals(text, saved(), "Esc saves nothing")
    }

    private fun hasError(message: String? = null): SemanticsMatcher =
        SemanticsMatcher("has error ${message.orEmpty()}") { node ->
            val error = node.config.getOrElseNullable(SemanticsProperties.Error) { null }
            error != null && (message == null || error == message)
        }

    private fun hasNoError(): SemanticsMatcher = SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)

    private fun ComposeUiTest.withSettingsPage(
        isOpen: () -> Boolean = { true },
        block: ComposeUiTest.(StudioInsightsController) -> Unit,
    ) {
        val temp = Files.createTempDirectory("ciacola-settings-validation-")
        try {
            val paths = CiacolaAppPaths(
                configDir = temp.resolve("config"),
                cacheDir = temp.resolve("cache"),
                logDir = temp.resolve("logs"),
                dataDir = temp.resolve("data"),
            )
            val deck = DeckDocument(id = "validation", title = "Validation", slides = listOf(SlideSpec(id = "s1", title = "S1")))
            val lint = DocumentDeckLintController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
            val controller = StudioInsightsController(
                lintController = lint,
                appPaths = paths,
                // Model listing never runs a helper or touches the network in tests.
                modelLister = InsightsModelLister(
                    credentialResolver = InsightsCredentialResolver(
                        env = { null },
                        commandRunner = { _, _ -> InsightsCommandOutput(0, "placeholder", "") },
                    ),
                    transport = { _, _, _ -> InsightsHttpTextResponse(404, "") },
                ),
            )
            try {
                setKeymapContent {
                    val scope = rememberCoroutineScope()
                    CiacolaJewelTheme(isDark = false) {
                        Box(Modifier.size(440.dp, 900.dp)) {
                            if (isOpen()) InsightsSettingsPage(controller = controller, scope = scope)
                        }
                    }
                }
                waitForIdle()
                block(controller)
            } finally {
                controller.close()
                lint.close()
            }
        } finally {
            temp.deleteRecursively()
        }
    }
}
