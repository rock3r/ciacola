package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DataDelivery
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.rememberNumberScrubLink
import dev.sebastiano.ciacola.ui.numberScrubLabel
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.EffectTier
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SPLIT_DIRECTION_OPTIONS
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.ThemeColorTokens
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.carriesUnmatchedObjects
import dev.sebastiano.ciacola.document.WipeShape
import dev.sebastiano.ciacola.document.resolveTransitionDirection
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorInset
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

internal fun staggerOrderLabel(order: StaggerOrder): String = when (order) {
    StaggerOrder.Document -> "Layer order (as listed on slide)"
    StaggerOrder.TopToBottom -> "Top to bottom"
    StaggerOrder.LeftToRight -> "Left to right"
    StaggerOrder.ReadingOrder -> "Reading order (row by row, left to right)"
}

internal fun staggerOrderChipLabel(order: StaggerOrder): String = when (order) {
    StaggerOrder.Document -> "Layer"
    StaggerOrder.TopToBottom -> "From Top"
    StaggerOrder.LeftToRight -> "From Left"
    StaggerOrder.ReadingOrder -> "Reading"
}

/** Human curve preset name (`Standard`, `Ease in-out`, `Spring`, `Custom`), never a serialized tuple. */
internal fun curveShortLabel(curve: Curve?): String = TimelineDisplayNames.curveName(curve)

private fun findNode(doc: DeckDocument, slideIds: List<String>, nodeId: String): NodeSpec? {
    fun search(nodes: List<NodeSpec>): NodeSpec? {
        for (n in nodes) {
            if (n.id == nodeId) return n
            search(n.children)?.let { return it }
        }
        return null
    }
    for (id in slideIds) {
        val slide = doc.slides.firstOrNull { it.id == id } ?: continue
        search(slide.nodes)?.let { return it }
    }
    return null
}

/**
 * `Animate` inspector for a selected beat (`beats[b]`) or slide transition (`slide.transition`):
 * flat collapsible sections for stagger, phases and the participating elements table.
 */
@Composable
fun DocumentMotionStaggerInspector(
    controller: DocumentTimelineController,
    selection: DocumentTimelineSelection,
    modifier: Modifier = Modifier,
) {
    val doc = controller.store.document
    val focusRingColor = rememberAccessibleFocusRingColor()

    when (selection) {
        is DocumentTimelineSelection.BeatHeader -> {
            val sceneIdx = doc.slides.filter { !it.skipped }.indexOfFirst { it.id == selection.slideId }
            val slide = doc.slides.firstOrNull { it.id == selection.slideId } ?: return
            val beatSpec = slide.beats.getOrNull(selection.beatIndex) ?: return
            val headerInfo = controller.snapshot.beatHeader(selection.slideId, selection.beatIndex)
            val stagger = beatSpec.stagger ?: Stagger()
            val resolvedPhases = controller.resolvedBeatPhases(selection.slideId, selection.beatIndex)
            val edited = controller.editedTimings.of(selection)

            Column(
                modifier = modifier.fillMaxWidth().testTag("ciacola-motion-stagger-inspector"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AnimateInspectorHeader(
                    title = "${TimelineDisplayNames.beatLabel(selection.beatIndex)} · ${TimelineDisplayNames.slideTitle(slide, sceneIdx, controller.specimens)}",
                    caption = "Slide ${sceneIdx + 1} · ${slide.beats.size} ${if (slide.beats.size == 1) "Build Step" else "Build Steps"}",
                    tag = "ciacola-animate-beat-header",
                )
                val participating = headerInfo?.participatingNodeIds.orEmpty()
                // A build step nothing takes part in has no stagger or phases to set (#173).
                if (participating.isEmpty() && stagger.manual.isEmpty()) {
                    InspectorInset {
                        InspectorEmptyState(
                            message = "This Build Step has no animations yet. Pick an element to animate on it.",
                            testTag = "ciacola-animate-beat-empty",
                            action = { AnimateElementOnStepPicker(controller, slide) },
                        )
                    }
                    return@Column
                }
                InspectorSection(title = "Stagger", testTag = "ciacola-animate-section-beat-stagger") {
                    StaggerControlsSection(
                        stagger = stagger,
                        focusRingColor = focusRingColor,
                        tagPrefix = "beat",
                        onBeginGesture = { controller.beginGesture("Adjust Build Step stagger") },
                        onCommitGesture = { controller.commitActiveGesture() },
                        onStaggerMsChanged = { ms, inGesture ->
                            controller.editTiming(edited) { controller.updateBeatStagger(it.slideId, it.beatIndex, ms = ms, useActiveGesture = inGesture) }
                        },
                        editTarget = edited,
                        onOrderSelected = { order -> controller.updateBeatStagger(selection.slideId, selection.beatIndex, order = order) },
                        onReverseChanged = { rev -> controller.updateBeatStagger(selection.slideId, selection.beatIndex, reverse = rev) },
                    )
                }
                InspectorSection(title = "Phases", testTag = "ciacola-animate-section-beat-phases") {
                    InteractivePhaseBarsEditor(
                        resolvedPhases = resolvedPhases,
                        tagPrefix = "beat",
                        onBeginGesture = { phase -> controller.beginGesture("Adjust Build Step ${phase.name.lowercase()} phase") },
                        onCommitGesture = { controller.commitActiveGesture() },
                        onCancelGesture = { controller.cancelActiveGesture() },
                        onPhaseUpdated = { phase, delayMs, durationMs, curve, inGesture ->
                            controller.editTiming(edited) { now ->
                                controller.updateBeatPhaseTiming(
                                    slideId = now.slideId,
                                    beatIndex = now.beatIndex,
                                    phase = phase,
                                    delayMs = delayMs,
                                    durationMs = durationMs,
                                    curve = curve,
                                    useActiveGesture = inGesture,
                                )
                            }
                        },
                    )
                }
                if (participating.isNotEmpty() || stagger.manual.isNotEmpty()) {
                    ParticipatingNodeManualDelaysSection(
                        nodeIds = (participating + stagger.manual.keys).distinct(),
                        manualMap = stagger.manual,
                        displayName = { id -> TimelineDisplayNames.nodeName(findNode(doc, listOf(selection.slideId), id), id, controller.specimens) },
                        plannedDelayForNode = { nodeId -> controller.plannedNodeDelayMs(selection.slideId, selection.beatIndex, nodeId) },
                        onSetManual = { nodeId, ms -> controller.editTiming(edited) { controller.setBeatNodeManualDelay(it.slideId, it.beatIndex, nodeId, ms) } },
                        onResetManual = { nodeId -> controller.resetBeatNodeManualDelay(selection.slideId, selection.beatIndex, nodeId) },
                        hasFixedStart = { nodeId ->
                            DocumentTimelineMutationSupport.waitsForAnotherNode(controller.snapshot, selection.slideId, selection.beatIndex, nodeId)
                        },
                    )
                }
            }
        }

        is DocumentTimelineSelection.TransitionHeader -> {
            val headerInfo = controller.snapshot.transitionHeader(selection.fromSlideId, selection.toSlideId)
            // What plays: the plan resolves the theme's timing and each type's own default curve.
            val trTrackRef = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
                .firstOrNull { it.fromSlideId == selection.fromSlideId && it.toSlideId == selection.toSlideId }
            val transition = controller.effectiveTransitionSpec(selection.fromSlideId)
            val stagger = transition.stagger ?: Stagger()
            val resolvedPhases = controller.resolvedTransitionPhases(selection.fromSlideId)
            val activeSlides = doc.slides.filter { !it.skipped }
            val fromIdx = activeSlides.indexOfFirst { it.id == selection.fromSlideId }.coerceAtLeast(0)
            val toIdx = activeSlides.indexOfFirst { it.id == selection.toSlideId }.coerceAtLeast(0)
            val fromTitle = TimelineDisplayNames.slideTitle(activeSlides.getOrNull(fromIdx), fromIdx, controller.specimens)
            val toTitle = TimelineDisplayNames.slideTitle(activeSlides.getOrNull(toIdx), toIdx, controller.specimens)
            val directionOptions = when (transition.type) {
                TransitionType.Push,
                TransitionType.Slide,
                TransitionType.Reveal,
                TransitionType.Flip,
                TransitionType.Cube,
                -> SIDE_DIRECTION_OPTIONS
                TransitionType.Wipe -> when (transition.shape ?: WipeShape.Edge) {
                    WipeShape.Edge, WipeShape.Bars -> SIDE_DIRECTION_OPTIONS
                    // These grow from the centre, so a direction changes nothing.
                    WipeShape.Circle, WipeShape.Diamond, WipeShape.Plus -> emptyList()
                }
                TransitionType.Iris, TransitionType.Scale, TransitionType.Zoom -> listOf("in" to "In", "out" to "Out")
                TransitionType.Split -> SPLIT_DIRECTION_OPTIONS
                else -> emptyList()
            }

            Column(
                modifier = modifier.fillMaxWidth().testTag("ciacola-motion-stagger-inspector"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AnimateInspectorHeader(
                    title = "Slide ${fromIdx + 1} → Slide ${toIdx + 1} Transition",
                    caption = "$fromTitle → $toTitle · ${TimelineDisplayNames.transitionTypeName(transition.type)}",
                    tag = "ciacola-animate-transition-header",
                )
                InspectorSection(title = "Transition", testTag = "ciacola-animate-section-transition-type") {
                    // One grid for the pane: a fixed label column and controls that end on one edge (#172).
                    InspectorRow("Type", labelStyle = studioLabelStyle()) {
                        // One picker with previews; hovering a type plays it on the real slides on stage.
                        TransitionTypePickerField(
                            controller = controller,
                            fromSlideId = selection.fromSlideId,
                            toSlideId = selection.toSlideId,
                            transition = transition,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (directionOptions.isNotEmpty()) {
                        val (currentDir, currentDirLabel) = resolveTransitionDirection(transition.type, transition.direction)
                            ?: directionOptions.first()
                        InspectorRow("Direction", labelStyle = studioLabelStyle()) {
                            InspectorMenuComboBox(
                                labelContent = { Text(currentDirLabel, style = studioLabelStyle()) },
                                enabled = LocalInspectorEnabled.current,
                                modifier = Modifier
                                    .weight(1f)
                                    .studioActivatableControl()
                                    .testTag("ciacola-transition-direction-dropdown"),
                                content = {
                                    for ((value, label) in directionOptions) {
                                        selectableItem(
                                            selected = currentDir == value,
                                            onClick = { controller.updateTransitionDirection(selection.fromSlideId, value) },
                                        ) { Text(label, style = studioLabelStyle()) }
                                    }
                                },
                            )
                        }
                    }
                    if (transition.type == TransitionType.Wipe) {
                        WipeShapeControls(controller, selection.fromSlideId, transition)
                    }
                    if (transition.type == TransitionType.Zoom) {
                        ZoomTransitionControls(controller, selection.fromSlideId, selection.toSlideId, transition)
                    }
                    if (transition.type == TransitionType.FadeThroughColor) {
                        TransitionColorRow(controller, selection.fromSlideId, transition.color)
                    }
                    if (transition.type != TransitionType.None && transition.type != TransitionType.MagicMove) {
                        // A spring takes as long as it needs to settle, whatever the stored duration says.
                        val spring = (transition.curve ?: trTrackRef?.trackPlan?.curve) as? Curve.Spring
                        val effectiveDurationMs = spring?.let { effectiveTimingDurationMs(Timing(curve = it)) }
                            ?: transition.durationMs ?: trTrackRef?.trackPlan?.durationMs?.takeIf { it > 0 } ?: 500
                        val durationScrub = rememberNumberScrubLink()
                        InspectorRow("Duration", labelStyle = studioLabelStyle(), labelModifier = Modifier.numberScrubLabel(durationScrub)) {
                            InspectorNumberField(
                                label = "",
                                accessibleName = "Duration",
                                scrubLink = durationScrub,
                                value = effectiveDurationMs,
                                step = 50,
                                range = 50..MAX_TRANSITION_FIELD_MS,
                                tag = "transition-duration",
                                enabled = spring == null,
                                onValueChange = { v, inGesture ->
                                    controller.updateTransitionDuration(selection.fromSlideId, v, useActiveGesture = inGesture)
                                },
                                onBeginGesture = { controller.beginGesture("Adjust transition duration") },
                                onCommitGesture = { controller.commitActiveGesture() },
                                suffix = "ms",
                                modifier = Modifier.weight(1f),
                                textInputModifier = Modifier.studioTextInputFocus(),
                            )
                        }
                    }
                }

                if (transition.type != TransitionType.MagicMove) {
                    if (transition.type != TransitionType.None) {
                        if (trTrackRef != null) {
                            InspectorSection(title = "Curve", testTag = "ciacola-animate-section-transition-curve") {
                                DocumentTimelineCurveEditor(
                                    targetKey = "transition:${selection.fromSlideId}",
                                    curve = transition.curve ?: trTrackRef.trackPlan.curve,
                                    onBeginGesture = { controller.beginGesture("Adjust transition curve") },
                                    onBeginNudge = { burst -> controller.beginGesture("Adjust transition curve", mergeKey = burst) },
                                    onCommitGesture = { controller.commitActiveGesture() },
                                    onCancelGesture = { controller.cancelActiveGesture() },
                                    onCurveChanged = { nextCurve, inGesture ->
                                        controller.updateTrackCurve(trTrackRef, nextCurve, useActiveGesture = inGesture)
                                    },
                                    onPresetPicked = { controller.playPickedCurve(trTrackRef) },
                                )
                            }
                        }
                    }
                } else {
                    InspectorSection(title = "Unmatched objects", testTag = "ciacola-animate-section-transition-unmatched") {
                        CheckboxRow(
                            enabled = LocalInspectorEnabled.current,
                            text = "Fade unmatched objects",
                            checked = transition.fadeUnmatched,
                            onCheckedChange = { on -> if (!controller.store.isReadOnly) controller.updateTransitionFadeUnmatched(selection.fromSlideId, on) },
                            textStyle = studioLabelStyle(),
                            modifier = Modifier.testTag("ciacola-transition-fade-unmatched"),
                        )
                        if (transition.fadeUnmatched) {
                            UnmatchedEffectRow("Exit with", transition.unmatchedExit, "ciacola-transition-unmatched-exit") { id ->
                                controller.updateTransitionUnmatchedEffects(selection.fromSlideId, exit = id, enter = transition.unmatchedEnter)
                            }
                            UnmatchedEffectRow("Enter with", transition.unmatchedEnter, "ciacola-transition-unmatched-enter") { id ->
                                controller.updateTransitionUnmatchedEffects(selection.fromSlideId, exit = transition.unmatchedExit, enter = id)
                            }
                        }
                        Text(
                            text = if (transition.fadeUnmatched) {
                                "Objects without a partner fade (or play the chosen effects) while the matched ones travel."
                            } else {
                                "Objects without a partner disappear as the move starts and appear once it ends."
                            },
                            style = studioCaptionStyle(),
                            color = JewelTheme.globalColors.text.normal.copy(alpha = 0.8f),
                        )
                    }
                    InspectorSection(title = "Stagger", testTag = "ciacola-animate-section-transition-stagger") {
                        StaggerControlsSection(
                            stagger = stagger,
                            focusRingColor = focusRingColor,
                            tagPrefix = "transition",
                            onBeginGesture = { controller.beginGesture("Adjust transition stagger") },
                            onCommitGesture = { controller.commitActiveGesture() },
                            onStaggerMsChanged = { ms, inGesture ->
                                controller.updateTransitionStagger(selection.fromSlideId, ms = ms, useActiveGesture = inGesture)
                            },
                            onOrderSelected = { order -> controller.updateTransitionStagger(selection.fromSlideId, order = order) },
                            onReverseChanged = { rev -> controller.updateTransitionStagger(selection.fromSlideId, reverse = rev) },
                        )
                    }
                    InspectorSection(title = "Phases", testTag = "ciacola-animate-section-transition-phases") {
                        InteractivePhaseBarsEditor(
                            resolvedPhases = resolvedPhases,
                            tagPrefix = "transition",
                            onBeginGesture = { phase -> controller.beginGesture("Adjust transition ${phase.name.lowercase()} phase") },
                            onCommitGesture = { controller.commitActiveGesture() },
                            onCancelGesture = { controller.cancelActiveGesture() },
                            onPhaseUpdated = { phase, delayMs, durationMs, curve, inGesture ->
                                controller.updateTransitionPhaseTiming(
                                    fromSlideId = selection.fromSlideId,
                                    phase = phase,
                                    delayMs = delayMs,
                                    durationMs = durationMs,
                                    curve = curve,
                                    useActiveGesture = inGesture,
                                )
                            },
                            onCurvePresetPicked = {
                                controller.playPickedTransitionCurve(selection.fromSlideId, selection.toSlideId)
                            },
                        )
                    }
                    val participating = headerInfo?.participatingNodeIds.orEmpty()
                    if (participating.isNotEmpty() || stagger.manual.isNotEmpty()) {
                        val slideIds = listOf(selection.toSlideId, selection.fromSlideId)
                        ParticipatingNodeManualDelaysSection(
                            nodeIds = (participating + stagger.manual.keys).distinct(),
                            manualMap = stagger.manual,
                            displayName = { id -> TimelineDisplayNames.nodeName(findNode(doc, slideIds, id), id, controller.specimens) },
                            plannedDelayForNode = { nodeId ->
                                controller.plannedTransitionNodeDelayMs(selection.fromSlideId, selection.toSlideId, nodeId)
                            },
                            onSetManual = { nodeId, ms -> controller.setTransitionNodeManualDelay(selection.fromSlideId, nodeId, ms) },
                            onResetManual = { nodeId -> controller.resetTransitionNodeManualDelay(selection.fromSlideId, nodeId) },
                            hasFixedStart = { nodeId ->
                                val bars = controller.snapshot.transitionBars(selection.fromSlideId, selection.toSlideId, nodeId)
                                bars.isNotEmpty() && bars.none { it.takesOwnStart(doc, controller.activeThemeName) }
                            },
                        )
                    }
                }
            }
        }

        else -> Unit
    }
}

/**
 * Stagger rule: scrubbable `Stagger` ms field, order chips (with [showOrder]) and reverse toggle. The chips
 * are [orders]. One with an [orderProblem] is faded and cannot be picked, and says why in its tooltip.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StaggerControlsSection(
    stagger: Stagger,
    focusRingColor: Color,
    tagPrefix: String,
    onBeginGesture: () -> Unit,
    onCommitGesture: () -> Unit,
    onStaggerMsChanged: (ms: Int, inGesture: Boolean) -> Unit,
    onOrderSelected: (StaggerOrder) -> Unit,
    onReverseChanged: (Boolean) -> Unit,
    editTarget: Any? = null,
    showOrder: Boolean = true,
    orders: List<StaggerOrder> = StaggerOrder.entries,
    orderProblem: (StaggerOrder) -> String? = { null },
) {
    fun describe(order: StaggerOrder): String =
        orderProblem(order)?.let { "${staggerOrderLabel(order)}. $it" } ?: staggerOrderLabel(order)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("ciacola-$tagPrefix-stagger-controls")) {
        InspectorNumberField(
            label = "Stagger",
            value = stagger.ms,
            editTarget = editTarget,
            step = 5,
            range = 0..1_000,
            tag = "$tagPrefix-stagger",
            onValueChange = onStaggerMsChanged,
            onBeginGesture = onBeginGesture,
            onCommitGesture = onCommitGesture,
            suffix = "ms",
            modifier = Modifier.fillMaxWidth(),
            textInputModifier = Modifier.studioTextInputFocus(),
        )
        if (showOrder) {
            Text(
                "Order",
                style = studioLabelStyle(),
                color = JewelTheme.globalColors.text.normal,
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset),
            )
            // A Jewel segmented control (#152): one Tab stop, the arrows pick the order.
            InspectorChoiceControl(
                options = orders,
                selected = stagger.order,
                label = ::staggerOrderChipLabel,
                onSelect = onOrderSelected,
                modifier = Modifier.fillMaxWidth(),
                controlTag = "ciacola-$tagPrefix-order",
                description = { describe(it) },
                tag = { "ciacola-$tagPrefix-order-${it.name}" },
                isAvailable = { orderProblem(it) == null },
                tooltip = { describe(it) },
                textStyle = studioLabelStyle(),
                segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
                tagSegmentsForWindowTests = true,
            )
        }
        CheckboxRow(
            enabled = LocalInspectorEnabled.current,
            text = "Reverse order",
            checked = stagger.reverse,
            onCheckedChange = onReverseChanged,
            textStyle = studioLabelStyle(),
            modifier = Modifier.testTag("ciacola-$tagPrefix-stagger-reverse"),
        )
    }
}

/** Whether a participant's start time follows the stagger rule or a value the author typed. */
internal enum class ParticipantDelayMode(val label: String) {
    Auto("Auto"),
    Manual("Manual"),
}

/**
 * Compact `Element | Timing | Start` table. Every row has the same `Auto | Manual` segmented choice:
 * `Auto` follows the stagger rule, `Manual` keeps the typed start. Typing a start also makes the row manual.
 * A row whose own start would not play ([hasFixedStart]) is disabled and shows where the element starts: the
 * element waits for another one, its unmatched container carries it, or the transition cuts it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ParticipatingNodeManualDelaysSection(
    nodeIds: List<String>,
    manualMap: Map<String, Int>,
    displayName: (String) -> String,
    plannedDelayForNode: (String) -> Int,
    onSetManual: (nodeId: String, delayMs: Int) -> Unit,
    onResetManual: (nodeId: String) -> Unit,
    hasFixedStart: (nodeId: String) -> Boolean,
) {
    val colors = JewelTheme.globalColors
    val segmentedStyle = rememberInspectorRowSegmentedStyle()
    val typing = LocalPendingTextEdits.current
    InspectorSection(title = "Elements · ${nodeIds.size}", testTag = "ciacola-animate-section-participants") {
        Row(
            modifier = Modifier.fillMaxWidth().testTag("ciacola-stagger-delay-header"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val headerColor = colors.text.normal.copy(alpha = 0.78f)
            Text("Element", style = studioCaptionStyle(), color = headerColor, modifier = Modifier.weight(1f))
            Text("Timing", style = studioCaptionStyle(), color = headerColor, modifier = Modifier.width(DelayModeColumnWidth))
            // Right-aligned, like the start values under it.
            Text(
                "Start",
                style = studioCaptionStyle(),
                color = headerColor,
                textAlign = TextAlign.End,
                modifier = Modifier.width(DelayStartColumnWidth),
            )
        }
        for (nodeId in nodeIds) {
            // A reload can add or remove a row before this one: the typed start and the keyboard stay with the element.
            key(nodeId) {
                val fixed = hasFixedStart(nodeId)
                val manualMs = manualMap[nodeId].takeUnless { fixed }
                val plannedMs = plannedDelayForNode(nodeId)
                val effectiveMs = manualMs ?: plannedMs
                val mode = if (manualMs != null) ParticipantDelayMode.Manual else ParticipantDelayMode.Auto
                Row(
                    modifier = Modifier.fillMaxWidth().height(STUDIO_CONTROL_HEIGHT).testTag("ciacola-stagger-node-row-$nodeId"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Tooltip(tooltip = { Text(displayName(nodeId)) }, modifier = Modifier.weight(1f)) {
                        Text(displayName(nodeId), style = studioLabelStyle(), color = colors.text.normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    InspectorChoiceControl(
                        options = ParticipantDelayMode.entries,
                        selected = mode,
                        label = { it.label },
                        description = { "${it.label} start, ${displayName(nodeId)}" },
                        onSelect = { chosen ->
                            when (chosen) {
                                ParticipantDelayMode.Auto -> {
                                    // The click takes no focus. A typed start saved later would make the row manual again.
                                    typing?.flushAll()
                                    onResetManual(nodeId)
                                }
                                // Pins the start where the rule puts it now; the field edits it from there.
                                ParticipantDelayMode.Manual -> onSetManual(nodeId, plannedMs)
                            }
                        },
                        enabled = LocalInspectorEnabled.current && !fixed,
                        controlTag = "ciacola-stagger-delay-mode-$nodeId",
                        tag = { "ciacola-stagger-delay-mode-$nodeId-${it.name.lowercase()}" },
                        textStyle = studioLabelStyle(),
                        segmentedButtonStyle = segmentedStyle,
                        modifier = Modifier.width(DelayModeColumnWidth),
                    )
                    InspectorNumberField(
                        label = "",
                        accessibleName = "Start, ${displayName(nodeId)}",
                        value = effectiveMs,
                        tag = "node-$nodeId",
                        enabled = !fixed,
                        onValueChange = { v, _ -> onSetManual(nodeId, v) },
                        suffix = "ms",
                        modifier = Modifier.width(DelayStartColumnWidth),
                        textInputModifier = Modifier.studioTextInputFocus(),
                    )
                }
            }
        }
    }
}

private val DelayModeColumnWidth = 112.dp
private val DelayStartColumnWidth = 80.dp

/**
 * Text fragment stagger for a text morph / delivery track. Per-fragment bars live in the timeline
 * sub-rows, so this shows the rule (stagger, order, phases) and a count — never a duplicate list.
 * A build delivered in pieces (by paragraph, word, character…) edits its own `stagger` here, in the
 * same controls a text morph uses; a manual bar drag keeps its per-piece offset.
 */
@Composable
fun IntraTextFragmentStaggerEditor(
    controller: DocumentTimelineController,
    trackRef: DocumentTimelineTrackRef,
    modifier: Modifier = Modifier,
    showMorphPhases: Boolean = true,
) {
    val focusRingColor = rememberAccessibleFocusRingColor()
    val slots = controller.fragmentSlotsFor(trackRef)
    val manualMap = controller.currentFragmentManualDelays(trackRef)
    val morphSpec = controller.currentTextMorphSpec(trackRef)
    val deliveryBuild = if (morphSpec == null) controller.pieceDeliveryBuild(trackRef) else null
    // Containers, charts and tables have pieces too, but no bars of their own in the timeline.
    val hasBars = controller.isExpandableTextTrack(trackRef)
    // Keyboard on whole text has pieces too, but no stagger controls.
    val playedBuild = if (morphSpec == null) controller.buildWithPieces(trackRef) else null
    val stagger = if (playedBuild != null) pieceStaggerOf(playedBuild) else morphSpec?.stagger
    val fromTopTogether = remember(controller.store.document, controller.activeThemeName, trackRef.trackId) {
        controller.fromTopStartsTogether(trackRef)
    }
    val startTogether = fromTopTogether && stagger?.order == StaggerOrder.TopToBottom
    val summary = if (playedBuild != null) {
        deliverySummaryLabel(playedBuild, trackRef.barPlan?.pieces, slots, startTogether)
    } else {
        fragmentSummaryLabel(slots.size, morphSpec?.by, stagger, startTogether)
    }
    val edited = controller.editedTimings.of(trackRef)
    val textOrders = textStaggerOrders(stagger?.order ?: StaggerOrder.Document)
    val textOrderProblem = { order: StaggerOrder -> textStaggerOrderProblem(order, fromTopTogether) }

    Column(modifier = modifier.fillMaxWidth().testTag("ciacola-intra-text-stagger-editor")) {
        InspectorSection(title = if (hasBars || morphSpec != null) "Text fragments" else "Pieces", testTag = "ciacola-animate-section-text-fragments") {
            Text(
                text = summary,
                style = studioLabelStyle(),
                color = JewelTheme.globalColors.text.normal,
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-fragment-summary"),
            )
            if (morphSpec != null) {
                StaggerControlsSection(
                    stagger = stagger ?: Stagger(),
                    focusRingColor = focusRingColor,
                    tagPrefix = "text-morph",
                    orders = textOrders,
                    orderProblem = textOrderProblem,
                    editTarget = edited,
                    onBeginGesture = { controller.beginGesture("Adjust text fragment stagger") },
                    onCommitGesture = { controller.commitActiveGesture() },
                    onStaggerMsChanged = { ms, inGesture -> controller.editTiming(edited) { controller.updateTextMorphStagger(it, ms = ms, useActiveGesture = inGesture) } },
                    onOrderSelected = { order -> controller.updateTextMorphStagger(trackRef, order = order) },
                    onReverseChanged = { rev -> controller.updateTextMorphStagger(trackRef, reverse = rev) },
                )
            } else if (deliveryBuild != null) {
                // The same edit as a morph's: the controller writes the build's own `stagger`, keeping
                // its manual per-piece offsets, as one undo step (one per scrub gesture).
                // Only a text limits the orders: the children of a container have a place on the stage.
                val isText = splitsText(BuildEffectEdits.byOf(deliveryBuild))
                StaggerControlsSection(
                    stagger = stagger ?: Stagger(),
                    focusRingColor = focusRingColor,
                    tagPrefix = "delivery",
                    // Chart and table pieces always come in the order of their data.
                    showOrder = !DataDelivery.isDataUnit(BuildEffectEdits.byOf(deliveryBuild)),
                    orders = if (isText) textOrders else StaggerOrder.entries,
                    orderProblem = { order -> if (isText) textOrderProblem(order) else null },
                    editTarget = edited,
                    onBeginGesture = { controller.beginGesture("Adjust piece stagger") },
                    onCommitGesture = { controller.commitActiveGesture() },
                    onStaggerMsChanged = { ms, inGesture -> controller.editTiming(edited) { controller.updateTextMorphStagger(it, ms = ms, useActiveGesture = inGesture) } },
                    onOrderSelected = { order -> controller.updateTextMorphStagger(trackRef, order = order) },
                    onReverseChanged = { rev -> controller.updateTextMorphStagger(trackRef, reverse = rev) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasBars) {
                    val expanded = controller.expandedTextTrackId == trackRef.trackId
                    CompactTextButton(
                        label = if (expanded) "Hide Fragment Bars" else "Show Fragment Bars",
                        onClick = { controller.toggleExpandTextTrack(trackRef.trackId) },
                        editsDeck = false,
                        tag = "ciacola-fragment-toggle-subrows",
                    )
                }
                if (manualMap.isNotEmpty()) {
                    CompactTextButton(
                        label = "Reset ${manualMap.size} Manual",
                        onClick = { controller.resetAllFragmentManualDelays(trackRef) },
                        tag = "ciacola-fragment-reset-all",
                    )
                }
            }
        }
        // In an element's Animate pane, the phases live in its Morph section instead (#596).
        if (morphSpec != null && showMorphPhases) {
            InspectorSection(title = "Morph phases", testTag = "ciacola-animate-section-text-morph-phases") {
                TextMorphPhasesEditor(controller, trackRef)
            }
        }
    }
}

/** Magic Move `fadeUnmatched`: fade unmatched objects (the default) or cut them. */
internal fun DocumentTimelineController.updateTransitionFadeUnmatched(fromSlideId: String, fade: Boolean): Boolean =
    applyDocumentMutation(if (fade) "Fade unmatched objects" else "Cut unmatched objects", useActiveGesture = false) { doc ->
        DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr -> tr.copy(fadeUnmatched = fade) }
    }

private val SIDE_DIRECTION_OPTIONS = listOf("left" to "Left", "right" to "Right", "up" to "Up", "down" to "Down")

/** `wipe` mask shape dropdown, plus the bar count for `bars`. */
@Composable
private fun WipeShapeControls(
    controller: DocumentTimelineController,
    fromSlideId: String,
    transition: TransitionSpec,
) {
    val shape = transition.shape ?: WipeShape.Edge
    InspectorRow("Shape", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { Text(TimelineDisplayNames.humanizeId(shape.name), style = studioLabelStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).studioActivatableControl().testTag("ciacola-transition-wipe-shape"),
            content = {
                for (option in WipeShape.entries) {
                    selectableItem(
                        selected = shape == option,
                        onClick = { controller.updateTransitionWipeShape(fromSlideId, option, transition.count) },
                    ) { Text(TimelineDisplayNames.humanizeId(option.name), style = studioLabelStyle()) }
                }
            },
        )
    }
    if (shape == WipeShape.Bars) {
        val barsScrub = rememberNumberScrubLink()
        InspectorRow("Bars", labelStyle = studioLabelStyle(), labelModifier = Modifier.numberScrubLabel(barsScrub)) {
            InspectorNumberField(
                label = "",
                accessibleName = "Bars",
                scrubLink = barsScrub,
                value = (transition.count ?: 8).coerceIn(2, 40),
                onValueChange = { v, g -> controller.updateTransitionWipeShape(fromSlideId, WipeShape.Bars, v, useActiveGesture = g) },
                tag = "transition-wipe-bars",
                step = 1,
                range = 2..40,
                suffix = "",
                onBeginGesture = { controller.beginGesture("Adjust wipe bars") },
                onCommitGesture = { controller.commitActiveGesture() },
                modifier = Modifier.weight(1f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
    }
}

/** Sets the `wipe` mask [shape] (`edge` clears it) and, for `bars`, the bar [count]. */
internal fun DocumentTimelineController.updateTransitionWipeShape(
    fromSlideId: String,
    shape: WipeShape,
    count: Int?,
    useActiveGesture: Boolean = false,
): Boolean = applyDocumentMutation("Change wipe shape", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        tr.copy(
            shape = shape.takeUnless { it == WipeShape.Edge },
            count = if (shape == WipeShape.Bars) count else null,
        )
    }
}

/** Build effects an unmatched Magic Move object can leave or arrive with (no emphasis-only ones). */
internal val UNMATCHED_EFFECT_IDS: List<String> by lazy {
    BuildEffectRegistry.Standard.all.filter { it.carriesUnmatchedObjects }.map { it.id }.sorted()
}

/** Dropdown picking an unmatched object's build effect; `Fade` clears it. */
@Composable
private fun UnmatchedEffectRow(label: String, current: String?, tag: String, onPick: (String?) -> Unit) {
    InspectorRow(label, labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = { Text(current?.let(TimelineDisplayNames::humanizeId) ?: "Fade", style = studioLabelStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).studioActivatableControl().testTag(tag),
            content = {
                selectableItem(selected = current == null, onClick = { onPick(null) }) { Text("Fade", style = studioLabelStyle()) }
                for (id in UNMATCHED_EFFECT_IDS) {
                    selectableItem(selected = current == id, onClick = { onPick(id) }) {
                        Text(TimelineDisplayNames.humanizeId(id), style = studioLabelStyle())
                    }
                }
            },
        )
    }
}

/** Magic Move unmatched object effects (`null` fades). */
internal fun DocumentTimelineController.updateTransitionUnmatchedEffects(fromSlideId: String, exit: String?, enter: String?): Boolean =
    applyDocumentMutation("Change unmatched object effects", useActiveGesture = false) { doc ->
        DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
            tr.copy(unmatchedExit = exit, unmatchedEnter = enter)
        }
    }

/** The colour a `fadeThroughColor` transition fades through: a theme colour or black (#172). */
internal val TRANSITION_COLOR_CHOICES: List<Pair<String?, String>> = listOf(
    null to "Black",
    "#FFFFFF" to "White",
    "background" to "Background",
    "foreground" to "Foreground",
    "accent" to "Accent",
)

/**
 * The colour that [value] plays when the slide [fromSlideId] leaves: a literal, or a token read with
 * that slide's palette and the active theme. No value and an unknown one are black, as on the stage.
 */
@Composable
private fun rememberTransitionColorSwatch(controller: DocumentTimelineController, fromSlideId: String, value: String?): Color {
    val doc = controller.store.document
    val themeName = controller.activeThemeName
    return remember(doc, themeName, fromSlideId, value) {
        value?.let { ThemeColorTokens.swatch(doc, themeName, fromSlideId, it) } ?: Color.Black
    }
}

@Composable
private fun ColorSwatch(color: Color) {
    Box(
        Modifier
            .size(12.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(color)
            .border(1.dp, JewelTheme.globalColors.borders.normal, RoundedCornerShape(3.dp)),
    )
}

/** The Colour row of a `fadeThroughColor` transition. */
@Composable
private fun TransitionColorRow(controller: DocumentTimelineController, fromSlideId: String, current: String?) {
    val label = TRANSITION_COLOR_CHOICES.firstOrNull { it.first == current }?.second ?: current.orEmpty()
    val swatch = rememberTransitionColorSwatch(controller, fromSlideId, current)
    InspectorRow("Color", labelStyle = studioLabelStyle()) {
        InspectorMenuComboBox(
            labelContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ColorSwatch(swatch)
                Text(label, style = studioLabelStyle())
            }
            },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).studioActivatableControl().testTag("ciacola-transition-color"),
            content = {
                for ((value, name) in TRANSITION_COLOR_CHOICES) {
                    selectableItem(selected = current == value, onClick = { controller.updateTransitionColor(fromSlideId, value) }) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ColorSwatch(rememberTransitionColorSwatch(controller, fromSlideId, value))
                            Text(name, style = studioLabelStyle())
                        }
                    }
                }
            },
        )
    }
}

/** Sets the colour a `fadeThroughColor` transition fades through (`null` is black). */
internal fun DocumentTimelineController.updateTransitionColor(fromSlideId: String, color: String?): Boolean =
    applyDocumentMutation("Change transition color", useActiveGesture = false) { doc ->
        DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr -> tr.copy(color = color) }
    }

/**
 * The action of an empty Build Step (#145): picks one of the slide's elements (the stage selection
 * first) and opens its add-animation menu, which adds the animation on the step being shown.
 */
@Composable
private fun AnimateElementOnStepPicker(controller: DocumentTimelineController, slide: SlideSpec) {
    val request = controller.onAddAnimationRequest
    val selected = controller.stageSelectionIds.firstOrNull()
    val nodes = buildList {
        fun visit(list: List<NodeSpec>) {
            for (n in list) {
                add(n)
                visit(n.children)
            }
        }
        visit(slide.nodes)
    }.sortedByDescending { it.id == selected }
    InspectorMenuComboBox(
        labelContent = { Text("Animate an element…", style = studioLabelStyle()) },
        enabled = request != null && !controller.store.isReadOnly && nodes.isNotEmpty() && LocalInspectorEnabled.current,
        modifier = Modifier.testTag("ciacola-animate-beat-empty-pick"),
        content = {
            for (node in nodes) {
                val name = TimelineDisplayNames.nodeName(node, node.id, controller.specimens)
                selectableItem(selected = false, onClick = { request?.invoke(node.id) }) {
                    Text(
                        if (node.id == selected) "$name (selected)" else name,
                        style = studioLabelStyle(),
                        modifier = Modifier.testTag("ciacola-animate-beat-empty-pick-${node.id}"),
                    )
                }
            }
        },
    )
}
