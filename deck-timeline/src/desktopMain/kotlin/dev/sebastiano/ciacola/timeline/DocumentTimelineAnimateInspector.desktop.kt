package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberNumberScrubLink
import dev.sebastiano.ciacola.ui.numberScrubLabel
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.LoupeBuilds
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorInset
import dev.sebastiano.ciacola.ui.InspectorHeaderContent
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorFieldGrid
import dev.sebastiano.ciacola.ui.InspectorFieldGridDefaults
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.MIN_FIELD_WIDTH
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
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
    // One derived read: a bar drag moves the selected build on every pointer move, but the target
    // stays the same, so nothing below recomposes for it (see AnimateInspectorTargetPolicy).
    val target by remember(controller) { derivedStateOf(AnimateInspectorTargetPolicy) { animateInspectorTarget(controller) } }
    when (val t = target) {
        is AnimateInspectorTarget.Tracks -> {
            DropUnconsumedAddAnimationRequest(controller)
            MultiTrackAnimateInspector(controller, t.refs)
        }
        is AnimateInspectorTarget.Elements -> {
            DropUnconsumedAddAnimationRequest(controller)
            MultiElementAnimateInspector(controller, t.nodeIds)
        }
        is AnimateInspectorTarget.Element -> key(t.site) {
            ElementAnimateInspector(
                controller = controller,
                slideId = t.slideId,
                nodeId = t.nodeId,
                activeTrackRef = t.activeTrackRef,
            )
        }
        is AnimateInspectorTarget.Track -> key(t.site) {
            if (t.dropsAddRequest) DropUnconsumedAddAnimationRequest(controller)
            SelectedTrackInspectorSection(controller = controller, ref = t.ref)
        }
        is AnimateInspectorTarget.Loop -> key(t.site) { LoopWithElementAnimationsSection(controller = controller, ref = t.ref) }
        // Keyed by the header, so a value typed for one step or transition is saved there and never on the next.
        is AnimateInspectorTarget.Header -> key(t.selection) {
            DropUnconsumedAddAnimationRequest(controller)
            DocumentMotionStaggerInspector(controller = controller, selection = t.selection)
        }
        AnimateInspectorTarget.Overview -> {
            DropUnconsumedAddAnimationRequest(controller)
            SlideAnimateOverview(controller)
        }
        AnimateInspectorTarget.Nothing -> Unit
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
    val header by remember(controller, slideId, nodeId) { derivedStateOf { animateHeaderFacts(controller, slideId, nodeId) } }
    AnimateInspectorHeader(
        title = header.title,
        caption = header.caption,
        tag = if (activeTrackRef != null) "ciacola-animate-track-header" else "ciacola-animate-node-header",
    )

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
    // The facts leave out the builds' delays and times, so a bar drag recomposes nothing here.
    val facts by remember(controller, slideId, nodeId) { derivedStateOf { elementAnimationsFacts(controller, slideId, nodeId) } }
    val hasNode = facts.hasNode
    val readOnly = controller.store.isReadOnly

    var headerAddMenuOpen by remember(slideId, nodeId) { mutableStateOf(false) }
    var emptyAddMenuOpen by remember(slideId, nodeId) { mutableStateOf(false) }
    LaunchedEffect(controller, controller.addAnimationMenuRequestNonce, controller.pendingAddAnimationMenuRequest, slideId, nodeId) {
        if (controller.pendingAddAnimationMenuRequest && controller.consumeAddAnimationMenuRequest()) {
            if (!readOnly && hasNode) {
                headerAddMenuOpen = true
            }
        }
    }

    val rows = facts.rows
    InspectorSection(
        title = "Animations",
        testTag = "ciacola-animate-animations",
        trailing = {
            Box {
                IconActionButton(
                    key = AllIconsKeys.General.Add,
                    contentDescription = "Add animation",
                    enabled = !readOnly && hasNode,
                    onClick = { headerAddMenuOpen = !headerAddMenuOpen },
                    modifier = Modifier.testTag("ciacola-animate-add-button").clipDisabledFilter(),
                    tooltip = {
                        ShortcutTooltipContent("Add animation", StudioKeymap.Default.shortcutText(StudioActions.AddAnimation))
                    },
                )
                if (headerAddMenuOpen && hasNode) {
                    AddAnimationPopupMenu(
                        controller = controller,
                        slideId = slideId,
                        nodeId = nodeId,
                        nodeKind = facts.nodeKind,
                        beatCount = facts.beatCount,
                        horizontalAlignment = Alignment.End,
                        onDismiss = { headerAddMenuOpen = false },
                    )
                }
            }
        },
    ) {
        if (rows.isEmpty() && activeTrackRef == null) {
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
                            enabled = !readOnly && hasNode,
                            modifier = Modifier.testTag("ciacola-animate-add-empty-button"),
                        ) {
                            Text("Add Animation…")
                        }
                        if (emptyAddMenuOpen && hasNode) {
                            AddAnimationPopupMenu(
                                controller = controller,
                                slideId = slideId,
                                nodeId = nodeId,
                                nodeKind = facts.nodeKind,
                                beatCount = facts.beatCount,
                                horizontalAlignment = Alignment.Start,
                                onDismiss = { emptyAddMenuOpen = false },
                            )
                        }
                    }
                }
                BuildClipboardRow(controller)
            }
        } else if (rows.isNotEmpty()) {
            ElementBuildsList(
                controller = controller,
                slideId = slideId,
                nodeId = nodeId,
                rows = rows,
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
            showMorphPhases = !facts.hasText,
        )
    }
    // A text node's Morph section shows with or without an animation, and holds its morph phases (#596).
    if (facts.hasText) TextMorphInspectorSection(controller, slideId, nodeId, activeTrackRef)

    val outgoingTransition = facts.transitionLink
    if (outgoingTransition != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp)
                .testTag("ciacola-animate-transition-link-row"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Link(
                text = outgoingTransition.text,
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
    rows: List<AnimationRowFacts>,
    activeBuildIndex: Int?,
    readOnly: Boolean,
) {
    val listStyle = JewelTheme.simpleListItemStyle
    Column(
        modifier = Modifier.fillMaxWidth().testTag("ciacola-animate-builds-list"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val focusRingColor = rememberAccessibleFocusRingColor()
        // The menu stays with its animation when the list changes, and closes when it is gone.
        var openMenu by remember(slideId, nodeId) { mutableStateOf<OpenMenuBuild?>(null) }
        val openMenuIndex = openMenu?.index()
        SideEffect { if (openMenuIndex == null) openMenu = null }
        for ((idx, row) in rows.withIndex()) {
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
            val matchingTrackId = row.trackId
            val canMoveUp = row.canMoveUp
            val canMoveDown = row.canMoveDown
            val rowMenuOpen = idx == openMenuIndex
            /** Closes the menu and runs [action] on its animation, where it is now. */
            fun fromMenu(action: (Int) -> Unit) {
                val index = openMenu?.index()
                openMenu = null
                index?.let(action)
            }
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
                        enabled = matchingTrackId != null,
                    ) {
                        matchingTrackId?.let { controller.selectTrack(it) }
                    }
                    .semantics { selected = isSelected }
                    .padding(listStyle.metrics.innerPadding)
                    .testTag("ciacola-animate-build-row-$idx"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = row.label,
                    style = studioLabelStyle().copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = rowContentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (row.autoReverse) {
                    TimelineAutoReverseIcon(testTag = "ciacola-animate-build-row-autoreverse-$idx")
                }
                // Removing is a first-class row action, not only an item in the "…" menu; the
                // element stays selected afterwards (#170).
                Tooltip(tooltip = { Text("Remove animation") }) {
                    IconActionButton(
                        key = AllIconsKeys.General.Remove,
                        contentDescription = "Remove animation",
                        enabled = !readOnly,
                        onClick = { controller.deleteBuild(slideId, nodeId, idx) },
                        modifier = Modifier.size(24.dp).testTag("ciacola-animate-build-row-remove-$idx").clipDisabledFilter(),
                    )
                }
                Box {
                    Tooltip(tooltip = { Text("Animation actions") }) {
                        IconActionButton(
                            key = AllIconsKeys.General.Ellipsis,
                            contentDescription = "Animation actions",
                            enabled = !readOnly,
                            onClick = { openMenu = if (rowMenuOpen) null else OpenMenuBuild(controller, slideId, nodeId, idx) },
                            modifier = Modifier.size(24.dp).testTag("ciacola-animate-build-row-menu-$idx").clipDisabledFilter(),
                        )
                    }
                    if (rowMenuOpen) {
                        PopupMenu(
                            onDismissRequest = {
                                openMenu = null
                                true
                            },
                            horizontalAlignment = Alignment.End,
                            popupProperties = PopupProperties(focusable = true),
                            modifier = Modifier.testTag("ciacola-animate-build-row-popup-$idx"),
                        ) {
                            selectableItem(
                                selected = false,
                                enabled = canMoveUp,
                                onClick = { fromMenu { controller.moveBuildOnStep(slideId, nodeId, it, down = false) } },
                            ) { Text("Move Up", style = studioLabelStyle()) }
                            selectableItem(
                                selected = false,
                                enabled = canMoveDown,
                                onClick = { fromMenu { controller.moveBuildOnStep(slideId, nodeId, it, down = true) } },
                            ) { Text("Move Down", style = studioLabelStyle()) }
                            if (row.canDuplicate) {
                                selectableItem(
                                    selected = false,
                                    onClick = { fromMenu { controller.duplicateBuild(slideId, nodeId, it) } },
                                ) { Text("Duplicate", style = studioLabelStyle()) }
                            }
                            separator()
                            selectableItem(
                                selected = false,
                                onClick = { fromMenu { controller.deleteBuild(slideId, nodeId, it) } },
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
    beatCount: Int,
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    onDismiss: () -> Unit,
) {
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

    fun effectBuild(kind: BuildEffectEdits.Kind, decl: BuildEffectDeclaration): Build = when (kind) {
        BuildEffectEdits.Kind.Enter -> Build.Enter(beat = enterBeat, effect = decl.id, durationMs = KeyboardTyping.newBuildDurationMs(decl), curve = decl.defaultCurve)
        BuildEffectEdits.Kind.Emphasis -> {
            val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId)
            Build.Emphasis(
                beat = nonEnterBeat,
                effect = decl.id,
                args = node?.let { AccentTintStart.argsFor(decl, EffectAvailability.nodeAtBeat(it, nonEnterBeat)) }.orEmpty(),
                durationMs = KeyboardTyping.newBuildDurationMs(decl),
                curve = decl.defaultCurve,
            )
        }
        BuildEffectEdits.Kind.Exit -> Build.Exit(beat = nonEnterBeat, effect = decl.id, durationMs = KeyboardTyping.newBuildDurationMs(decl), curve = decl.defaultCurve)
    }

    fun addEffectBuild(kind: BuildEffectEdits.Kind, decl: BuildEffectDeclaration) {
        val addedIndex = controller.addBuildImpl(
            slideId = slideId,
            nodeId = nodeId,
            build = effectBuild(kind, decl),
            insertBeatIfNeeded = kind != BuildEffectEdits.Kind.Enter,
        )
        // Play the new animation once on stage, as it now is in the document.
        if (addedIndex != null) controller.playChosenBuild(slideId, nodeId, addedIndex)
    }

    // Axis effects need every face of the element's text to have the axis (see EffectAvailability),
    // as the text stands at the beat the new animation runs on, after any earlier Change.
    val doc = controller.store.document
    val themeName = controller.activeThemeName
    fun unavailableAt(beat: Int): Map<String, String> = EffectAvailability.reasons(
        doc = doc,
        themeName = themeName,
        node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, nodeId)?.let { EffectAvailability.nodeAtBeat(it, beat) },
        effects = controller.effects.all,
        catalog = controller.fontAxisCatalog,
    )
    val unavailableOnEnter = remember(doc, themeName, slideId, nodeId, enterBeat, controller.fontAxisCatalog) { unavailableAt(enterBeat) }
    val unavailableLater = remember(doc, themeName, slideId, nodeId, nonEnterBeat, controller.fontAxisCatalog) { unavailableAt(nonEnterBeat) }
    fun isGlassLoupeAt(beat: Int): Boolean =
        DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, nodeId)?.let { LoupeBuilds.isGlassDuring(it, beat) } == true

    EffectBrowserPopup(
        controller = controller,
        nodeKind = nodeKind,
        isGlassLoupe = { kind -> isGlassLoupeAt(if (kind == BuildEffectEdits.Kind.Enter) enterBeat else nonEnterBeat) },
        initialKind = BuildEffectEdits.Kind.Enter,
        currentEffect = null,
        tagPrefix = "ciacola-add-anim",
        rootTag = "ciacola-animate-add-menu",
        horizontalAlignment = horizontalAlignment,
        onPick = ::addEffectBuild,
        onDismiss = onDismiss,
        unavailableReason = { kind, decl ->
            (if (kind == BuildEffectEdits.Kind.Enter) unavailableOnEnter else unavailableLater)[decl.id]
        },
        // The hovered effect plays on the element on stage, as a new animation would.
        stagePreview = { entry ->
            val build = effectBuild(entry.kind, entry.declaration)
            StageEffectPreview(slideId, nodeId, buildIndex = null, build = build, sweepMs = stageSweepMs(build))
        },
        footer = {
            // A property change is not an effect, so it is offered beside the list rather than in it.
            Link(
                text = "Add a Change Animation Instead",
                onClick = {
                    onDismiss()
                    // It starts with the opacity the element has on that build step, so it changes nothing yet.
                    val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, nodeId)
                    val opacity = node?.let { JsonMergePatch.resolveNodeAtBeat(it, nonEnterBeat).opacity } ?: 1.0
                    controller.addBuild(
                        slideId = slideId,
                        nodeId = nodeId,
                        build = Build.Change(
                            beat = nonEnterBeat,
                            set = buildJsonObject { put("opacity", opacity) },
                            durationMs = BuildChangeEdits.NEW_CHANGE_DURATION_MS,
                        ),
                        insertBeatIfNeeded = true,
                    )
                },
                modifier = Modifier.testTag("ciacola-add-anim-change"),
            )
        },
    )
}

/**
 * The `Animate` tab's selection header: the same sticky [InspectorHeaderContent] as the Design tab.
 * Document ids stay out of it, tooltip included: they are not author vocabulary (#180).
 */
@Composable
internal fun AnimateInspectorHeader(title: String, caption: String?, tag: String) {
    InspectorHeaderContent(
        title = title,
        // A caption that only repeats the title says nothing (#174).
        subtitle = caption?.takeIf { it.trim() != title.trim() },
        tag = tag,
    )
}

/**
 * Section overflow menu (destructive actions live here, never next to the curve fields). It belongs to
 * [targetKey] (the track or selection it acts on): a different target closes an open menu (#230).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SectionOverflowMenu(tag: String, items: List<Triple<String, String, () -> Unit>>, targetKey: Any? = null) {
    if (items.isEmpty()) return
    var open by remember(tag, targetKey) { mutableStateOf(false) }
    Box {
        Tooltip(tooltip = { Text("More actions") }) {
            IconActionButton(
                key = AllIconsKeys.General.Ellipsis,
                contentDescription = "More actions",
                onClick = { open = !open },
                modifier = Modifier.size(24.dp).testTag("ciacola-animate-overflow-$tag").clipDisabledFilter(),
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

/** The Loop pane caption's account of how often a loop plays, in words. */
internal fun loopRepeatCaption(iterations: Int?): String = when {
    iterations == null -> "Repeats forever"
    iterations == 1 -> "Plays once"
    else -> "Plays $iterations times"
}

/** How a loop repeats, as the Loop pane's Repeat control offers it. */
private enum class LoopRepeatMode(val label: String) { Once("Once"), Count("Count"), Forever("Forever") }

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
        tag = "ciacola-animate-loop-header",
    )
    InspectorSection(title = "Timing", testTag = "ciacola-animate-section-loop-timing") {
        // One label column, so both sliders and the Repeat control start at the same x.
        val periodScrub = rememberNumberScrubLink()
        InspectorRow("Period", labelStyle = studioLabelStyle(), labelModifier = Modifier.numberScrubLabel(periodScrub)) {
            Slider(
                enabled = LocalInspectorEnabled.current,
                value = ref.effectivePeriodMs.toFloat().coerceIn(200f, 20_000f),
                valueRange = 200f..20_000f,
                onValueChange = { raw ->
                    if (!periodDrag.onChange()) return@Slider
                    val snapped = ((raw / 50f).roundToInt() * 50L).coerceAtLeast(200L)
                    controller.setLoopPeriodMs(ref.loopId, snapped, useActiveGesture = true)
                },
                onValueChangeFinished = periodDrag::finish,
                modifier = Modifier.weight(1f).endsWithKeyFocus(periodDrag).testTag("ciacola-loop-period-slider-${ref.loopId}"),
            )
            InspectorNumberField(
                label = "",
                accessibleName = "Period",
                scrubLink = periodScrub,
                value = ref.effectivePeriodMs.toInt(),
                step = 50,
                range = 200..20_000,
                tag = "loop-period",
                editTarget = ref.loopId,
                onValueChange = { v, inGesture -> controller.setLoopPeriodMs(ref.loopId, v.toLong(), useActiveGesture = inGesture) },
                onBeginGesture = { controller.beginGesture("Adjust loop period ${ref.label}") },
                onCommitGesture = { controller.commitActiveGesture() },
                suffix = "ms",
                modifier = Modifier.weight(0.6f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
        val maxPauseMs = DocumentTimelineTrackEdits.maxLoopPauseMs(ref.effectivePeriodMs)
        val pauseSliderMax = maxPauseMs.coerceAtLeast(50L).toFloat()
        val pauseScrub = rememberNumberScrubLink()
        InspectorRow("Pause", labelStyle = studioLabelStyle(), labelModifier = Modifier.numberScrubLabel(pauseScrub)) {
            val shownPause = ref.effectivePauseMs.toFloat().coerceIn(0f, pauseSliderMax)
            Slider(
                value = shownPause,
                valueRange = 0f..pauseSliderMax,
                enabled = maxPauseMs > 0L && LocalInspectorEnabled.current,
                onValueChange = { raw ->
                    if (!pauseDrag.onChange()) return@Slider
                    // In a short loop, 1% of the range rounds back to the same pause, so a key moves a whole step.
                    val moved = pauseDrag.keys.atLeastOneStep(raw, shownPause, step = 50f)
                    val snapped = ((moved / 50f).roundToInt() * 50L).coerceIn(0L, maxPauseMs)
                    controller.setLoopPauseMs(ref.loopId, snapped, useActiveGesture = true)
                },
                onValueChangeFinished = pauseDrag::finish,
                modifier = Modifier.weight(1f).endsWithKeyFocus(pauseDrag).testTag("ciacola-loop-pause-slider-${ref.loopId}"),
            )
            InspectorNumberField(
                label = "",
                accessibleName = "Pause",
                scrubLink = pauseScrub,
                value = ref.effectivePauseMs.toInt(),
                step = 50,
                range = 0..maxPauseMs.toInt(),
                tag = "loop-pause",
                editTarget = ref.loopId,
                onValueChange = { v, inGesture -> controller.setLoopPauseMs(ref.loopId, v.toLong(), useActiveGesture = inGesture) },
                onBeginGesture = { controller.beginGesture("Adjust loop pause ${ref.label}") },
                onCommitGesture = { controller.commitActiveGesture() },
                suffix = "ms",
                modifier = Modifier.weight(0.6f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
        LoopRepeatRow(controller, ref)
        LoopStartRows(controller, ref)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (controller.activeSubCompLoopId != ref.loopId) {
                CompactTextButton("Open Loop Timeline", { controller.enterLoopSubComp(ref.loopId) }, "ciacola-loop-open-subcomp-${ref.loopId}", editsDeck = false)
            } else {
                CompactTextButton("Back to Deck", { controller.exitLoopSubComp() }, "ciacola-loop-exit-subcomp-${ref.loopId}", editsDeck = false)
            }
            if (overridden) {
                CompactTextButton(
                    "Reset Defaults",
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
    showMorphPhases: Boolean = true,
) {
    val plan = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.trackPlan
        is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.trackPlan
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.trackPlan
        is DocumentTimelineTrackRef.LoopTrackBar -> null
    } ?: return
    // What the sections show beside the ref, in one derived read: a bar drag leaves it equal.
    val facts by remember(controller, ref) { derivedStateOf { selectedTrackFacts(controller, ref, plan.nodeId) } }
    val isManualNode = facts.isManualNode
    val nodeName = facts.nodeName
    // The pane keeps [ref] while a drag changes only its times, so the Start field reads the live
    // start. Only its cell reads it, so a drag recomposes that cell and nothing else.
    val liveStartMs by remember(controller, ref) { derivedStateOf { controller.liveTrackRef(ref).barPlan?.startMs ?: plan.startMs } }

    if (showHeader) {
        AnimateInspectorHeader(title = facts.header.title, caption = facts.header.caption, tag = "ciacola-animate-track-header")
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

    // A travelling element edits its own move: delay, duration, easing and path.
    val moveElement = ref.magicMoveElement()
    if (moveElement != null) MagicMoveElementSection(controller, moveElement)
    // An unmatched element edits its own exit or enter: effect, direction, timing and stagger offset.
    val unmatched = facts.unmatched
    if (unmatched != null) MagicMoveUnmatchedSection(controller, unmatched)
    val edited = controller.editedTimings.of(ref)
    if (moveElement == null && unmatched == null) InspectorSection(
        title = "Timing",
        testTag = "ciacola-animate-section-track-timing",
        trailing = { SectionOverflowMenu("track", overflow, targetKey = ref.trackId) },
    ) {
        // When and how long, side by side: two compact fields sized to their values.
        val labelWidth = InspectorFieldGridDefaults.WordLabelWidth
        val cellWidth = InspectorFieldGridDefaults.cellWidth(labelWidth, InspectorFieldGridDefaults.TimeFieldWidth)
        InspectorFieldGrid(cellCount = 2, cellWidth = cellWidth, tag = "ciacola-timing-grid") { index ->
            if (index == 0) {
                if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
                    // The build's own delay from its trigger (the click, or the build it plays with
                    // or after), as Keynote shows it. Where the bar sits in the step is in the bar's
                    // tooltip.
                    BuildDelayField(controller, ref, nodeName, Modifier.width(cellWidth), labelWidth, leading = null)
                } else {
                    InspectorNumberField(
                        label = "Start",
                        labelWidth = labelWidth,
                        leading = null,
                        value = liveStartMs,
                        tag = "track-start",
                        enabled = facts.takesOwnStart,
                        editTarget = edited,
                        onValueChange = { v, g -> controller.editTiming(edited) { controller.dragTrackBarStart(controller.liveTrackRef(it), v, useActiveGesture = g) } },
                        onBeginGesture = { controller.beginGesture("Move start of $nodeName") },
                        onCommitGesture = { controller.commitActiveGesture() },
                        suffix = "ms",
                        modifier = Modifier.width(cellWidth),
                        textInputModifier = Modifier.studioTextInputFocus(),
                    )
                }
            } else {
                InspectorNumberField(
                    label = "Duration",
                    labelWidth = labelWidth,
                    leading = null,
                    value = plan.durationMs,
                    tag = "track-duration",
                    enabled = facts.takesOwnLength,
                    editTarget = edited,
                    onValueChange = { v, g -> controller.editTiming(edited) { controller.resizeTrackBarDuration(controller.liveTrackRef(it), v, useActiveGesture = g) } },
                    onBeginGesture = { controller.beginGesture("Resize duration of $nodeName") },
                    onCommitGesture = { controller.commitActiveGesture() },
                    suffix = "ms",
                    modifier = Modifier.width(cellWidth),
                    textInputModifier = Modifier.studioTextInputFocus(),
                )
            }
        }
        if (ref is DocumentTimelineTrackRef.SlideBuildTrack) BuildFrameRateRow(controller, remember(ref) { listOf(ref) })
        facts.sharedPhaseNote?.let { note ->
            Text(text = note, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f))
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

    if (moveElement == null && unmatched == null) InspectorSection(title = "Curve", testTag = "ciacola-animate-section-track-curve") {
        DocumentTimelineCurveEditor(
            targetKey = edited,
            curve = plan.curve,
            onBeginGesture = { controller.beginGesture("Edit curve of $nodeName") },
            onBeginNudge = { burst -> controller.beginGesture("Edit curve of $nodeName", mergeKey = burst) },
            onCommitGesture = { controller.commitActiveGesture() },
            onCancelGesture = { controller.cancelActiveGesture() },
            onCurveChanged = { curve, inGesture -> controller.editTiming(edited) { controller.updateTrackCurve(it, curve, useActiveGesture = inGesture) } },
            onPresetPicked = { controller.playPickedCurve(ref) },
        )
    }

    if (ref is DocumentTimelineTrackRef.SlideBuildTrack) {
        BuildAxesInspectorSection(controller = controller, ref = ref)
        BuildTintInspectorSection(controller = controller, ref = ref)
        BuildColorListInspectorSection(controller = controller, ref = ref)
        BuildFontCycleInspectorSection(controller = controller, ref = ref)
        BuildRepeatInspectorSection(controller = controller, ref = ref)
        BuildPathInspectorSection(controller = controller, ref = ref)
    }

    if (facts.showsFragments) {
        IntraTextFragmentStaggerEditor(controller = controller, trackRef = ref, showMorphPhases = showMorphPhases)
    }
}

/**
 * `12 words · 45ms cascade` summary for a text track's fragments (bars live in timeline sub-rows). With
 * [startTogether] the order gives all pieces one start, whatever the stagger is.
 */
internal fun fragmentSummaryLabel(count: Int, by: MorphBy?, stagger: Stagger?, startTogether: Boolean = false): String {
    val unit = when (by) {
        MorphBy.Character -> if (count == 1) "character" else "characters"
        MorphBy.Line -> if (count == 1) "line" else "lines"
        MorphBy.Paragraph -> if (count == 1) "paragraph" else "paragraphs"
        MorphBy.Word, null -> if (count == 1) "word" else "words"
    }
    val ms = if (startTogether) 0 else stagger?.ms ?: 0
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
    val typing = LocalPendingTextEdits.current
    InspectorRow("Repeat", labelStyle = studioLabelStyle()) {
        // The options take the room the count field leaves, so the field keeps its slot at any width.
        // When the segments do not fit that room whole, they become a dropdown instead of clipping.
        InspectorChoiceControl(
            options = LoopRepeatMode.entries,
            selected = mode,
            label = { it.label },
            onSelect = { option ->
                typing?.flushAll() // The click takes no focus. A typed count saved later would replace this choice.
                val next = when (option) {
                    LoopRepeatMode.Once -> 1
                    LoopRepeatMode.Count -> lastCount
                    LoopRepeatMode.Forever -> null
                }
                controller.setLoopIterations(ref.loopId, next)
            },
            modifier = Modifier.weight(1f).testTag("ciacola-loop-repeat-${ref.loopId}"),
            tag = { "ciacola-loop-repeat-${it.name.lowercase()}-${ref.loopId}" },
            textStyle = studioLabelStyle(),
            segmentedButtonStyle = rememberCompactSegmentedStyle(),
        )
        InspectorNumberField(
            label = "",
            accessibleName = "Repeat count",
            value = if (mode == LoopRepeatMode.Count) iterations!! else lastCount,
            step = 1,
            range = 2..99,
            suffix = "×",
            tag = "loop-repeat-count",
            editTarget = ref.loopId,
            enabled = mode == LoopRepeatMode.Count,
            onValueChange = { v, inGesture ->
                lastCount = v // Here too: a click on Once or Forever can replace this count before it is composed.
                controller.setLoopIterations(ref.loopId, v, useActiveGesture = inGesture)
            },
            onBeginGesture = { controller.beginGesture("Adjust loop repeat ${ref.label}") },
            onCommitGesture = { controller.commitActiveGesture() },
            modifier = Modifier.width(MIN_FIELD_WIDTH),
            textInputModifier = Modifier.studioTextInputFocus(),
        )
    }
}
