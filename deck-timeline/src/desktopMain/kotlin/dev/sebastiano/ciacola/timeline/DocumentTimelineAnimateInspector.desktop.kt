package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.ui.InspectorInset
import dev.sebastiano.ciacola.ui.InspectorHeaderContent
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.MIN_FIELD_WIDTH
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StageEditingShortcuts
import dev.sebastiano.ciacola.ui.shortcut.shortcutText
import kotlin.math.roundToInt
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.simpleListItemStyle
import org.jetbrains.jewel.ui.typography

/** Body of the `Animate` tab: follows the timeline selection (beat, transition, track, loop). */
@Composable
internal fun DocumentTimelineRightInspector(
    controller: DocumentTimelineController,
) {
    CompositionLocalProvider(LocalInspectorEnabled provides !controller.store.isReadOnly) {
        RightInspectorContent(controller)
    }
}

@Composable
private fun RightInspectorContent(controller: DocumentTimelineController) {
    multiElementSelection(controller)?.let { ids ->
        DropUnconsumedAddAnimationRequest(controller)
        return MultiElementAnimateInspector(controller, ids)
    }
    when (val sel = controller.selection) {
        DocumentTimelineSelection.None -> {
            // A node selected on stage with no specific track: show that node's own animations (never a transition track).
            val nodeRef = stageNodeTrackRef(controller)
            val highlightedId = controller.highlightedNodeId
            val slideId = controller.currentPresentedSlideId
            when {
                nodeRef != null -> {
                    val refSlideId = (nodeRef as? DocumentTimelineTrackRef.SlideBuildTrack)?.slideId
                        ?: (nodeRef as? DocumentTimelineTrackRef.SpecimenTrackBar)?.slideId
                        ?: slideId
                    val refNodeId = nodeRef.referencedNodeId()
                    if (refSlideId != null && refNodeId != null) {
                        ElementAnimateInspector(
                            controller = controller,
                            slideId = refSlideId,
                            nodeId = refNodeId,
                            activeTrackRef = nodeRef,
                        )
                    } else {
                        SelectedTrackInspectorSection(controller = controller, ref = nodeRef)
                    }
                }
                highlightedId != null && slideId != null -> ElementAnimateInspector(
                    controller = controller,
                    slideId = slideId,
                    nodeId = highlightedId,
                    activeTrackRef = null,
                )
                else -> {
                    DropUnconsumedAddAnimationRequest(controller)
                    SlideAnimateOverview(controller)
                }
            }
        }
        is DocumentTimelineSelection.BeatHeader,
        is DocumentTimelineSelection.TransitionHeader,
        -> {
            DropUnconsumedAddAnimationRequest(controller)
            DocumentMotionStaggerInspector(controller = controller, selection = sel)
        }
        is DocumentTimelineSelection.Loop -> {
            val ref = controller.snapshot.trackRefsByTrackId["doc:loop:${sel.loopId}"]
                as? DocumentTimelineTrackRef.LoopTrackBar ?: return
            LoopWithElementAnimationsSection(controller = controller, ref = ref)
        }
        is DocumentTimelineSelection.Track -> {
            val ref = controller.snapshot.trackRefsByTrackId[sel.trackId] ?: return
            when (ref) {
                is DocumentTimelineTrackRef.SlideBuildTrack -> ElementAnimateInspector(
                    controller = controller,
                    slideId = ref.slideId,
                    nodeId = ref.nodeId,
                    activeTrackRef = ref,
                )
                is DocumentTimelineTrackRef.SpecimenTrackBar -> ElementAnimateInspector(
                    controller = controller,
                    slideId = ref.slideId,
                    nodeId = ref.nodeId,
                    activeTrackRef = ref,
                )
                is DocumentTimelineTrackRef.TransitionTrackBar -> {
                    DropUnconsumedAddAnimationRequest(controller)
                    SelectedTrackInspectorSection(
                        controller = controller,
                        ref = ref,
                    )
                }
                is DocumentTimelineTrackRef.LoopTrackBar -> LoopWithElementAnimationsSection(
                    controller = controller,
                    ref = ref,
                )
            }
        }
    }
}

@Composable
private fun DropUnconsumedAddAnimationRequest(controller: DocumentTimelineController) {
    LaunchedEffect(controller, controller.addAnimationMenuRequestNonce, controller.pendingAddAnimationMenuRequest) {
        if (controller.pendingAddAnimationMenuRequest) {
            controller.consumeAddAnimationMenuRequest()
        }
    }
}

/**
 * First element-owned timeline track (`SlideBuildTrack` or `SpecimenTrackBar`) of the
 * stage-selected node on the presented slide, never resolving a `TransitionTrackBar`.
 */
internal fun stageNodeTrackRef(controller: DocumentTimelineController): DocumentTimelineTrackRef? {
    val nodeId = controller.highlightedNodeId ?: return null
    val slideId = controller.currentPresentedSlideId ?: return null
    return DocumentTimelineSelectionSupport
        .elementOwnTrackRefsForNode(controller.snapshot, slideId, nodeId, controller.currentPresentedBeatIndex)
        .firstOrNull()
        ?.second
}

@Composable
private fun LoopWithElementAnimationsSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.LoopTrackBar,
) {
    LoopPeriodInspectorSection(controller = controller, ref = ref)
    val doc = controller.store.document
    if (DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId) != null) {
        ElementAnimationsSection(
            controller = controller,
            slideId = ref.slideId,
            nodeId = ref.nodeId,
            activeTrackRef = null,
        )
    } else {
        DropUnconsumedAddAnimationRequest(controller)
    }
}

@Composable
private fun ElementAnimateInspector(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    activeTrackRef: DocumentTimelineTrackRef?,
) {
    val row = activeTrackRef?.let { ref ->
        controller.snapshot.snapshot.tracks.firstOrNull { it.trackId == ref.trackId }
    }

    if (activeTrackRef != null) {
        val plan = when (activeTrackRef) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> activeTrackRef.trackPlan
            is DocumentTimelineTrackRef.SpecimenTrackBar -> activeTrackRef.trackPlan
            else -> null
        }
        AnimateInspectorHeader(
            title = stageNodeName(controller, slideId, nodeId),
            caption = row?.blocks?.firstOrNull()?.label,
            rawId = "${activeTrackRef.trackId}\nnode: ${plan?.nodeId ?: nodeId}",
            tag = "ciacola-animate-track-header",
        )
    } else {
        AnimateInspectorHeader(
            title = stageNodeName(controller, slideId, nodeId),
            caption = "No animations",
            rawId = "$slideId/$nodeId",
            tag = "ciacola-animate-node-header",
        )
    }

    ElementAnimationsSection(
        controller = controller,
        slideId = slideId,
        nodeId = nodeId,
        activeTrackRef = activeTrackRef,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ElementAnimationsSection(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    activeTrackRef: DocumentTimelineTrackRef?,
) {
    val doc = controller.store.document
    val slide = doc.slides.firstOrNull { it.id == slideId }
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, nodeId)
    val readOnly = controller.store.isReadOnly

    var headerAddMenuOpen by remember(slideId, nodeId) { mutableStateOf(false) }
    var emptyAddMenuOpen by remember(slideId, nodeId) { mutableStateOf(false) }
    LaunchedEffect(controller, controller.addAnimationMenuRequestNonce, controller.pendingAddAnimationMenuRequest, slideId, nodeId) {
        if (controller.pendingAddAnimationMenuRequest && controller.consumeAddAnimationMenuRequest()) {
            if (!readOnly && node != null) {
                headerAddMenuOpen = true
            }
        }
    }

    val builds = node?.builds.orEmpty()
    InspectorSection(
        title = "Animations",
        testTag = "ciacola-animate-animations",
        trailing = {
            Box {
                IconActionButton(
                    key = AllIconsKeys.General.Add,
                    contentDescription = "Add animation",
                    enabled = !readOnly && node != null,
                    onClick = { headerAddMenuOpen = !headerAddMenuOpen },
                    modifier = Modifier.testTag("ciacola-animate-add-button"),
                    tooltip = {
                        ShortcutTooltipContent("Add animation", shortcutText(StageEditingShortcuts.AddAnimation))
                    },
                )
                if (headerAddMenuOpen && node != null) {
                    AddAnimationPopupMenu(
                        controller = controller,
                        slideId = slideId,
                        nodeId = nodeId,
                        nodeKind = node.kind,
                        nodeOpacity = node.opacity,
                        beatCount = slide?.beats?.size ?: 1,
                        horizontalAlignment = Alignment.End,
                        onDismiss = { headerAddMenuOpen = false },
                    )
                }
            }
        },
    ) {
        if (builds.isEmpty() && activeTrackRef == null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InspectorEmptyState(
                    message = "This element has no animations yet",
                    testTag = "ciacola-animate-node-no-builds",
                ) {
                    Box {
                        DefaultButton(
                            onClick = { emptyAddMenuOpen = !emptyAddMenuOpen },
                            enabled = !readOnly && node != null,
                            modifier = Modifier.testTag("ciacola-animate-add-empty-button"),
                        ) {
                            Text("Add Animation…")
                        }
                        if (emptyAddMenuOpen && node != null) {
                            AddAnimationPopupMenu(
                                controller = controller,
                                slideId = slideId,
                                nodeId = nodeId,
                                nodeKind = node.kind,
                                nodeOpacity = node.opacity,
                                beatCount = slide?.beats?.size ?: 1,
                                horizontalAlignment = Alignment.Start,
                                onDismiss = { emptyAddMenuOpen = false },
                            )
                        }
                    }
                }
                BuildClipboardRow(controller)
            }
        } else if (builds.isNotEmpty()) {
            ElementBuildsList(
                controller = controller,
                slideId = slideId,
                nodeId = nodeId,
                builds = builds,
                activeBuildIndex = (activeTrackRef as? DocumentTimelineTrackRef.SlideBuildTrack)?.buildIndex,
                readOnly = readOnly,
            )
        }
    }
    // The selected build's own sections follow the list, each a section of its own.
    if (activeTrackRef != null) {
        SelectedTrackInspectorSection(
            controller = controller,
            ref = activeTrackRef,
            showHeader = false,
        )
    }

    val outgoingTransition = DocumentTimelineSelectionSupport.outgoingTransitionForNode(
        snapshot = controller.snapshot,
        slideId = slideId,
        nodeId = nodeId,
    )
    if (outgoingTransition != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp)
                .testTag("ciacola-animate-transition-link-row"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Link(
                text = "Also moves in Slide ${outgoingTransition.fromSceneIndex + 1} → ${outgoingTransition.toSceneIndex + 1} · ${TimelineDisplayNames.transitionTypeName(outgoingTransition.transitionSpec.type)}",
                onClick = {
                    controller.selectTransitionHeader(
                        fromSlideId = outgoingTransition.fromSlideId,
                        toSlideId = outgoingTransition.toSlideId,
                    )
                },
                modifier = Modifier.testTag("ciacola-animate-transition-link"),
            )
        }
    }
}

/**
 * An Animations row: the step, the build's place among the step's builds when it shares the step,
 * its kind and effect, and its duration, e.g. `Build 1 · 2 of 2 · Exit · Dissolve · 400 ms` (#146).
 */
internal fun animationRowLabel(builds: List<Build>, index: Int, durationMs: Int?): String {
    val build = builds[index]
    val sameStep = builds.withIndex().filter { it.value.beat == build.beat }
    return buildList {
        add(TimelineDisplayNames.beatLabel(build.beat))
        if (sameStep.size > 1) add("${sameStep.indexOfFirst { it.index == index } + 1} of ${sameStep.size}")
        add(TimelineDisplayNames.buildKindLabel(build, TrackKind.Enter))
        if (durationMs != null) add("$durationMs ms")
    }.joinToString(" · ")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ElementBuildsList(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    builds: List<Build>,
    activeBuildIndex: Int?,
    readOnly: Boolean,
) {
    val listStyle = JewelTheme.simpleListItemStyle
    Column(
        modifier = Modifier.fillMaxWidth().testTag("ciacola-animate-builds-list"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val focusRingColor = rememberAccessibleFocusRingColor()
        for ((idx, build) in builds.withIndex()) {
            val isSelected = idx == activeBuildIndex
            val rowInteraction = remember(slideId, nodeId, idx) { MutableInteractionSource() }
            val rowHovered by rowInteraction.collectIsHoveredAsState()
            val rowFocused by rowInteraction.collectIsFocusedAsState()
            val rowPressed by rowInteraction.collectIsPressedAsState()
            val itemState = ListItemState(
                isSelected = isSelected,
                isActive = isSelected || rowFocused || rowHovered || rowPressed,
            )
            val baseBackground = listStyle.colors.backgroundFor(itemState).value
            val hoverAlpha = if (JewelTheme.isDark) 0.08f else 0.06f
            val rowBackground = when {
                isSelected -> baseBackground
                rowPressed -> JewelTheme.globalColors.text.normal.copy(alpha = 0.14f)
                rowHovered -> JewelTheme.globalColors.text.normal.copy(alpha = hoverAlpha)
                else -> baseBackground
            }
            val rowContentColor = listStyle.colors.contentFor(itemState).value
            val cornerSize = listStyle.metrics.selectionBackgroundCornerSize
            val itemShape = RoundedCornerShape(cornerSize)
            val matchingTrack = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .firstOrNull { it.slideId == slideId && it.nodeId == nodeId && it.buildIndex == idx }
            val canMoveUp = idx > 0 && builds[idx - 1].beat == build.beat
            val canMoveDown = idx < builds.lastIndex && builds[idx + 1].beat == build.beat
            var rowMenuOpen by remember(slideId, nodeId, idx) { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(2.dp)
                    .background(rowBackground, itemShape)
                    .accessibleFocusRing(
                        focused = rowFocused,
                        ringColor = focusRingColor,
                        cornerRadius = 4.dp,
                    )
                    .hoverable(rowInteraction)
                    .clickable(
                        interactionSource = rowInteraction,
                        indication = null,
                        enabled = matchingTrack != null,
                    ) {
                        matchingTrack?.let { controller.selectTrack(it.trackId) }
                    }
                    .semantics { selected = isSelected }
                    .padding(listStyle.metrics.innerPadding)
                    .testTag("ciacola-animate-build-row-$idx"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = animationRowLabel(builds, idx, matchingTrack?.trackPlan?.durationMs),
                    style = studioLabelStyle().copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = rowContentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // Removing is a first-class row action, not only an item in the "…" menu; the
                // element stays selected afterwards (#170).
                Tooltip(tooltip = { Text("Remove animation") }) {
                    IconActionButton(
                        key = AllIconsKeys.General.Remove,
                        contentDescription = "Remove animation",
                        enabled = !readOnly,
                        onClick = { controller.deleteBuild(slideId, nodeId, idx) },
                        modifier = Modifier.size(24.dp).testTag("ciacola-animate-build-row-remove-$idx"),
                    )
                }
                Box {
                    Tooltip(tooltip = { Text("Animation actions") }) {
                        IconActionButton(
                            key = AllIconsKeys.General.Ellipsis,
                            contentDescription = "Animation actions",
                            enabled = !readOnly,
                            onClick = { rowMenuOpen = !rowMenuOpen },
                            modifier = Modifier.size(24.dp).testTag("ciacola-animate-build-row-menu-$idx"),
                        )
                    }
                    if (rowMenuOpen) {
                        PopupMenu(
                            onDismissRequest = {
                                rowMenuOpen = false
                                true
                            },
                            horizontalAlignment = Alignment.End,
                            popupProperties = PopupProperties(focusable = true),
                            modifier = Modifier.testTag("ciacola-animate-build-row-popup-$idx"),
                        ) {
                            selectableItem(
                                selected = false,
                                enabled = canMoveUp,
                                onClick = {
                                    rowMenuOpen = false
                                    controller.moveBuild(slideId, nodeId, idx, idx - 1)
                                },
                            ) { Text("Move Up", style = studioLabelStyle()) }
                            selectableItem(
                                selected = false,
                                enabled = canMoveDown,
                                onClick = {
                                    rowMenuOpen = false
                                    controller.moveBuild(slideId, nodeId, idx, idx + 1)
                                },
                            ) { Text("Move Down", style = studioLabelStyle()) }
                            selectableItem(
                                selected = false,
                                onClick = {
                                    rowMenuOpen = false
                                    controller.duplicateBuild(slideId, nodeId, idx)
                                },
                            ) { Text("Duplicate", style = studioLabelStyle()) }
                            separator()
                            selectableItem(
                                selected = false,
                                onClick = {
                                    rowMenuOpen = false
                                    controller.deleteBuild(slideId, nodeId, idx)
                                },
                            ) { Text("Delete", style = studioLabelStyle()) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddAnimationPopupMenu(
    controller: DocumentTimelineController,
    slideId: String,
    nodeId: String,
    nodeKind: NodeKind?,
    nodeOpacity: Double,
    beatCount: Int,
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    onDismiss: () -> Unit,
) {
    val allEffects = controller.effects.all
    val compatible = allEffects.filter { nodeKind == null || nodeKind in it.supportedNodeKinds }
    val enterEffects = compatible.filter { !it.isEmphasis && it.id != LoupeGlass.MELT }
    val emphasisEffects = compatible.filter { it.isEmphasis }
    val exitEffects = compatible.filter { !it.isEmphasis && it.id != LoupeGlass.EMERGE }

    val sameSlide = controller.currentPresentedSlideId == slideId
    val enterBeat = if (sameSlide) {
        controller.currentPresentedBeatIndex.coerceIn(0, (beatCount - 1).coerceAtLeast(0))
    } else {
        0
    }
    val nonEnterBeat = if (sameSlide && controller.currentPresentedBeatIndex > 0) {
        controller.currentPresentedBeatIndex
    } else {
        1
    }

    fun addEffectBuild(category: String, decl: BuildEffectDeclaration) {
        onDismiss()
        val build = when (category) {
            "Enter" -> Build.Enter(
                beat = enterBeat,
                effect = decl.id,
                durationMs = decl.defaultDurationMs,
                curve = decl.defaultCurve,
            )
            "Emphasis" -> Build.Emphasis(
                beat = nonEnterBeat,
                effect = decl.id,
                durationMs = decl.defaultDurationMs,
                curve = decl.defaultCurve,
            )
            else -> Build.Exit(
                beat = nonEnterBeat,
                effect = decl.id,
                durationMs = decl.defaultDurationMs,
                curve = decl.defaultCurve,
            )
        }
        controller.addBuild(
            slideId = slideId,
            nodeId = nodeId,
            build = build,
            insertBeatIfNeeded = category != "Enter",
        )
    }

    PopupMenu(
        onDismissRequest = {
            onDismiss()
            true
        },
        horizontalAlignment = horizontalAlignment,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier.widthIn(min = 180.dp).testTag("ciacola-animate-add-menu"),
    ) {
        submenu(
            enabled = enterEffects.isNotEmpty(),
            submenu = {
                for (decl in enterEffects) {
                    selectableItem(
                        selected = false,
                        onClick = { addEffectBuild("Enter", decl) },
                    ) {
                        Text(
                            text = TimelineDisplayNames.humanizeId(decl.id),
                            style = studioLabelStyle(),
                            modifier = Modifier.testTag("ciacola-add-anim-enter-${decl.id}"),
                        )
                    }
                }
            },
        ) {
            Text("Enter", style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-add-anim-group-enter"))
        }
        submenu(
            enabled = emphasisEffects.isNotEmpty(),
            submenu = {
                for (decl in emphasisEffects) {
                    selectableItem(
                        selected = false,
                        onClick = { addEffectBuild("Emphasis", decl) },
                    ) {
                        Text(
                            text = TimelineDisplayNames.humanizeId(decl.id),
                            style = studioLabelStyle(),
                            modifier = Modifier.testTag("ciacola-add-anim-emphasis-${decl.id}"),
                        )
                    }
                }
            },
        ) {
            Text("Emphasis", style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-add-anim-group-emphasis"))
        }
        submenu(
            enabled = exitEffects.isNotEmpty(),
            submenu = {
                for (decl in exitEffects) {
                    selectableItem(
                        selected = false,
                        onClick = { addEffectBuild("Exit", decl) },
                    ) {
                        Text(
                            text = TimelineDisplayNames.effectName(decl.id, exit = true),
                            style = studioLabelStyle(),
                            modifier = Modifier.testTag("ciacola-add-anim-exit-${decl.id}"),
                        )
                    }
                }
            },
        ) {
            Text("Exit", style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-add-anim-group-exit"))
        }
        separator()
        selectableItem(
            selected = false,
            onClick = {
                onDismiss()
                controller.addBuild(
                    slideId = slideId,
                    nodeId = nodeId,
                    build = Build.Change(
                        beat = nonEnterBeat,
                        set = buildJsonObject { put("opacity", nodeOpacity) },
                        durationMs = 500,
                    ),
                    insertBeatIfNeeded = true,
                )
            },
        ) {
            Text("Change", style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-add-anim-change"))
        }
    }
}

/**
 * The `Animate` tab's selection header: the same sticky [InspectorHeaderContent] as the Design tab,
 * with the raw id only in the tooltip.
 */
@Composable
internal fun AnimateInspectorHeader(title: String, caption: String?, rawId: String, tag: String) {
    InspectorHeaderContent(
        title = title,
        // A caption that only repeats the title says nothing (#174).
        subtitle = caption?.takeIf { it.trim() != title.trim() },
        tag = tag,
        tooltip = rawId,
    )
}

/** Section overflow menu (destructive actions live here, never next to the curve fields). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SectionOverflowMenu(tag: String, items: List<Triple<String, String, () -> Unit>>) {
    if (items.isEmpty()) return
    var open by remember(tag) { mutableStateOf(false) }
    Box {
        Tooltip(tooltip = { Text("More actions") }) {
            IconActionButton(
                key = AllIconsKeys.General.Ellipsis,
                contentDescription = "More actions",
                onClick = { open = !open },
                modifier = Modifier.size(24.dp).testTag("ciacola-animate-overflow-$tag"),
            )
        }
        if (open) {
            PopupMenu(
                onDismissRequest = {
                    open = false
                    true
                },
                horizontalAlignment = Alignment.End,
                popupProperties = PopupProperties(focusable = true),
            ) {
                for ((label, itemTag, action) in items) {
                    selectableItem(selected = false, onClick = { open = false; action() }) {
                        Text(label, style = studioLabelStyle(), modifier = Modifier.testTag(itemTag))
                    }
                }
            }
        }
    }
}

/** Formats loop repetition count for inspector captions, sub-comp headers, and transport titles. */
/** The Loop pane caption's account of how often a loop plays, in words. */
internal fun loopRepeatCaption(iterations: Int?): String = when {
    iterations == null -> "Repeats forever"
    iterations == 1 -> "Plays once"
    else -> "Plays $iterations times"
}

/** How a loop repeats, as the Loop pane's Repeat control offers it. */
private enum class LoopRepeatMode(val label: String) { Once("Once"), Count("Count"), Forever("Forever") }

internal fun formatLoopRepeatLabel(iterations: Int?): String = when {
    iterations == null -> "∞"
    iterations == 1 -> "Once"
    else -> "${iterations}×"
}

@Composable
private fun LoopPeriodInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.LoopTrackBar,
) {
    val periodDrag = rememberSliderGesture(
        target = ref.loopId,
        onBegin = { controller.beginGesture("Adjust loop period ${ref.label}") },
        onCommit = { controller.commitActiveGesture() },
    )
    val pauseDrag = rememberSliderGesture(
        target = ref.loopId,
        onBegin = { controller.beginGesture("Adjust loop pause ${ref.label}") },
        onCommit = { controller.commitActiveGesture() },
    )
    val doc = controller.store.document
    val overridden = ref.loopId in doc.loopPeriodsMs || ref.loopId in doc.loopConfigs
    val slideList = ref.sceneIndices.sorted().joinToString(", ") { "${it + 1}" }
    val slideScopeText = if (ref.sceneIndices.size > 1) "Slides $slideList" else "Slide $slideList"
    val pauseText = if (ref.effectivePauseMs > 0L) {
        val activeMs = (ref.effectivePeriodMs - ref.effectivePauseMs).coerceAtLeast(0L)
        " · ${activeMs}ms + ${ref.effectivePauseMs}ms pause"
    } else {
        ""
    }
    val repeatText = " · ${loopRepeatCaption(ref.effectiveIterations)}"
    AnimateInspectorHeader(
        title = "Loop · ${ref.label}",
        caption = "$slideScopeText$pauseText$repeatText",
        rawId = ref.loopId,
        tag = "ciacola-animate-loop-header",
    )
    InspectorSection(title = "Timing", testTag = "ciacola-animate-section-loop-timing") {
        // One label column, so both sliders and the Repeat control start at the same x.
        InspectorRow("Period", labelStyle = studioLabelStyle()) {
            Slider(
                enabled = LocalInspectorEnabled.current,
                value = ref.effectivePeriodMs.toFloat().coerceIn(200f, 20_000f),
                valueRange = 200f..20_000f,
                onValueChange = { raw ->
                    periodDrag.onChange()
                    val snapped = ((raw / 50f).roundToInt() * 50L).coerceAtLeast(200L)
                    controller.setLoopPeriodMs(ref.loopId, snapped, useActiveGesture = true)
                },
                onValueChangeFinished = periodDrag::finish,
                modifier = Modifier.weight(1f).testTag("ciacola-loop-period-slider-${ref.loopId}"),
            )
            InspectorNumberField(
                label = "",
                value = ref.effectivePeriodMs.toInt(),
                step = 50,
                range = 200..20_000,
                tag = "loop-period",
                onValueChange = { v, inGesture -> controller.setLoopPeriodMs(ref.loopId, v.toLong(), useActiveGesture = inGesture) },
                onBeginGesture = { controller.beginGesture("Adjust loop period ${ref.label}") },
                onCommitGesture = { controller.commitActiveGesture() },
                suffix = "ms",
                modifier = Modifier.weight(0.6f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
        val maxPauseMs = (ref.effectivePeriodMs - 50L).coerceAtLeast(0L)
        val pauseSliderMax = maxPauseMs.coerceAtLeast(50L).toFloat()
        InspectorRow("Pause", labelStyle = studioLabelStyle()) {
            Slider(
                value = ref.effectivePauseMs.toFloat().coerceIn(0f, pauseSliderMax),
                valueRange = 0f..pauseSliderMax,
                enabled = maxPauseMs > 0L && LocalInspectorEnabled.current,
                onValueChange = { raw ->
                    pauseDrag.onChange()
                    val snapped = ((raw / 50f).roundToInt() * 50L).coerceIn(0L, maxPauseMs)
                    controller.setLoopPauseMs(ref.loopId, snapped, useActiveGesture = true)
                },
                onValueChangeFinished = pauseDrag::finish,
                modifier = Modifier.weight(1f).testTag("ciacola-loop-pause-slider-${ref.loopId}"),
            )
            InspectorNumberField(
                label = "",
                value = ref.effectivePauseMs.toInt(),
                step = 50,
                range = 0..maxPauseMs.toInt(),
                tag = "loop-pause",
                onValueChange = { v, inGesture -> controller.setLoopPauseMs(ref.loopId, v.toLong(), useActiveGesture = inGesture) },
                onBeginGesture = { controller.beginGesture("Adjust loop pause ${ref.label}") },
                onCommitGesture = { controller.commitActiveGesture() },
                suffix = "ms",
                modifier = Modifier.weight(0.6f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
        LoopRepeatRow(controller, ref)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (controller.activeSubCompLoopId != ref.loopId) {
                CompactTextButton("Open loop timeline", { controller.enterLoopSubComp(ref.loopId) }, "ciacola-loop-open-subcomp-${ref.loopId}", editsDeck = false)
            } else {
                CompactTextButton("Back to deck", { controller.exitLoopSubComp() }, "ciacola-loop-exit-subcomp-${ref.loopId}", editsDeck = false)
            }
            if (overridden) {
                CompactTextButton(
                    "Reset defaults",
                    { controller.resetLoopConfig(ref.loopId) },
                    "ciacola-loop-period-reset-${ref.loopId}",
                )
            }
        }
    }
}

@Composable
private fun SelectedTrackInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef,
    showHeader: Boolean = true,
) {
    val plan = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.trackPlan
        is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.trackPlan
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.trackPlan
        is DocumentTimelineTrackRef.LoopTrackBar -> null
    } ?: return
    val row = controller.snapshot.snapshot.tracks.firstOrNull { it.trackId == ref.trackId }
    val isManualNode = hasManualStaggerOverride(controller.store.document, ref)
    val nodeName = row?.label ?: TimelineDisplayNames.humanizeId(plan.nodeId)

    if (showHeader) {
        val trackSlideId = when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> ref.slideId
            is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.slideId
            is DocumentTimelineTrackRef.TransitionTrackBar -> ref.fromSlideId
            is DocumentTimelineTrackRef.LoopTrackBar -> null
        }
        AnimateInspectorHeader(
            title = trackSlideId?.let { stageNodeName(controller, it, plan.nodeId) } ?: nodeName,
            caption = row?.blocks?.firstOrNull()?.label,
            rawId = "${ref.trackId}\nnode: ${plan.nodeId}",
            tag = "ciacola-animate-track-header",
        )
    }

    val resetManual: () -> Unit = {
        when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> controller.resetBeatNodeManualDelay(ref.slideId, ref.beatIndex, ref.nodeId)
            is DocumentTimelineTrackRef.TransitionTrackBar -> controller.resetTransitionNodeManualDelay(ref.fromSlideId, ref.nodeId)
            else -> Unit
        }
    }
    val overflow = buildList {
        if (isManualNode && !controller.store.isReadOnly) add(Triple("Reset manual offset", "ciacola-track-overflow-reset", resetManual))
        add(Triple("Copy ID", "ciacola-track-overflow-copy-id") { controller.clipboardWriter(plan.nodeId) })
        if (ref is DocumentTimelineTrackRef.SlideBuildTrack && !controller.store.isReadOnly) {
            add(
                Triple("Delete animation", "ciacola-doc-track-delete-build") {
                    controller.deleteBuild(ref.slideId, ref.nodeId, ref.buildIndex)
                    Unit
                },
            )
        }
    }

    if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
        InspectorInset { BuildClipboardRow(controller) }
        BuildEffectInspectorSection(controller, ref)
    }

    InspectorSection(
        title = "Timing",
        testTag = "ciacola-animate-section-track-timing",
        trailing = { SectionOverflowMenu("track", overflow) },
    ) {
        if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
            // The build's own delay from its trigger (the click, or the build it plays with or after),
            // as Keynote shows it. Where the bar sits in the step is in the bar's tooltip.
            BuildDelayField(controller, ref, nodeName)
        } else {
            InspectorNumberField(
                label = "Start",
                value = plan.startMs,
                tag = "track-start",
                onValueChange = { v, g -> controller.dragTrackBarStart(ref, v, useActiveGesture = g) },
                onBeginGesture = { controller.beginGesture("Move start of $nodeName") },
                onCommitGesture = { controller.commitActiveGesture() },
                suffix = "ms",
                modifier = Modifier.fillMaxWidth(),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
        InspectorNumberField(
            label = "Duration",
            value = plan.durationMs,
            tag = "track-duration",
            onValueChange = { v, g -> controller.resizeTrackBarDuration(ref, v, useActiveGesture = g) },
            onBeginGesture = { controller.beginGesture("Resize duration of $nodeName") },
            onCommitGesture = { controller.commitActiveGesture() },
            suffix = "ms",
            modifier = Modifier.fillMaxWidth(),
            textInputModifier = Modifier.studioTextInputFocus(),
        )
        if (ref is DocumentTimelineTrackRef.TransitionTrackBar) {
            val sharedPhase = DocumentTimelineMutationSupport.phaseForTransitionKind(ref.trackPlan.kind)
            if (sharedPhase != null) {
                val sharedCount = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
                    .count { other ->
                        other.fromSlideId == ref.fromSlideId && other.toSlideId == ref.toSlideId &&
                            DocumentTimelineMutationSupport.phaseForTransitionKind(other.trackPlan.kind) == sharedPhase
                    }
                // "Shared by 1 element" is not sharing: the note appears only with others (#174).
                if (sharedCount > 1) {
                    Text(
                        text = "${sharedPhase.name} duration is shared by $sharedCount elements",
                        style = studioCaptionStyle(),
                        color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f),
                    )
                }
            }
        }
        if (isManualNode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Manual start offset", style = studioLabelStyle(), color = JewelTheme.globalColors.text.normal)
                CompactTextButton("Reset", resetManual, "ciacola-track-manual-reset")
            }
        }
    }

    InspectorSection(title = "Curve", testTag = "ciacola-animate-section-track-curve") {
        DocumentTimelineCurveEditor(
            targetKey = ref.trackId,
            curve = plan.curve,
            onBeginGesture = { controller.beginGesture("Edit curve of $nodeName") },
            onCommitGesture = { controller.commitActiveGesture() },
            onCancelGesture = { controller.cancelActiveGesture() },
            onCurveChanged = { curve, inGesture -> controller.updateTrackCurve(ref, curve, useActiveGesture = inGesture) },
            clipboardWriter = controller.clipboardWriter,
        )
    }

    if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
        BuildAxesInspectorSection(controller = controller, ref = ref)
        BuildTintInspectorSection(controller = controller, ref = ref)
        BuildRepeatInspectorSection(controller = controller, ref = ref)
        BuildPathInspectorSection(controller = controller, ref = ref)
    }

    val fragmentSlots = controller.fragmentSlotsFor(ref)
    if (fragmentSlots.isNotEmpty() || controller.currentTextMorphSpec(ref) != null) {
        IntraTextFragmentStaggerEditor(controller = controller, trackRef = ref)
    }
}

/**
 * [nodeId]'s name as the stage shows it, the same as the Design tab's header: resolved at the
 * presented build when [slideId] is the presented slide, else at Base (#149).
 */
internal fun stageNodeName(controller: DocumentTimelineController, slideId: String, nodeId: String): String {
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId)
    val beat = if (slideId == controller.currentPresentedSlideId) controller.currentPresentedBeatIndex else 0
    return TimelineDisplayNames.nodeName(node?.let { JsonMergePatch.resolveNodeAtBeat(it, beat) }, nodeId, controller.specimens)
}

/** `12 words · 45ms cascade` summary for a text track's fragments (bars live in timeline sub-rows). */
internal fun fragmentSummaryLabel(count: Int, by: MorphBy?, stagger: Stagger?): String {
    val unit = when (by) {
        MorphBy.Character -> if (count == 1) "character" else "characters"
        MorphBy.Line -> if (count == 1) "line" else "lines"
        MorphBy.Paragraph -> if (count == 1) "paragraph" else "paragraphs"
        MorphBy.Word, null -> if (count == 1) "word" else "words"
    }
    val ms = stagger?.ms ?: 0
    return if (ms > 0) "$count $unit · ${ms}ms cascade" else "$count $unit · together"
}

/**
 * Repeat: Once, Count or Forever, with the count beside them. The count field always holds its
 * place (enabled only for Count, showing the count Count would use), so choosing an option never
 * moves anything under the pointer.
 */
@Composable
private fun LoopRepeatRow(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.LoopTrackBar) {
    val iterations = ref.effectiveIterations
    val mode = when {
        iterations == null -> LoopRepeatMode.Forever
        iterations == 1 -> LoopRepeatMode.Once
        else -> LoopRepeatMode.Count
    }
    // The count Count returns to: the last one set here, else the loop's own, else 2.
    var lastCount by remember(ref.loopId) { mutableStateOf(ref.defaultIterations?.takeIf { it >= 2 } ?: 2) }
    SideEffect { if (iterations != null && iterations >= 2) lastCount = iterations }
    val buttonStyle = rememberCompactSegmentedStyle()
    InspectorRow("Repeat", labelStyle = studioLabelStyle()) {
        // The options take the room the count field leaves, so the field keeps its slot at any width.
        Box(Modifier.weight(1f)) {
            SegmentedControl(
                buttons = LoopRepeatMode.entries.map { option ->
                    SegmentedControlButtonData(
                        selected = option == mode,
                        content = { _ ->
                            Text(
                                option.label,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("ciacola-loop-repeat-${option.name.lowercase()}-${ref.loopId}"),
                            )
                        },
                        onSelect = {
                            if (option != mode) {
                                val next = when (option) {
                                    LoopRepeatMode.Once -> 1
                                    LoopRepeatMode.Count -> lastCount
                                    LoopRepeatMode.Forever -> null
                                }
                                controller.setLoopIterations(ref.loopId, next)
                            }
                        },
                    )
                },
                enabled = LocalInspectorEnabled.current,
                buttonStyle = buttonStyle,
                textStyle = studioLabelStyle(),
                modifier = Modifier.testTag("ciacola-loop-repeat-${ref.loopId}"),
            )
        }
        InspectorNumberField(
            label = "",
            value = if (mode == LoopRepeatMode.Count) iterations!! else lastCount,
            step = 1,
            range = 2..99,
            suffix = "×",
            tag = "loop-repeat-count",
            enabled = mode == LoopRepeatMode.Count,
            onValueChange = { v, inGesture -> controller.setLoopIterations(ref.loopId, v, useActiveGesture = inGesture) },
            onBeginGesture = { controller.beginGesture("Adjust loop repeat ${ref.label}") },
            onCommitGesture = { controller.commitActiveGesture() },
            modifier = Modifier.width(MIN_FIELD_WIDTH),
            textInputModifier = Modifier.studioTextInputFocus(),
        )
    }
}
