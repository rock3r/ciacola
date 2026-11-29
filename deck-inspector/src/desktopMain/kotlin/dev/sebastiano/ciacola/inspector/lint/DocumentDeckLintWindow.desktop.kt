package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.inspector.design.InspectorSegmented
import dev.sebastiano.ciacola.inspector.design.InspectorTokens
import dev.sebastiano.ciacola.inspector.design.InspectorTooltip
import dev.sebastiano.ciacola.inspector.design.designActivatableFocus
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.design.inspectorAccent
import dev.sebastiano.ciacola.inspector.design.inspectorBodyStyle
import dev.sebastiano.ciacola.inspector.design.inspectorCaptionStyle
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaPrimaryButton
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/**
 * Standalone [EaselWindow] hosting [DocumentDeckLintPanel] (`F8`) and the `Linter` menu bar.
 */
class DocumentDeckLintWindow(
    var controller: DocumentDeckLintController,
    var isDarkProvider: () -> Boolean = { true },
    var currentSlideIndexProvider: () -> Int = { 0 },
    var themeNamesProvider: () -> List<String> = { controller.store.document.themes.keys.toList() },
    var onJumpToIssue: ((DocumentLintIssue) -> Unit)? = null,
    var isLinterShownProvider: () -> Boolean = { false },
    var onToggleLinter: () -> Unit = {},
    var onPreviewKeyHandler: ((KeyEvent) -> Boolean)? = null,
    var auditScope: CoroutineScope? = null,
    var onExternalCheckDeck: ((CoroutineScope) -> Unit)? = null,
    var onExternalCheckSlide: ((CoroutineScope, Int) -> Unit)? = null,
    var onExternalCancelChecks: (() -> Unit)? = null,
    var isCheckingCopyInsightsProvider: () -> Boolean = { false },
    var copyInsightsErrorProvider: () -> String? = { null },
    var onOpenInsightsSettings: (() -> Unit)? = null,
    var onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)? = null,
    var onRestoreStageFocus: (() -> Unit)? = null,
) : EaselWindow {
    override val name: String = "Linter"
    override val initialSize: DpSize = DpSize(440.dp, 640.dp)
    override val minimumSize: DpSize = DpSize(360.dp, 420.dp)
    override var visible: Boolean by mutableStateOf(false)

    @Composable
    override fun MenuScope.Menu() {
        val menuScope = rememberCoroutineScope()
        val effectiveScope = auditScope ?: menuScope
        val checkingCopy = isCheckingCopyInsightsProvider()
        CheckboxItem(
            text = "Show Deck Linter (F8)",
            checked = isLinterShownProvider(),
            onCheckedChange = { onToggleLinter() },
        )
        Separator()
        Item(
            text = "Lint Current Slide",
            enabled = !controller.isAuditing && !controller.isPaused,
            onClick = {
                if (!controller.isPaused) {
                    val slideIdx = currentSlideIndexProvider()
                    val external = onExternalCheckSlide
                    if (external != null) {
                        external(effectiveScope, slideIdx)
                    } else {
                        effectiveScope.launch {
                            controller.lintSlideNow(
                                slideIndex = slideIdx,
                                themeNames = themeNamesProvider(),
                            )
                        }
                    }
                }
            },
        )
        Item(
            text = when {
                controller.isAuditing || checkingCopy -> "Cancel Full-Deck Audit"
                controller.isPaused && controller.hasPausedAudit -> "Cancel Paused Full-Deck Audit"
                controller.isPaused -> "Audit Full Deck (Paused while presenting)"
                else -> "Audit Full Deck"
            },
            enabled = !controller.isPaused || controller.isAuditing || controller.hasPausedAudit || checkingCopy,
            onClick = {
                when {
                    controller.isAuditing || controller.hasPausedAudit || checkingCopy -> {
                        val cancelExternal = onExternalCancelChecks
                        if (cancelExternal != null) cancelExternal() else controller.cancelAudit()
                    }
                    !controller.isPaused -> {
                        val external = onExternalCheckDeck
                        if (external != null) {
                            external(effectiveScope)
                        } else {
                            controller.startFullDeckAudit(
                                scope = effectiveScope,
                                themeNames = themeNamesProvider(),
                            )
                        }
                    }
                }
            },
        )
    }

    @Composable
    override fun Content() {
        val panelScope = auditScope ?: rememberCoroutineScope()
        CiacolaJewelTheme(isDark = isDarkProvider()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onPreviewKeyEvent { ev -> onPreviewKeyHandler?.invoke(ev) == true },
            ) {
                DocumentDeckLintPanel(
                    controller = controller,
                    currentSlideIndex = currentSlideIndexProvider(),
                    themeNamesProvider = themeNamesProvider,
                    onJumpToIssue = onJumpToIssue,
                    compactHorizontal = false,
                    auditScope = panelScope,
                    onExternalCheckDeck = onExternalCheckDeck?.let { fn -> { fn(panelScope) } },
                    onExternalCheckSlide = onExternalCheckSlide?.let { fn -> { slideIdx -> fn(panelScope, slideIdx) } },
                    onExternalCancelChecks = onExternalCancelChecks,
                    isCheckingCopyInsights = isCheckingCopyInsightsProvider(),
                    copyInsightsError = copyInsightsErrorProvider(),
                    onOpenInsightsSettings = onOpenInsightsSettings,
                    onSendToReview = onSendToReview,
                    onRestoreStageFocus = onRestoreStageFocus,
                )
            }
        }
    }
}

@Composable
fun rememberDocumentDeckLintWindow(
    controller: DocumentDeckLintController,
    isDarkProvider: () -> Boolean = { true },
    currentSlideIndexProvider: () -> Int = { 0 },
    themeNamesProvider: () -> List<String> = { controller.store.document.themes.keys.toList() },
    onJumpToIssue: ((DocumentLintIssue) -> Unit)? = null,
    isLinterShownProvider: () -> Boolean = { false },
    onToggleLinter: () -> Unit = {},
    onPreviewKeyHandler: ((KeyEvent) -> Boolean)? = null,
    auditScope: CoroutineScope? = null,
    onExternalCheckDeck: ((CoroutineScope) -> Unit)? = null,
    onExternalCheckSlide: ((CoroutineScope, Int) -> Unit)? = null,
    onExternalCancelChecks: (() -> Unit)? = null,
    isCheckingCopyInsightsProvider: () -> Boolean = { false },
    copyInsightsErrorProvider: () -> String? = { null },
    onOpenInsightsSettings: (() -> Unit)? = null,
    onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)? = null,
    onRestoreStageFocus: (() -> Unit)? = null,
): DocumentDeckLintWindow = remember {
    DocumentDeckLintWindow(
        controller = controller,
        isDarkProvider = isDarkProvider,
        currentSlideIndexProvider = currentSlideIndexProvider,
        themeNamesProvider = themeNamesProvider,
        onJumpToIssue = onJumpToIssue,
        isLinterShownProvider = isLinterShownProvider,
        onToggleLinter = onToggleLinter,
        onPreviewKeyHandler = onPreviewKeyHandler,
        auditScope = auditScope,
        onExternalCheckDeck = onExternalCheckDeck,
        onExternalCheckSlide = onExternalCheckSlide,
        onExternalCancelChecks = onExternalCancelChecks,
        isCheckingCopyInsightsProvider = isCheckingCopyInsightsProvider,
        copyInsightsErrorProvider = copyInsightsErrorProvider,
        onOpenInsightsSettings = onOpenInsightsSettings,
        onSendToReview = onSendToReview,
        onRestoreStageFocus = onRestoreStageFocus,
    )
}.also {
    it.controller = controller
    it.isDarkProvider = isDarkProvider
    it.currentSlideIndexProvider = currentSlideIndexProvider
    it.themeNamesProvider = themeNamesProvider
    it.onJumpToIssue = onJumpToIssue
    it.isLinterShownProvider = isLinterShownProvider
    it.onToggleLinter = onToggleLinter
    it.onPreviewKeyHandler = onPreviewKeyHandler
    it.auditScope = auditScope
    it.onExternalCheckDeck = onExternalCheckDeck
    it.onExternalCheckSlide = onExternalCheckSlide
    it.onExternalCancelChecks = onExternalCancelChecks
    it.isCheckingCopyInsightsProvider = isCheckingCopyInsightsProvider
    it.copyInsightsErrorProvider = copyInsightsErrorProvider
    it.onOpenInsightsSettings = onOpenInsightsSettings
    it.onSendToReview = onSendToReview
    it.onRestoreStageFocus = onRestoreStageFocus
}
