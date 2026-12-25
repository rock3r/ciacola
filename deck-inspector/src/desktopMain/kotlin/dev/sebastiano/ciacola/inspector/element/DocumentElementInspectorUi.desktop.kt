package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.shortcut.primaryClickText
import dev.sebastiano.ciacola.ui.inspectorSelectionSubtitle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.DesktopClipboard
import dev.sebastiano.ciacola.ui.InspectorHeader
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.StudioScrollGutter
import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.InlineWarningBanner
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/**
 * Document-backed **Design** inspector bound to [DocumentElementInspectorController].
 *
 * Flat collapsible sections (Layers, Parameters, Layout, Fill & Stroke / Surface, Text). Raw
 * document ids never show here (#180): the element reference for agents lives in the App Bar's
 * `⋯ ▸ Developer` submenu (see [selectedElementReference]). Undo/Redo live in the App Bar; pass
 * [showHeaderUndoRedo] only when hosting the inspector standalone.
 *
 * [onCopyText] is kept for source compatibility with existing hosts; the Design tab no longer copies
 * anything itself.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentElementInspectorUi(
    controller: DocumentElementInspectorController,
    modifier: Modifier = Modifier,
    showHeaderUndoRedo: Boolean = false,
    @Suppress("UNUSED_PARAMETER") onCopyText: (String) -> Boolean = DesktopClipboard::copyText,
) {
    // Derived: the save state flips on every edit and save, read-only only when the file is (#229).
    val writable by remember(controller) { derivedStateOf { !controller.store.isReadOnly } }
    CompositionLocalProvider(LocalInspectorEnabled provides writable) {
        // Another deck gets fields of its own: decks share slide and element ids, and undo in a field
        // must not bring back the other deck's text.
        key(controller) { ElementInspectorContent(controller, modifier, showHeaderUndoRedo) }
    }
}

@Composable
private fun ElementInspectorContent(
    controller: DocumentElementInspectorController,
    modifier: Modifier,
    showHeaderUndoRedo: Boolean,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.ElementInspectorRoot)
    // The root reads only what it shows: an edit to another element, slide or the theme leaves this
    // model equal, so the root and its sections do not recompose (#229). Sections read the rest.
    val model by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.elementInspectorRootModel() } }
    val selectedNodeId = model.selectedNodeId
    val presentTargets = model.presentTargets
    val absentTargets = model.absentTargets

    val colors = JewelTheme.globalColors
    val scroll = rememberScrollState()
    val showTopFade by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    val showBottomFade by remember(scroll) { derivedStateOf { scroll.canScrollForward } }
    // Every edit opens and closes a transaction: derived, so that does not recompose the root.
    val hasSomethingToCancel by remember(controller) { derivedStateOf { controller.hasSomethingToCancel() } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.panelBackground)
            // Esc and ⌘A, but no arrow nudge, which only the stage does (#324).
            .elementInspectorPaneBindings(controller, hasSomethingToCancel)
            .testTag("ciacola-doc-element-inspector-root"),
    ) {
        if (showHeaderUndoRedo || selectedNodeId != null) {
            SelectionHeader(controller, showHeaderUndoRedo)
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("ciacola-doc-element-inspector"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(bottom = 32.dp, end = StudioScrollGutter.ContentEnd),
            ) {
                RemapNoticeBanner(controller)
                DocumentLayersTree(controller)

                when {
                    selectedNodeId == null -> {
                        // Nothing selected: the slide itself is what the Design pane edits.
                        DocumentSlideSection(controller)
                        InspectorEmptyState(
                            message = "Select an element on the stage or in Layers. Shift-click, " +
                                primaryClickText() + " or drag a marquee to select several.",
                            testTag = "ciacola-doc-inspector-empty",
                            modifier = Modifier.padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp),
                        )
                    }

                    // Nothing selected is on this build: there is nothing to edit here.
                    presentTargets.isEmpty() -> NotPresentBanner(controller, selectedNodeId)

                    else -> {
                        // The first present node drives the single-node sections; absent ones are noted
                        // and left out of every edit, instead of hiding the whole pane (#177).
                        val node = presentTargets.first().resolved
                        if (absentTargets.isNotEmpty()) AbsentNodesBanner(controller, absentTargets)
                        val specimenDecl = node.specimen?.ref?.let(controller.specimens::find)
                        if (node.specimen != null && specimenDecl != null) {
                            DocumentSpecimenParamsSection(controller = controller, node = node, targets = presentTargets, declaration = specimenDecl)
                        }
                        if (node.loupe != null) {
                            DocumentLoupeSection(controller = controller, node = node, targets = presentTargets)
                        }
                        if (node.particles != null) {
                            DocumentParticlesSection(controller = controller, node = node, targets = presentTargets)
                        }
                        if (node.zoom != null) {
                            DocumentZoomSection(controller = controller, node = node, targets = presentTargets)
                        }
                        if (node.chart != null) {
                            DocumentChartSection(controller = controller, node = node, targets = presentTargets)
                        }
                        if (node.mark != null) {
                            DocumentMarkSection(controller = controller, node = node, targets = presentTargets)
                        }
                        if (node.table != null) {
                            DocumentTableSection(controller = controller, node = node, targets = presentTargets)
                        }
                        // A connector's ends place it, and a mark sits on its text: their X/Y/W/H would be
                        // their container's, and editing them would move that container. Layout is for the
                        // other selected elements only.
                        DocumentLayoutSection(
                            controller = controller,
                            targets = presentTargets.filter { it.resolved.connector == null && it.resolved.mark == null },
                        )
                        DocumentShapeSection(controller = controller, node = node, targets = presentTargets)
                        DocumentCodeSection(controller = controller, node = node, targets = presentTargets)
                        DocumentImageSection(controller = controller, node = node, targets = presentTargets)
                        DocumentConnectorSection(controller = controller, node = node, targets = presentTargets)
                        DocumentFillStrokeSurfaceSection(controller = controller, node = node, targets = presentTargets)
                        if (node.text != null) {
                            DocumentTextSection(controller = controller, node = node, targets = presentTargets)
                        }
                        if (node.connector == null && node.loupe == null) {
                            DocumentRepeatSection(controller = controller, node = node)
                        }
                        // Last, so it does not add a tab stop ahead of the everyday sections.
                        DocumentMagicMoveSection(controller = controller, node = node)
                    }
                }
            }

            if (showTopFade) {
                // Fade scrolled content out under the opaque header so no half-clipped row shows.
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(16.dp)
                        .background(Brush.verticalGradient(listOf(colors.panelBackground, colors.panelBackground.copy(alpha = 0f))))
                        .testTag("ciacola-doc-inspector-scroll-fade"),
                )
            }
            if (showBottomFade) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(20.dp)
                        .background(Brush.verticalGradient(listOf(colors.panelBackground.copy(alpha = 0f), colors.panelBackground)))
                        .testTag("ciacola-doc-inspector-bottom-fade"),
                )
            }
            StudioVerticalScrollbar(scroll, Modifier.testTag("ciacola-doc-element-inspector-scrollbar"))
        }
    }
}

/** What the Design root shows: the selection, the nodes it edits on this build, and the slide. */
@Immutable
private data class ElementInspectorRootModel(
    val selectedNodeId: String?,
    val presentTargets: List<EditTarget>,
    val absentTargets: List<EditTarget>,
)

private fun DocumentElementInspectorController.elementInspectorRootModel(): ElementInspectorRootModel {
    val targets = editTargets()
    val present = targets.filter { JsonMergePatch.isNodePresentAtBeat(it.base, activeBeat) }
    return ElementInspectorRootModel(
        selectedNodeId = selectedResolvedNode()?.id,
        presentTargets = present,
        absentTargets = targets - present.toSet(),
    )
}

@Composable
private fun SelectionHeader(controller: DocumentElementInspectorController, showHeaderUndoRedo: Boolean) {
    val resolved = controller.selectedResolvedNode()
    val name = resolved?.let {
        InspectorDisplayNames.nodeDisplayName(it, specimenLabel = controller.selectedSpecimenDeclaration()?.label)
    }
    InspectorHeader(
        title = name.orEmpty(),
        subtitle = if (resolved != null && name != null) {
            inspectorSelectionSubtitle(
                name = name,
                typeLabel = InspectorDisplayNames.nodeTypeLabel(resolved),
                selectedCount = controller.selectedNodeIds.size,
            )
        } else {
            null
        },
        tag = "ciacola-doc-inspector-sticky-header",
        trailing = if (showHeaderUndoRedo) {
            {
                OutlinedButton(
                    onClick = { controller.performUndo() },
                    enabled = controller.store.canUndo,
                    modifier = Modifier.testTag("ciacola-doc-inspector-undo"),
                ) { Text("Undo", style = inspectorBodyStyle()) }
                OutlinedButton(
                    onClick = { controller.performRedo() },
                    enabled = controller.store.canRedo,
                    modifier = Modifier.testTag("ciacola-doc-inspector-redo"),
                ) { Text("Redo", style = inspectorBodyStyle()) }
            }
        } else {
            null
        },
    )
}

/** `“Title” isn’t on Base.`; generic names (`Group · 17 items`) read `This group isn’t on Base.` */
internal fun absentNodeNotice(name: String, typeLabel: String?, build: String): String =
    if (typeLabel != null && name.startsWith(typeLabel)) {
        "This ${typeLabel.lowercase()} isn\u2019t on $build."
    } else {
        "\u201C$name\u201D isn\u2019t on $build."
    }

/** First beat on which [node] shows on the active slide, with the containers around it. */
private fun firstBeatOnStage(controller: DocumentElementInspectorController, node: NodeSpec): Int {
    val chain = controller.activeSlide()?.let { DocumentElementArrangeOps.findAncestorChain(it.nodes, node.id) }
    return InspectorDisplayNames.firstBeatOnStage(chain ?: listOf(node))
}

/** The notice for selected nodes that are not on this build, which every edit leaves out (#177). */
@Composable
private fun AbsentNodesBanner(controller: DocumentElementInspectorController, absent: List<EditTarget>) {
    val build = buildLabel(controller.activeBeat)
    val message = if (absent.size == 1) {
        val base = absent.single().base
        absentNodeNotice(InspectorDisplayNames.nodeDisplayName(base), InspectorDisplayNames.nodeTypeLabel(base), build) +
            " It is left out of these fields."
    } else {
        "${absent.size} selected elements aren\u2019t on $build. They are left out of these fields."
    }
    val firstBeat = absent.minOf { firstBeatOnStage(controller, it.base) }
    InlineWarningBanner(
        text = message,
        modifier = Modifier
            .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
            .testTag("ciacola-doc-absent-banner"),
        linkActions = {
            if (controller.onNavigateToBeat != null && firstBeat != controller.activeBeat) {
                action("Go to ${buildLabel(firstBeat)}") { controller.onNavigateToBeat?.invoke(firstBeat) }
            }
        },
    )
}

@Composable
private fun NotPresentBanner(controller: DocumentElementInspectorController, nodeId: String) {
    val colors = JewelTheme.globalColors
    val base = controller.selectedBaseNode()
    val firstBeat = base?.let { firstBeatOnStage(controller, it) } ?: 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 10.dp)
            .testTag("ciacola-doc-node-not-present"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val name = base?.let { InspectorDisplayNames.nodeDisplayName(it) } ?: nodeId
        Text(
            text = absentNodeNotice(
                name = name,
                typeLabel = base?.let { InspectorDisplayNames.nodeTypeLabel(it) },
                build = buildLabel(controller.activeBeat),
            ),
            style = inspectorBodyStyle(),
            color = colors.text.normal,
        )
        if (firstBeat != controller.activeBeat) {
            OutlinedButton(
                onClick = { controller.onNavigateToBeat?.invoke(firstBeat) },
                enabled = controller.onNavigateToBeat != null,
                modifier = Modifier.testTag("ciacola-doc-go-to-build"),
            ) { Text("Go to ${buildLabel(firstBeat)}", style = inspectorBodyStyle()) }
        }
    }
}

@Composable
private fun RemapNoticeBanner(controller: DocumentElementInspectorController) {
    if (controller.remapNotices.isEmpty()) return
    val colors = JewelTheme.globalColors
    val warning = colors.outlines.warning
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(InspectorTokens.SectionHorizontalPadding, 8.dp)
            .clip(RoundedCornerShape(InspectorTokens.Corner))
            .border(1.dp, warning.copy(alpha = 0.7f), RoundedCornerShape(InspectorTokens.Corner))
            .padding(8.dp)
            .testTag("ciacola-remap-notice-banner"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Manual fragment delays updated (${controller.remapNotices.size})",
                style = inspectorBodyStyle(),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { controller.dismissRemapNotices() },
                modifier = Modifier.testTag("ciacola-remap-notice-dismiss"),
            ) { Text("Dismiss", style = inspectorBodyStyle()) }
        }
        for (notice in controller.remapNotices.take(4)) {
            Text("• Removed the manual delay of ${notice.fragmentName}", style = inspectorCaptionStyle(), color = colors.text.info)
        }
    }
}

/**
 * The `slideId/nodeId` reference of the one selected element, for pasting into an agent prompt, or
 * `null` when no element is selected. Only the App Bar's `⋯ ▸ Developer` submenu shows it: the
 * author-facing inspector never shows raw ids (#180).
 */
fun DocumentElementInspectorController.selectedElementReference(): String? {
    val nodeId = selectedResolvedNode()?.id ?: return null
    val slideId = activeSlide()?.id ?: return null
    return InspectorDisplayNames.rawReference(slideId, nodeId)
}
