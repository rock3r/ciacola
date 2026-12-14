package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.studioHoverFill
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import dev.sebastiano.ciacola.inspector.insights.InsightsTestConnectionState
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.insights.normalizeInsightsFieldInput
import dev.sebastiano.ciacola.inspector.insights.requestModelSuggestions
import dev.sebastiano.ciacola.inspector.insights.showLogsButtonLabel
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.ButtonState
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.outlinedSplitButtonStyle
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.ui.component.DefaultButton

/**
 * Right-aligned Studio side sheet hosting the single-column Jewel **Insights** Settings page
 * (`Configure…`). It shares [StudioSideSheetFrame] and the `Esc` dismissal rules with [StudioThemeSheet].
 */
@Composable
fun StudioInsightsSettingsSheet(
    controller: StudioInsightsController,
    scope: CoroutineScope,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    currentSlideIndexProvider: (() -> Int)? = null,
) {
    StudioSideSheetFrame(
        width = INSIGHTS_SETTINGS_SHEET_WIDTH_DP,
        modifier = modifier.testTag("ciacola-insights-settings-sheet"),
    ) {
        PanelHeader(
            title = "Insights",
            subtitle = "Decision model & checks",
            closeTooltip = "Close Insights settings",
            closeShortcut = StudioKeymap.Default.shortcutText(StudioActions.Cancel),
            closeTestTag = "ciacola-insights-settings-close",
            onClose = onClose,
        )
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        InsightsSettingsPage(
            controller = controller,
            scope = scope,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            currentSlideIndexProvider = currentSlideIndexProvider,
        )
    }
}

/**
 * Single-column JetBrains Jewel Settings page for configuring Insights backend settings
 * (`Provider`, `Endpoint`, `Model`, `API key`), running `Test connection`, and inspecting the
 * collapsed `Advanced` section (`Samples`, `Clear verdict cache`, log reveal).
 */
@Composable
fun InsightsSettingsPage(
    controller: StudioInsightsController,
    scope: CoroutineScope = rememberCoroutineScope(),
    modifier: Modifier = Modifier,
    currentSlideIndexProvider: (() -> Int)? = null,
) {
    val globalColors = JewelTheme.globalColors
    val config = controller.config
    val scroll = rememberScrollState()
    var advancedExpanded by remember { mutableStateOf(false) }

    val endpointState = rememberTextFieldState(config.endpoint)
    LaunchedEffect(config.endpoint) {
        if (endpointState.text.toString() != config.endpoint) {
            endpointState.setTextAndPlaceCursorAtEnd(config.endpoint)
        }
    }

    val modelState = rememberTextFieldState(config.model)
    LaunchedEffect(config.model) {
        if (modelState.text.toString() != config.model) {
            modelState.setTextAndPlaceCursorAtEnd(config.model)
        }
    }

    val apiKeyState = rememberTextFieldState(config.apiKey.orEmpty())
    LaunchedEffect(config.apiKey) {
        val target = config.apiKey.orEmpty()
        if (apiKeyState.text.toString() != target) {
            apiKeyState.setTextAndPlaceCursorAtEnd(target)
        }
    }

    // Suggest model names while the user edits the endpoint or key. The catalog debounces,
    // fetches off the UI thread, and drops results for stale input. Uncommitted `op://` or
    // `!command` keys are never resolved: the saved key is used until the field is committed.
    LaunchedEffect(controller) {
        snapshotFlow {
            Triple(controller.config, endpointState.text.toString(), apiKeyState.text.toString())
        }.collect { (_, endpoint, apiKey) ->
            controller.requestModelSuggestions(endpointDraft = endpoint, apiKeyDraft = apiKey)
        }
    }

    val samplesState = rememberTextFieldState(config.samples.toString())
    LaunchedEffect(config.samples) {
        val target = config.samples.toString()
        if (samplesState.text.toString() != target) {
            samplesState.setTextAndPlaceCursorAtEnd(target)
        }
    }

    fun commitTextFields(): InsightsConfig {
        // An invalid draft is never saved: its field keeps showing the error until the author fixes it.
        val nextSamples = insightsSamplesDraftValue(samplesState.text.toString()) ?: controller.config.samples
        val committed = controller.config.copy(
            endpoint = endpointState.text.toString(),
            model = modelState.text.toString(),
            apiKey = apiKeyState.text.toString().trim().let { draft ->
                if (insightsApiKeyDraftError(draft) != null) controller.config.apiKey else draft.takeIf { it.isNotEmpty() }
            },
            samples = nextSamples,
        )
        controller.updateBackendSettings(
            endpoint = committed.endpoint,
            model = committed.model,
            apiKey = committed.apiKey,
            samples = committed.samples,
        )
        return controller.config
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            .testTag("ciacola-insights-settings-page"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(start = 16.dp, end = 22.dp, top = 14.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            controller.configLoadWarning?.let { warning ->
                Text(
                    text = warning,
                    style = JewelTheme.typography.small,
                    color = insightsErrorTextColor(JewelTheme.isDark),
                    modifier = Modifier.testTag("ciacola-insights-config-warning"),
                )
            }

            SettingsLabeledRow(label = "Provider") {
                InspectorMenuComboBox(
                    labelContent = {
                    Text(
                        text = config.provider.displayName,
                        style = JewelTheme.typography.regular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .testTag("ciacola-insights-provider-dropdown"),
                    content = {
                        for (kind in InsightsProviderKind.entries) {
                            selectableItem(
                                selected = config.provider == kind,
                                onClick = {
                                    commitTextFields()
                                    controller.selectProvider(kind)
                                },
                            ) {
                                Text(
                                    text = kind.displayName,
                                    style = JewelTheme.typography.regular,
                                    modifier = Modifier.testTag("ciacola-insights-provider-${kind.name.lowercase()}"),
                                )
                            }
                        }
                    },
                )
            }

            val endpointError = insightsEndpointDraftError(config.provider, endpointState.text.toString())
            SettingsLabeledRow(
                label = "Endpoint",
                helper = endpointHelperText(config.provider).takeIf { endpointError == null },
                error = endpointError,
                errorTestTag = "ciacola-insights-endpoint-error",
            ) {
                val isDark = JewelTheme.isDark
                TextField(
                    state = endpointState,
                    outline = if (endpointError != null) Outline.Error else Outline.None,
                    placeholder = {
                        Text(
                            text = endpointPlaceholderText(config.provider),
                            style = JewelTheme.typography.regular,
                            color = insightsSecondaryTextColor(isDark),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .trackAuthoringTextInputFocus()
                        .onFocusChanged { state ->
                            if (!state.isFocused) {
                                controller.updateEndpoint(endpointState.text.toString())
                            }
                        }
                        .invalidInput(endpointError)
                        .testTag("ciacola-insights-endpoint-field"),
                )
            }

            SettingsLabeledRow(label = "Model") {
                InsightsModelField(
                    state = modelState,
                    placeholder = config.provider.defaultModel.ifBlank { "clef-flash" },
                    suggestions = controller.modelCatalog.models,
                    onCommit = controller::updateModel,
                )
            }

            val apiKeyError = insightsApiKeyDraftError(apiKeyState.text.toString())
            SettingsLabeledRow(
                label = "API key",
                helper = apiKeyHelperText(config.provider).takeIf { apiKeyError == null },
                error = apiKeyError,
                errorTestTag = "ciacola-insights-apikey-error",
            ) {
                val isDark = JewelTheme.isDark
                TextField(
                    state = apiKeyState,
                    outline = if (apiKeyError != null) Outline.Error else Outline.None,
                    placeholder = {
                        Text(
                            text = if (config.provider == InsightsProviderKind.Local) {
                                "Optional for local loopback servers"
                            } else {
                                "op://Vault/Item/key or env:API_KEY"
                            },
                            style = JewelTheme.typography.regular,
                            color = insightsSecondaryTextColor(isDark),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .trackAuthoringTextInputFocus()
                        .onFocusChanged { state ->
                            val draft = apiKeyState.text.toString()
                            if (!state.isFocused && insightsApiKeyDraftError(draft) == null) {
                                controller.updateApiKey(draft)
                            }
                        }
                        .invalidInput(apiKeyError)
                        .testTag("ciacola-insights-apikey-field"),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val testing = controller.testConnectionState == InsightsTestConnectionState.Testing
                val isDark = JewelTheme.isDark
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DefaultButton(
                        onClick = {
                            val committed = commitTextFields()
                            controller.testConnection(scope, overrideConfig = committed)
                        },
                        modifier = Modifier.testTag("ciacola-insights-test-connection"),
                        enabled = !testing,
                    ) {
                        Text(if (testing) "Testing…" else "Test connection", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                when (val testState = controller.testConnectionState) {
                    InsightsTestConnectionState.Idle -> Unit
                    InsightsTestConnectionState.Testing -> {
                        Text(
                            text = "Checking connectivity and calibration…",
                            style = JewelTheme.typography.small,
                            color = insightsSecondaryTextColor(isDark),
                            modifier = Modifier.testTag("ciacola-insights-test-status"),
                        )
                    }
                    is InsightsTestConnectionState.Success -> {
                        Text(
                            text = testState.message,
                            style = JewelTheme.typography.small,
                            color = globalColors.text.normal,
                            modifier = Modifier.testTag("ciacola-insights-test-status"),
                        )
                    }
                    is InsightsTestConnectionState.Error -> {
                        Text(
                            text = testState.message,
                            style = JewelTheme.typography.small,
                            color = insightsErrorTextColor(isDark),
                            modifier = Modifier.testTag("ciacola-insights-test-status"),
                        )
                    }
                }
            }

            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val disclosureInteraction = remember { MutableInteractionSource() }
                val disclosureFocused by disclosureInteraction.collectIsFocusedAsState()
                val disclosureHovered by disclosureInteraction.collectIsHoveredAsState()
                val focusRingColor = rememberAccessibleFocusRingColor()
                val rowBg = if (disclosureHovered) studioHoverFill() else Color.Transparent

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(rowBg)
                        .accessibleFocusRing(disclosureFocused, focusRingColor, cornerRadius = 4.dp)
                        .clickable(
                            interactionSource = disclosureInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                advancedExpanded = !advancedExpanded
                                if (advancedExpanded) controller.refreshCacheCount()
                            },
                        )
                        .semantics {
                            stateDescription = if (advancedExpanded) "Expanded" else "Collapsed"
                        }
                        .padding(horizontal = 4.dp)
                        .testTag("ciacola-insights-advanced-toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        key = if (advancedExpanded) AllIconsKeys.General.ChevronDown else AllIconsKeys.General.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Advanced",
                        style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.Medium),
                        color = globalColors.text.normal,
                    )
                }

                if (advancedExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 2.dp)
                            .testTag("ciacola-insights-advanced-body"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val samplesError = insightsSamplesDraftError(samplesState.text.toString())
                        SettingsLabeledRow(
                            label = "Samples",
                            helper = "Number of decisions averaged per check (1–16).".takeIf { samplesError == null },
                            error = samplesError,
                            errorTestTag = "ciacola-insights-samples-error",
                        ) {
                            TextField(
                                state = samplesState,
                                outline = if (samplesError != null) Outline.Error else Outline.None,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .width(88.dp)
                                    .trackAuthoringTextInputFocus()
                                    .onFocusChanged { state ->
                                        // A value out of range is not clamped in silence: the field keeps it
                                        // and shows the error, and the saved value stays until it is fixed.
                                        val parsed = insightsSamplesDraftValue(samplesState.text.toString())
                                        if (!state.isFocused && parsed != null) controller.updateSamples(parsed)
                                    }
                                    .invalidInput(samplesError)
                                    .testTag("ciacola-insights-samples-field"),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { controller.clearVerdictCache() },
                                modifier = Modifier.testTag("ciacola-insights-clear-cache"),
                            ) {
                                Text("Clear verdict cache", style = JewelTheme.typography.regular)
                            }
                            OutlinedButton(
                                onClick = { controller.showLogsInFileManager() },
                                modifier = Modifier.testTag("ciacola-insights-show-logs"),
                            ) {
                                Text(showLogsButtonLabel(), style = JewelTheme.typography.regular)
                            }
                        }

                        controller.cacheClearFeedback?.let { msg ->
                            Text(
                                text = msg,
                                style = JewelTheme.typography.small,
                                color = insightsSecondaryTextColor(JewelTheme.isDark),
                                modifier = Modifier.testTag("ciacola-insights-cache-feedback"),
                            )
                        }

                        controller.logOpenFeedback?.let { msg ->
                            Text(
                                text = msg,
                                style = JewelTheme.typography.small,
                                color = insightsSecondaryTextColor(JewelTheme.isDark),
                                modifier = Modifier.testTag("ciacola-insights-logs-feedback"),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        VerticalScrollbar(
            scrollState = scroll,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun SettingsLabeledRow(
    label: String,
    helper: String? = null,
    error: String? = null,
    errorTestTag: String? = null,
    control: @Composable () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.Medium),
            color = globalColors.text.normal,
        )
        control()
        if (error != null) {
            // The field's own message, in place of its help text, as in an IntelliJ settings page.
            Text(
                text = error,
                style = JewelTheme.typography.small,
                color = globalColors.text.error,
                modifier = if (errorTestTag != null) Modifier.testTag(errorTestTag) else Modifier,
            )
        } else if (helper != null) {
            Text(
                text = helper,
                style = JewelTheme.typography.small,
                color = insightsSecondaryTextColor(isDark),
            )
        }
    }
}

private fun endpointHelperText(provider: InsightsProviderKind): String = when (provider) {
    InsightsProviderKind.Local -> "Local loopback server (clef-flash, Ollama, MLX)."
    InsightsProviderKind.TypeSafeJev -> "TypeSafe Jev /v1/systemone endpoint."
    InsightsProviderKind.CloudflareWorkersAi -> "Cloudflare Workers AI run URL (with account ID)."
    InsightsProviderKind.Custom -> "Base URL or full /v1/systemone endpoint."
}

private fun endpointPlaceholderText(provider: InsightsProviderKind): String = when (provider) {
    InsightsProviderKind.Local -> "http://localhost:11434/v1/systemone"
    InsightsProviderKind.TypeSafeJev -> "https://api.typesafe.ai/v1/systemone"
    InsightsProviderKind.CloudflareWorkersAi -> "https://api.cloudflare.com/client/v4/accounts/<id>/ai/run"
    InsightsProviderKind.Custom -> "https://host.example/v1/systemone"
}

private fun apiKeyHelperText(provider: InsightsProviderKind): String = when (provider) {
    InsightsProviderKind.Local -> "Leave blank for keyless localhost, or enter op://, env:VAR, file path, or !cmd."
    else -> "Stored as a reference (op://, file path, env:VAR, or !cmd) or literal token in insights.json."
}

/**
 * Inline error for the Endpoint field's current text, or `null` when the Insights client would accept
 * it. A blank field uses the provider's default endpoint. Shown while typing, so a malformed URL no
 * longer surfaces only after Test connection (#221).
 */
internal fun insightsEndpointDraftError(provider: InsightsProviderKind, draft: String): String? {
    if (draft.isBlank()) return null
    val valid = runCatching { InsightsConfig.normalizeEndpointUrl(provider, draft) }.isSuccess
    return if (valid) null else "Enter a full URL starting with http:// or https://"
}

/** Names [message] as the field's error for assistive technology, the way its red outline shows it. */
private fun Modifier.invalidInput(message: String?): Modifier =
    if (message == null) this else semantics { error(message) }

/** The Samples field's value when its text is a whole number from 1 to 16, else `null`. */
internal fun insightsSamplesDraftValue(draft: String): Int? =
    draft.trim().toIntOrNull()?.takeIf { it in INSIGHTS_SAMPLES_RANGE }

/** Inline error for the Samples field's text, or `null` when it is a whole number from 1 to 16. */
internal fun insightsSamplesDraftError(draft: String): String? =
    if (insightsSamplesDraftValue(draft) != null) {
        null
    } else {
        "Enter a whole number from ${INSIGHTS_SAMPLES_RANGE.first} to ${INSIGHTS_SAMPLES_RANGE.last}"
    }

/**
 * Inline error for the API key field's text, or `null` when Studio can read it. A blank field, a
 * literal token and a key file path are accepted here. Only references with a missing part are
 * flagged: an `op://` reference with no path, a `!` with no command, and an `env:` reference without
 * a valid variable name. Studio never runs a helper to check the field.
 */
internal fun insightsApiKeyDraftError(draft: String): String? {
    val spec = normalizeInsightsFieldInput(draft)
    return when {
        spec.isEmpty() -> null
        spec.startsWith("op://") && spec.length <= "op://".length ->
            "Complete the 1Password reference, for example op://Vault/Item/field"
        spec.startsWith("!") && spec.removePrefix("!").isBlank() -> "Enter a command after !"
        spec.startsWith("env:", ignoreCase = true) && !INSIGHTS_ENV_VAR_NAME.matches(spec.substring(4).trim()) ->
            "Enter an environment variable name after env:, for example env:API_KEY"
        else -> null
    }
}

private val INSIGHTS_SAMPLES_RANGE = 1..16
private val INSIGHTS_ENV_VAR_NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
