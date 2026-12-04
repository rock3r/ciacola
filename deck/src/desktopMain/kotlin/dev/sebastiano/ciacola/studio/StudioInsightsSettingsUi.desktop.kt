package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import dev.sebastiano.ciacola.inspector.insights.showLogsButtonLabel
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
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
 * Right-aligned elevated Studio sheet hosting the single-column Jewel **Insights** Settings page
 * (`Configure…`), matching [StudioThemeSheet] elevation, borders, and `Esc` dismissal semantics.
 */
@Composable
fun StudioInsightsSettingsSheet(
    controller: StudioInsightsController,
    scope: CoroutineScope,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    currentSlideIndexProvider: (() -> Int)? = null,
) {
    val globalColors = JewelTheme.globalColors
    val shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)
    Column(
        modifier = modifier
            .width(INSIGHTS_SETTINGS_SHEET_WIDTH_DP)
            .fillMaxHeight()
            .padding(top = 6.dp, bottom = 6.dp)
            .shadow(elevation = 14.dp, shape = shape)
            .background(globalColors.panelBackground, shape)
            .border(1.dp, globalColors.borders.normal, shape)
            .testTag("ciacola-insights-settings-sheet"),
    ) {
        PanelHeader(
            title = "Insights",
            subtitle = "Decision model & checks",
            closeTooltip = "Close Insights settings (Esc)",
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

    val samplesState = rememberTextFieldState(config.samples.toString())
    LaunchedEffect(config.samples) {
        val target = config.samples.toString()
        if (samplesState.text.toString() != target) {
            samplesState.setTextAndPlaceCursorAtEnd(target)
        }
    }

    fun commitTextFields(): InsightsConfig {
        val nextSamples = samplesState.text.toString().trim().toIntOrNull()?.coerceIn(1, 16)
            ?: controller.config.samples
        val committed = controller.config.copy(
            endpoint = endpointState.text.toString(),
            model = modelState.text.toString(),
            apiKey = apiKeyState.text.toString().trim().takeIf { it.isNotEmpty() },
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

            SettingsLabeledRow(
                label = "Endpoint",
                helper = endpointHelperText(config.provider),
            ) {
                val isDark = JewelTheme.isDark
                TextField(
                    state = endpointState,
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
                        .testTag("ciacola-insights-endpoint-field"),
                )
            }

            SettingsLabeledRow(label = "Model") {
                val isDark = JewelTheme.isDark
                TextField(
                    state = modelState,
                    placeholder = {
                        Text(
                            text = config.provider.defaultModel.ifBlank { "clef-flash" },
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
                                controller.updateModel(modelState.text.toString())
                            }
                        }
                        .testTag("ciacola-insights-model-field"),
                )
            }

            SettingsLabeledRow(
                label = "API key",
                helper = apiKeyHelperText(config.provider),
            ) {
                val isDark = JewelTheme.isDark
                TextField(
                    state = apiKeyState,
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
                            if (!state.isFocused) {
                                controller.updateApiKey(apiKeyState.text.toString())
                            }
                        }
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
                val rowBg = if (disclosureHovered) globalColors.borders.normal.copy(alpha = 0.25f) else Color.Transparent

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(rowBg)
                        .accessibleFocusRing(disclosureFocused, focusRingColor, cornerRadius = 4.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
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
                        SettingsLabeledRow(
                            label = "Samples",
                            helper = "Number of decisions averaged per check (1–16).",
                        ) {
                            TextField(
                                state = samplesState,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .width(88.dp)
                                    .trackAuthoringTextInputFocus()
                                    .onFocusChanged { state ->
                                        if (!state.isFocused) {
                                            val parsed = samplesState.text.toString().trim().toIntOrNull()
                                            if (parsed != null) {
                                                val clamped = parsed.coerceIn(1, 16)
                                                controller.updateSamples(clamped)
                                                samplesState.setTextAndPlaceCursorAtEnd(clamped.toString())
                                            } else {
                                                samplesState.setTextAndPlaceCursorAtEnd(controller.config.samples.toString())
                                            }
                                        }
                                    }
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

            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

            val lintCtrl = controller.lintController
            val ignoreRev = lintCtrl.ignoreRevision
            val currentSlideIndex = (
                if (lintCtrl.auditScope == dev.sebastiano.ciacola.inspector.lint.LintAuditScope.Slide) {
                    lintCtrl.lastAuditedSlideIndex
                } else {
                    null
                }
                ?: currentSlideIndexProvider?.invoke()
                ?: lintCtrl.store.document.slides.indexOfFirst { !it.skipped }
            ).coerceAtLeast(0)
            val ignoreStore = remember(lintCtrl, ignoreRev) { lintCtrl.effectiveIgnoreStore() }
            val decodeResult = remember(lintCtrl, ignoreRev) { lintCtrl.loadSuppressedIgnores() }
            val suppressedEntries = when (decodeResult) {
                is dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult.Loaded ->
                    decodeResult.document.ignores
                is dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult.FallbackEmpty ->
                    emptyList()
            }
            val suppressedLoadError =
                (decodeResult as? dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult.FallbackEmpty)?.reason
            var suppressedExpanded by remember { mutableStateOf(false) }
            var settingsRestoreError by remember(ignoreRev) { mutableStateOf<String?>(null) }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val suppressedInteraction = remember { MutableInteractionSource() }
                val suppressedFocused by suppressedInteraction.collectIsFocusedAsState()
                val suppressedHovered by suppressedInteraction.collectIsHoveredAsState()
                val focusRingColor = rememberAccessibleFocusRingColor()
                val rowBg = if (suppressedHovered) globalColors.borders.normal.copy(alpha = 0.25f) else Color.Transparent

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(rowBg)
                        .accessibleFocusRing(suppressedFocused, focusRingColor, cornerRadius = 4.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = suppressedInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = { suppressedExpanded = !suppressedExpanded },
                        )
                        .semantics {
                            stateDescription = if (suppressedExpanded) "Expanded" else "Collapsed"
                        }
                        .padding(horizontal = 4.dp)
                        .testTag("ciacola-insights-suppressed-toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        key = if (suppressedExpanded) AllIconsKeys.General.ChevronDown else AllIconsKeys.General.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (suppressedEntries.isEmpty()) {
                            "Suppressed"
                        } else {
                            "Suppressed (${suppressedEntries.size})"
                        },
                        style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.Medium),
                        color = globalColors.text.normal,
                    )
                }

                if (suppressedExpanded) {
                    dev.sebastiano.ciacola.inspector.lint.InsightsSuppressedListContent(
                        entries = suppressedEntries,
                        document = lintCtrl.store.document,
                        isReadOnly = ignoreStore == null || ignoreStore.isReadOnly,
                        loadError = suppressedLoadError,
                        restoreError = settingsRestoreError,
                        useLazyList = false,
                        onRestore = { entry ->
                            val ok = lintCtrl.restoreSuppressedIgnore(
                                entry = entry,
                                refreshScope = scope,
                                currentSlideIndex = currentSlideIndex,
                                onExternalRefreshDeck = { controller.checkDeck(scope) },
                                onExternalRefreshSlide = { idx -> controller.checkSlide(scope, idx) },
                            )
                            settingsRestoreError = if (ok) null else "Could not restore this suppressed insight."
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                    )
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
        if (helper != null) {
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
