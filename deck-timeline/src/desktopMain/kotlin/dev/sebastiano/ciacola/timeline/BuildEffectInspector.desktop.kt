package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.timeline.DocumentTimelineMutationSupport.pruneIfDefault
import dev.sebastiano.ciacola.ui.InspectorPickerButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DataDelivery
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.LoupeBuilds
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.ManualStarts
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.MotionPathEnds
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.ParamRowEditor
import dev.sebastiano.ciacola.ui.ParamSpecRows
import dev.sebastiano.ciacola.ui.numericParamFormat
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icon.IconKey

/**
 * `Effect` section of the Animate pane for an enter, emphasis or exit build (#147): the effect,
 * picked from the node's compatible effects grouped Enter / Emphasis / Exit; its declared direction;
 * a row per declared argument (generated from its [ParamSpec]s, as Design does for specimens); and
 * the units it can be delivered by. Every change is one undo step.
 */
@Composable
internal fun BuildEffectInspectorSection(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.SlideBuildTrack) {
    // The node without its builds' delays: a bar drag that changes the delay recomposes nothing here.
    val node = rememberInspectedNode(controller, ref.slideId, ref.nodeId) ?: return
    val build = node.builds.getOrNull(ref.buildIndex) ?: return
    if (build is Build.Change) {
        BuildChangeInspectorSection(controller, ref, node, build)
        return
    }
    val kind = BuildEffectEdits.kindOf(build) ?: return
    val effect = DocumentTimelineAxisEdits.effectOf(build) ?: return
    val decl = controller.effects.find(effect)
    // The build plays on the element as earlier changes left it: a bar chart can be a pie by then.
    val nodeAtBuild = remember(node, ref.buildIndex) { EffectAvailability.nodeForPicker(node, ref.buildIndex) }

    fun edit(label: String, transform: (Build) -> Build) {
        // A segment takes no focus, so a value typed in another field is not saved yet. Saved later, a typed
        // Stagger would come back on an animation that now plays whole.
        val index = controller.saveTypingBeforeBuildEdit(ref.slideId, ref.nodeId, ref.buildIndex) ?: return
        controller.applyDocumentMutation(label, useActiveGesture = false) { doc ->
            BuildEffectEdits.updateBuildAndStarts(doc, ref.copy(buildIndex = index), transform)
        }
    }

    InspectorSection(title = "Effect", testTag = "ciacola-animate-section-track-effect") {
        Column(modifier = Modifier.fillMaxWidth()) {
            InspectorRow("Effect", labelStyle = studioLabelStyle()) {
                val pick: (BuildEffectEdits.Kind, BuildEffectDeclaration) -> Unit = { nextKind, next ->
                    edit("Set effect to ${TimelineDisplayNames.humanizeId(next.id)}") { BuildEffectEdits.withEffect(it, nextKind, next, nodeAtBuild) }
                }
                val label = "${kind.name} · ${TimelineDisplayNames.effectName(effect, exit = kind == BuildEffectEdits.Kind.Exit)}"
                // A Change on step 0 never animates (it is the slide's resting state), so it is offered from step 1.
                val toChange: (() -> Unit)? = if (build.beat > 0) {
                    {
                        controller.applyDocumentMutation("Turn animation into a Change", useActiveGesture = false) { doc ->
                            BuildEffectEdits.updateNodeAndStarts(doc, ref) { BuildChangeEdits.withBuildAsChange(it, ref.buildIndex) }
                        }
                    }
                } else {
                    null
                }
                EffectPickerField(controller, ref, node, build, kind, effect, label, pick, onTurnIntoChange = toChange)
            }
            val directions = BuildEffectEdits.orderedDirections(decl)
            if (directions.isNotEmpty()) {
                InspectorRow("Direction", labelStyle = studioLabelStyle(), modifier = Modifier.testTag("ciacola-track-direction")) {
                    ChoiceRow(
                        options = directions,
                        selected = BuildEffectEdits.directionOf(build),
                        label = BuildEffectEdits::directionLabel,
                        description = BuildEffectEdits::directionLabel,
                        tag = { "ciacola-track-direction-$it" },
                        controlTag = "ciacola-track-direction",
                        icon = ::directionIcon,
                    ) { dir -> edit("Set direction to ${TimelineDisplayNames.humanizeId(dir)}") { BuildEffectEdits.withDirection(it, dir) } }
                }
            }
            val args = decl?.let { BuildEffectEdits.editableArgs(it, build) }.orEmpty()
            if (args.isNotEmpty()) {
                val labels = args.associate { it.name to (numericParamFormat(it)?.label ?: it.label) }
                Column(modifier = Modifier.fillMaxWidth().testTag("ciacola-track-effect-args")) {
                    ParamSpecRows(
                        specs = args,
                        values = BuildEffectEdits.displayArgsOf(build),
                        editor = remember(controller, ref, labels) { BuildArgEditor(controller, ref, labels) },
                        tagPrefix = "effect-arg",
                        resetKey = controller.editedTimings.of(ref),
                        textInputModifier = Modifier.studioTextInputFocus(),
                    )
                }
            }
            val units = BuildEffectEdits.deliveryUnits(decl, nodeAtBuild, isEmphasis = kind == BuildEffectEdits.Kind.Emphasis)
            if (units.size > 1) {
                InspectorRow("Deliver by", labelStyle = studioLabelStyle()) {
                    ChoiceRow(
                        options = units,
                        selected = BuildEffectEdits.byOf(build),
                        label = BuildEffectEdits::deliveryLabel,
                        description = BuildEffectEdits::deliveryLabel,
                        tag = { "ciacola-track-by-${it.name.lowercase()}" },
                        controlTag = "ciacola-track-by",
                    ) { by -> edit("Deliver by ${BuildEffectEdits.deliveryLabel(by).lowercase()}") { BuildEffectEdits.withBy(it, by) } }
                }
            }
            BuildStartRow(controller, ref)
        }
    }
}

/**
 * A Change build's Effect section. A Change moves the element from one state to the next. The
 * section names what changes, as a picker that can replace the change with an effect (#486). It
 * offers the one choice a text change has (the unit that Magic Move matches between the old and
 * the new text), and the build's start. [BuildChangePropertiesSection] edits what changes.
 */
@Composable
private fun BuildChangeInspectorSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    node: NodeSpec,
    build: Build.Change,
) {
    InspectorSection(title = "Effect", testTag = "ciacola-animate-section-track-effect") {
        Column(modifier = Modifier.fillMaxWidth()) {
            InspectorRow("Effect", labelStyle = studioLabelStyle()) {
                // Picking an effect replaces the change: the build keeps its step, start, timing and curve.
                EffectPickerField(
                    controller = controller,
                    ref = ref,
                    node = node,
                    build = build,
                    kind = BuildEffectEdits.Kind.Exit,
                    effect = null,
                    label = TimelineDisplayNames.changeLabel(build),
                    onPick = { nextKind, next ->
                        controller.applyDocumentMutation("Set effect to ${TimelineDisplayNames.humanizeId(next.id)}", useActiveGesture = false) { doc ->
                            BuildChangeEdits.replaceWithEffect(doc, ref, nextKind, next)
                        }
                    },
                    labelTag = "ciacola-track-change-summary",
                )
            }
            if (ref.isTextMorph) {
                val morph = BuildChangeEdits.effectiveMorph(node, ref.buildIndex)
                InspectorRow("Match by", labelStyle = studioLabelStyle()) {
                    ChoiceRow(
                        options = MorphBy.entries,
                        selected = morph.by,
                        label = BuildChangeEdits::matchLabel,
                        description = BuildChangeEdits::matchLabel,
                        tag = { "ciacola-track-match-by-${it.name.lowercase()}" },
                        controlTag = "ciacola-track-match-by",
                    ) { by ->
                        if (by != morph.by) {
                            controller.applyDocumentMutation("Match by ${BuildChangeEdits.matchLabel(by).lowercase()}", useActiveGesture = false) { doc ->
                                DocumentTimelineMutationSupport.updateNodeOnSlide(doc, ref.slideId, ref.nodeId) {
                                    BuildChangeEdits.withMorphBy(it, ref.buildIndex, by)
                                }
                            }
                        }
                    }
                }
            }
            BuildStartRow(controller, ref)
        }
    }
    BuildChangePropertiesSection(controller, ref, node, build)
}

/** Edits and names for a Change build's options. */
internal object BuildChangeEdits {
    /** The duration of a new Change build. */
    const val NEW_CHANGE_DURATION_MS = 500

    /**
     * [doc] with the Change build of [ref] replaced by a [kind] build of [decl]. The element no longer makes
     * that change, so later builds can start in another place. They keep the place where they end, and
     * their motion paths follow ([MotionPathEnds]).
     */
    fun replaceWithEffect(
        doc: DeckDocument,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
        kind: BuildEffectEdits.Kind,
        decl: BuildEffectDeclaration,
    ): DeckDocument = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, ref.slideId, ref.nodeId) { node ->
        val pickerNode = EffectAvailability.nodeForPicker(node, ref.buildIndex)
        val edited = node.copy(
            builds = node.builds.mapIndexed { index, build ->
                if (index == ref.buildIndex) BuildEffectEdits.withEffect(build, kind, decl, pickerNode) else build
            },
        )
        // The builds keep their places. The replaced one can have had a path, so the paths cannot be paired by count.
        MotionPathEnds.follow(node, edited) { it }
    }

    fun matchLabel(by: MorphBy): String = when (by) {
        MorphBy.Word -> "Word"
        MorphBy.Character -> "Letter"
        MorphBy.Line -> "Line"
        MorphBy.Paragraph -> "Paragraph"
    }

    /**
     * The morph that build [buildIndex] of [node] plays with, resolved exactly as
     * `SegmentPlanner` resolves it: the build's own morph, else the node's morph after the build
     * (which includes a `set.text.morph` patch and earlier builds), else the node's morph before it.
     */
    fun effectiveMorph(node: NodeSpec, buildIndex: Int): TextMorphSpec {
        // A pane can still show a build that was just deleted.
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return node.text?.morph ?: TextMorphSpec()
        return build.morph
            ?: JsonMergePatch.resolveNodeAfterBuild(node, buildIndex).text?.morph
            ?: JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex).text?.morph
            ?: TextMorphSpec()
    }

    /**
     * [node] with build [buildIndex] matching by [by]. The build's morph becomes the effective
     * morph with only the unit changed, so inherited phases, stagger and stopwords still apply.
     */
    /**
     * [node] with build [buildIndex] turned into a Change that keeps its step, id, start, timing and
     * curve. It sets the element's opacity before the build, so it moves nothing until the author
     * edits or adds a property, as a Change added from the add menu does. The 0 ms of an instant effect,
     * such as Appear, and the one keystroke of Keyboard are not a choice of the author, and would hide the
     * move, so the Change then takes the duration of a new one ([BuildEffectEdits.withEffect] does the same).
     */
    fun withBuildAsChange(node: NodeSpec, buildIndex: Int): NodeSpec {
        val build = node.builds.getOrNull(buildIndex) ?: return node
        if (build is Build.Change) return node
        val before = JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
        val effect = DocumentTimelineAxisEdits.effectOf(build)?.let { BuildEffectRegistry.Standard.find(it) }
        val takesNewDuration = effect != null && build.durationMs == effect.defaultDurationMs &&
            (effect.defaultDurationMs == 0 || effect.id == KeyboardTyping.EFFECT_ID)
        val change = Build.Change(
            beat = build.beat,
            id = build.id,
            set = JsonObject(mapOf("opacity" to JsonPrimitive(before.opacity))),
            after = build.after,
            delayMs = build.delayMs,
            // Only the typing of a whole text has a duration next to a spring, and a Change types nothing.
            durationMs = when {
                build.curve is Curve.Spring -> null
                takesNewDuration -> NEW_CHANGE_DURATION_MS
                else -> build.durationMs
            },
            curve = build.curve,
            fps = build.fps,
        )
        return node.copy(builds = node.builds.toMutableList().also { it[buildIndex] = change })
    }

    fun withMorphBy(node: NodeSpec, buildIndex: Int, by: MorphBy): NodeSpec {
        val build = node.builds.getOrNull(buildIndex) as? Build.Change ?: return node
        val updated = build.copy(morph = effectiveMorph(node, buildIndex).withUnit(by))
        return node.copy(builds = node.builds.toMutableList().also { it[buildIndex] = updated })
    }
}

/**
 * The build's effect ("Enter · Dissolve"), as one picker. Clicking it, Enter or Space opens the
 * effect browser under it: every effect this element can use for an enter, emphasis or exit build,
 * with previews. The hovered or highlighted effect plays on the element on stage, without editing
 * the document. Picking a different effect is one undo step, and the stage then plays the build once.
 */
@Composable
private fun EffectPickerField(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    node: NodeSpec,
    build: Build,
    kind: BuildEffectEdits.Kind,
    effect: String?,
    label: String,
    onPick: (BuildEffectEdits.Kind, BuildEffectDeclaration) -> Unit,
    labelTag: String? = null,
    onTurnIntoChange: (() -> Unit)? = null,
) {
    var open by remember(ref.trackId) { mutableStateOf(false) }
    val enabled = LocalInspectorEnabled.current
    Box(Modifier.fillMaxWidth()) {
        InspectorPickerButton(
            onClick = { open = !open },
            contentDescription = "Effect: $label. Opens the effect browser",
            modifier = Modifier
                .fillMaxWidth()
                // Enter or Space opens the browser on key-down; the key-up is eaten too, so the
                // button's own key handling does not close it again.
                .onPreviewKeyEvent { ev ->
                    val opens = enabled && (ev.key.isEnterKey() || ev.key == Key.Spacebar)
                    if (opens && ev.type == KeyEventType.KeyDown) open = true
                    opens
                }
                .testTag("ciacola-track-effect"),
        ) {
            Text(
                label,
                style = studioLabelStyle(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).then(if (labelTag != null) Modifier.testTag(labelTag) else Modifier),
            )
        }
        if (open) {
            // Axis effects need every face the text draws in at this build to have the axis. A
            // Change is checked as the element is before it, because the new effect replaces it.
            // The node and build as they are now: [node] and [build] can hold delays from before a drag.
            val doc = controller.store.document
            val liveNode = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId) ?: node
            val liveBuild = liveNode.builds.getOrNull(ref.buildIndex) ?: build
            val themeName = controller.activeThemeName
            val pickerNode = remember(liveNode, ref.buildIndex) { EffectAvailability.nodeForPicker(liveNode, ref.buildIndex) }
            val unavailable = remember(doc, themeName, liveNode, ref.buildIndex, controller.fontAxisCatalog) {
                EffectAvailability.reasons(
                    doc = doc,
                    themeName = themeName,
                    node = pickerNode,
                    effects = controller.effects.all,
                    catalog = controller.fontAxisCatalog,
                )
            }
            val isGlassLoupe = remember(liveNode, ref.buildIndex) { EffectAvailability.playsOnGlassLoupe(liveNode, ref.buildIndex) }
            EffectBrowserPopup(
                controller = controller,
                nodeKind = node.kind,
                isGlassLoupe = { isGlassLoupe },
                initialKind = kind,
                currentEffect = effect,
                tagPrefix = "ciacola-effect-browser",
                rootTag = "ciacola-effect-browser",
                horizontalAlignment = Alignment.End,
                onPick = { nextKind, decl ->
                    if (effect == null || nextKind != kind || decl.id != effect) onPick(nextKind, decl)
                    controller.playChosenBuild(ref.slideId, ref.nodeId, ref.buildIndex)
                },
                onDismiss = { open = false },
                unavailableReason = { _, decl -> unavailable[decl.id] },
                previewBy = BuildEffectEdits.byOf(liveBuild),
                footer = onTurnIntoChange?.let { turn ->
                    {
                        // A Change is not an effect, so it is offered beside the list, as in the add menu.
                        Link(
                            text = "Turn into a Change Animation",
                            onClick = {
                                open = false
                                turn()
                            },
                            modifier = Modifier.testTag("ciacola-effect-browser-to-change"),
                        )
                    }
                },
                stagePreview = { entry ->
                    val next = BuildEffectEdits.withEffect(liveBuild, entry.kind, entry.declaration, pickerNode)
                    StageEffectPreview(ref.slideId, ref.nodeId, ref.buildIndex, next, stageSweepMs(next))
                },
            )
        }
    }
}

/**
 * The row's choice: segments for up to [MAX_SEGMENTS] options (or any number of options that all have
 * an [icon]) when they fit the inspector's width, else a dropdown ([InspectorChoiceControl]).
 */
@Composable
private fun <T> ChoiceRow(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    description: (T) -> String,
    tag: (T) -> String,
    controlTag: String,
    isAvailable: (T) -> Boolean = { true },
    icon: (T) -> IconKey? = { null },
    placeholder: String = "Default",
    onSelect: (T) -> Unit,
) {
    InspectorChoiceControl(
        options = options,
        selected = selected,
        label = label,
        onSelect = onSelect,
        modifier = Modifier.fillMaxWidth(),
        preferSegments = options.size <= MAX_SEGMENTS || options.all { icon(it) != null },
        controlTag = controlTag,
        description = description,
        tag = tag,
        isAvailable = isAvailable,
        placeholder = placeholder,
        textStyle = studioLabelStyle(),
        segmentedButtonStyle = rememberCompactSegmentedStyle(),
        icon = icon,
    )
}

private const val MAX_SEGMENTS = 4

/**
 * `Start`: On click, With previous or After previous ([BuildStartEdits]). The first build of step 0
 * shows "With slide", disabled. A build that starts with its step while the one before it waits has
 * none of these starts ([BuildStartEdits.startsApart]): nothing is selected, so each can be picked.
 * A change can move the build to another step, so the selection follows it there.
 */
@Composable
private fun BuildStartRow(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.SlideBuildTrack) {
    // One derived read of the slide: a bar drag recomposes the row only when what it shows changes.
    val facts by remember(controller, ref) {
        derivedStateOf { buildStartFacts(controller, ref) }
    }
    val (current, available, autoWaitMs) = facts ?: return
    val options = if (current == BuildStart.WithSlide) listOf(BuildStart.WithSlide) else STARTS
    InspectorRow("Start", labelStyle = studioLabelStyle()) {
        CompositionLocalProvider(LocalInspectorEnabled provides (LocalInspectorEnabled.current && current != BuildStart.WithSlide)) {
            ChoiceRow(
                options = options,
                selected = current,
                label = BuildStart::label,
                // An auto-advanced step opener says why it plays by itself, and after how long.
                description = { start ->
                    if (start == BuildStart.AfterPrevious && autoWaitMs != null) {
                        "After previous · $autoWaitMs ms: the step before moves on by itself"
                    } else {
                        start.label
                    }
                },
                tag = { "ciacola-track-start-${it.name.lowercase()}" },
                controlTag = "ciacola-track-start",
                isAvailable = { it in available },
                placeholder = "",
            ) { start ->
                val from = controller.saveTypingBeforeBuildEdit(ref.slideId, ref.nodeId, ref.buildIndex) ?: return@ChoiceRow
                val specimens = controller.specimens
                val (_, index) =
                    BuildStartEdits.setStartLocating(controller.store.document, ref.slideId, ref.nodeId, from, start, specimens)
                val applied = controller.applyDocumentMutation("Start ${start.label.lowercase()}", useActiveGesture = false) { doc ->
                    BuildStartEdits.setStart(doc, ref.slideId, ref.nodeId, from, start, specimens)
                }
                if (applied) {
                    liveBuildTrackRef(controller, ref.slideId, ref.nodeId, index)?.let { controller.selectTrack(it.trackId, picked = false) }
                }
            }
        }
    }
}

/** What the Start row shows: the build's start (`null` selects none), the starts it can take, and an auto-advance wait. */
private data class BuildStartFacts(val current: BuildStart?, val available: Set<BuildStart>, val autoWaitMs: Int?)

private fun buildStartFacts(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.SlideBuildTrack): BuildStartFacts? {
    val document = controller.store.document
    val slide = document.slides.firstOrNull { it.id == ref.slideId } ?: return null
    val current = BuildStartEdits.startOf(slide, ref.nodeId, ref.buildIndex, document)
    if (current == null && !BuildStartEdits.startsApart(slide, ref.nodeId, ref.buildIndex)) return null
    val available = BuildStartEdits.available(slide, ref.nodeId, ref.buildIndex, document)
    val build = DocumentTimelineMutationSupport.findNodeOnSlide(document, ref.slideId, ref.nodeId)?.builds?.getOrNull(ref.buildIndex)
    val autoWaitMs = BuildStartEdits.autoAdvanceWaitMs(slide, ref.nodeId, ref.buildIndex, inheritedOffsetMs(controller.liveRefOf(ref), build))
    return BuildStartFacts(current, available, autoWaitMs)
}

/**
 * `Delay`: the build's `delayMs`, its wait after its trigger. A build that opens a step the step
 * before moves on to by itself starts "After previous" ([BuildStartEdits.autoAdvanceWaitMs]): its
 * delay is then the whole wait after that step comes to rest, and editing it edits `autoAdvanceMs`.
 */
@Composable
internal fun BuildDelayField(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    nodeName: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    labelWidth: Dp = InspectorRowDefaults.LabelWidth,
    leading: (@Composable () -> Unit)? = InspectorRowDefaults.EmptyLeading,
) {
    // The one field a bar drag changes. It reads the live document and plan, so it alone recomposes.
    val facts by remember(controller, ref) {
        derivedStateOf { buildDelayFacts(controller, ref) }
    }
    val (delayMs, inheritedMs, autoWaitMs) = facts ?: return
    val edited = controller.editedTimings.of(ref)
    InspectorNumberField(
        label = "Delay",
        labelWidth = labelWidth,
        leading = leading,
        value = autoWaitMs ?: delayMs,
        tag = "track-delay",
        editTarget = edited,
        onValueChange = { v, g ->
            controller.editTiming(edited) { now ->
                if (autoWaitMs != null) {
                    controller.applyDocumentMutation("Set delay of $nodeName", useActiveGesture = g) { doc ->
                        BuildStartEdits.setAutoAdvanceWait(doc, now.slideId, now.nodeId, now.buildIndex, v, inheritedMs)
                    }
                } else {
                    controller.updateBuildTiming(now.slideId, now.nodeId, now.buildIndex, delayMs = v, useActiveGesture = g)
                }
            }
        },
        onBeginGesture = { controller.beginGesture("Set delay of $nodeName") },
        onCommitGesture = { controller.commitActiveGesture() },
        suffix = "ms",
        modifier = modifier,
        textInputModifier = Modifier.studioTextInputFocus(),
    )
}

/** What the Delay field shows and edits: the build's delay, the offset the plan adds, and an auto-advance wait. */
private data class BuildDelayFacts(val delayMs: Int, val inheritedMs: Int, val autoWaitMs: Int?)

private fun buildDelayFacts(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef.SlideBuildTrack): BuildDelayFacts? {
    val doc = controller.store.document
    val build = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId)?.builds?.getOrNull(ref.buildIndex) ?: return null
    val slide = doc.slides.firstOrNull { it.id == ref.slideId } ?: return null
    val inheritedMs = inheritedOffsetMs(controller.liveRefOf(ref), build)
    val autoWaitMs = BuildStartEdits.autoAdvanceWaitMs(slide, ref.nodeId, ref.buildIndex, inheritedMs)
    return BuildDelayFacts(build.delayMs ?: 0, inheritedMs, autoWaitMs)
}

/**
 * The phase and stagger offsets the planner adds on top of [build]'s own `delayMs` (its planned start
 * minus that delay), so an auto-advance wait shows when the build really starts.
 */
private fun inheritedOffsetMs(ref: DocumentTimelineTrackRef.SlideBuildTrack?, build: Build?): Int =
    ((ref?.trackPlan?.startMs ?: 0) - (build?.delayMs ?: 0)).coerceAtLeast(0)

private val STARTS = listOf(BuildStart.OnClick, BuildStart.WithPrevious, BuildStart.AfterPrevious)

/**
 * Writes a build's effect arguments for [ParamSpecRows]; a scrub of a numeric field is one undo step.
 * [labels] has the name that each argument's row shows, for the undo label.
 */
private class BuildArgEditor(
    private val controller: DocumentTimelineController,
    private val ref: DocumentTimelineTrackRef.SlideBuildTrack,
    private val labels: Map<String, String>,
) : ParamRowEditor {
    private val edited = controller.editedTimings.of(ref)

    private fun set(name: String, value: JsonElement?, inGesture: Boolean = false) = controller.editTiming(edited) { now ->
        val label = labels.getValue(name).replaceFirstChar { it.lowercaseChar() }
        controller.applyDocumentMutation(if (value == null) "Reset $label" else "Set $label", inGesture) { doc ->
            DocumentTimelineAxisEdits.updateBuild(doc, now.slideId, now.nodeId, now.buildIndex) { BuildEffectEdits.withArg(it, name, value) }
        }
    }

    // The build's arguments, in a derived state: a row reads them in composition, and a bar drag
    // that changes only the build's delay leaves them equal, so it recomposes no row.
    private val currentArgs = derivedStateOf {
        val node = DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, ref.slideId, ref.nodeId)
        node?.builds?.getOrNull(ref.buildIndex)?.let(BuildEffectEdits::displayArgsOf).orEmpty()
    }

    override fun isModified(name: String) = name in currentArgs.value
    override fun setFloat(spec: ParamSpec.FloatParam, value: Float, inGesture: Boolean) = set(spec.name, JsonPrimitive(value.toDouble()), inGesture)
    override fun setInt(spec: ParamSpec.IntParam, value: Int, inGesture: Boolean) = set(spec.name, JsonPrimitive(value), inGesture)
    override fun setBoolean(spec: ParamSpec.BooleanParam, value: Boolean) = set(spec.name, JsonPrimitive(value))
    override fun setChoice(spec: ParamSpec.ChoiceParam, value: String) = set(spec.name, JsonPrimitive(value))
    override fun setString(spec: ParamSpec.StringParam, value: String) = set(spec.name, JsonPrimitive(value))
    override fun reset(name: String) = set(name, null)
    override fun beginGesture(label: String) {
        controller.beginGesture(label)
    }
    override fun commitGesture() {
        controller.commitActiveGesture()
    }
}

/** Pure edits and lookups behind [BuildEffectInspectorSection]. */
internal object BuildEffectEdits {
    enum class Kind { Enter, Emphasis, Exit }

    fun kindOf(build: Build): Kind? = when (build) {
        is Build.Enter -> Kind.Enter
        is Build.Emphasis -> Kind.Emphasis
        is Build.Exit -> Kind.Exit
        else -> null
    }

    /**
     * The effects a [kind] build of a [nodeKind] node can use, as in the add-animation menu. A loupe gets
     * only the ones that its lens plays ([LoupeBuilds]) as glass or as a callout ([isGlassLoupe]), and
     * [current], the effect that the build already has.
     */
    fun effectsFor(
        registry: BuildEffectRegistry,
        kind: Kind,
        nodeKind: NodeKind?,
        isGlassLoupe: Boolean = true,
        current: String? = null,
    ): List<BuildEffectDeclaration> {
        val isLoupe = nodeKind == NodeKind.Loupe
        return registry.all.filter {
            if (isLoupe && it.id == current) return@filter true
            if (nodeKind != null && nodeKind !in it.supportedNodeKinds) return@filter false
            if (isLoupe && !LoupeBuilds.plays(it.id, isGlassLoupe)) return@filter false
            when (kind) {
                // A mark's pen draws on in an enter and erases in an exit.
                Kind.Enter -> !it.isEmphasis && it.id != LoupeGlass.MELT && it.id != MarkStyles.ERASE_EFFECT
                Kind.Emphasis -> it.isEmphasis
                Kind.Exit -> !it.isEmphasis && it.id != LoupeGlass.EMERGE && it.id != MarkStyles.DRAW_EFFECT
            }
        }
    }

    /**
     * Arguments with their own row here: colours belong to the Tint section, an axis preset's to
     * Axis, an aurora's colour list to Colors, and a font cycle's families to Font cycle. The
     * aurora's older single `fade` shows as its fade in and fade out. The defaults are those of [build]'s kind.
     *
     * An enter ends, and an exit starts, with the element at its own size. Another scale there makes
     * the element jump, so a zoom shows that argument only when [build] already has it.
     *
     * An enter or exit does not show the arguments that only an emphasis plays: they would change nothing.
     */
    fun editableArgs(decl: BuildEffectDeclaration, build: Build): List<ParamSpec<*>> {
        val axisArgs = if (DocumentTimelineAxisEdits.isAxisPreset(decl.id)) DocumentTimelineAxisEdits.axisUnitArgs(decl.id) + "axis" else emptyList()
        val auroraArgs = if (decl.id == TextGlyphPresetDeclarations.AURORA_FILL) {
            listOf(TextGlyphPresetDeclarations.AURORA_COLORS, TextGlyphPresetDeclarations.AURORA_LEGACY_FADE)
        } else {
            emptyList()
        }
        val fontCycleArgs = if (decl.id == MotionPresetDeclarations.FONT_CYCLE) listOf(FontCycleEdits.ARG) else emptyList()
        val isExit = build is Build.Exit
        val restScale = if (decl.id == ZOOM) listOf(if (isExit) ZOOM_FROM else ZOOM_TO) - argsOf(build).keys else emptyList()
        return decl.argsFor(isExit).filter {
            it !is ParamSpec.ColorParam && it.name !in axisArgs && it.name !in auroraArgs && it.name !in fontCycleArgs && it.name !in restScale &&
                (build is Build.Emphasis || it.name !in decl.emphasisArgs)
        }
    }

    /** [build]'s arguments as the rows show them (an aurora's `fade` as its fade in and out). */
    fun displayArgsOf(build: Build): Map<String, JsonElement> {
        val args = argsOf(build)
        val isAurora = DocumentTimelineAxisEdits.effectOf(build) == TextGlyphPresetDeclarations.AURORA_FILL
        return if (isAurora) TextGlyphPresetDeclarations.auroraDisplayArgs(args) else args
    }

    /** [build] with argument [name] set to [value], or removed for `null`. */
    fun withArg(build: Build, name: String, value: JsonElement?): Build {
        val args = argsOf(build)
        val next = if (DocumentTimelineAxisEdits.effectOf(build) == TextGlyphPresetDeclarations.AURORA_FILL) {
            TextGlyphPresetDeclarations.withAuroraArg(args, name, value)
        } else {
            LinkedHashMap(args).also { if (value == null) it.remove(name) else it[name] = value }
        }
        return when (build) {
            is Build.Enter -> build.copy(args = next)
            is Build.Exit -> build.copy(args = next)
            is Build.Emphasis -> build.copy(args = next)
            else -> build
        }
    }

    /** [decl]'s directions in a fixed reading order (compass, then in/out, then path directions). */
    fun orderedDirections(decl: BuildEffectDeclaration?): List<String> =
        decl?.supportedDirections.orEmpty().sortedBy { DIRECTION_ORDER.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }

    /** The name of [direction], as the Direction row's menu and screen readers say it: `upLeft` is "Up left". */
    fun directionLabel(direction: String): String = TimelineDisplayNames.humanizeId(direction)

    /** `whole`, then the piece units [PieceDelivery] allows for [decl] on [node]. */
    fun deliveryUnits(decl: BuildEffectDeclaration?, node: NodeSpec, isEmphasis: Boolean): List<DeliveryBy> =
        DeliveryBy.entries.filter { it == DeliveryBy.Whole || PieceDelivery.unsupportedReason(decl, it, node, isEmphasis) == null }

    fun deliveryLabel(by: DeliveryBy): String = when (by) {
        DeliveryBy.Whole -> "Object"
        else -> TimelineDisplayNames.humanizeId(by.name.replaceFirstChar { it.lowercase() })
    }

    fun directionOf(build: Build): String? = when (build) {
        is Build.Enter -> build.direction
        is Build.Exit -> build.direction
        is Build.Emphasis -> build.direction
        else -> null
    }

    fun byOf(build: Build): DeliveryBy = when (build) {
        is Build.Enter -> build.by
        is Build.Exit -> build.by
        is Build.Emphasis -> build.by
        else -> DeliveryBy.Whole
    }

    fun argsOf(build: Build): Map<String, JsonElement> = when (build) {
        is Build.Enter -> build.args
        is Build.Exit -> build.args
        is Build.Emphasis -> build.args
        else -> emptyMap()
    }

    fun withDirection(build: Build, direction: String?): Build = when (build) {
        is Build.Enter -> build.copy(direction = direction)
        is Build.Exit -> build.copy(direction = direction)
        is Build.Emphasis -> build.copy(direction = direction)
        else -> build
    }

    /**
     * [doc] with [transform] applied to the build of [ref]. Another effect or delivery unit can make a chart
     * or table that builds in over several steps play on fewer or other steps. The element keeps its
     * hand-set start on a step only where that start still moves the same build.
     */
    fun updateBuildAndStarts(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack, transform: (Build) -> Build): DeckDocument =
        updateNodeAndStarts(doc, ref) { node ->
            node.copy(builds = node.builds.mapIndexed { index, build -> if (index == ref.buildIndex) transform(build) else build })
        }

    /** [updateBuildAndStarts] for an edit that needs the whole element. It must keep the order of the builds. */
    fun updateNodeAndStarts(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack, transform: (NodeSpec) -> NodeSpec): DeckDocument {
        val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId) ?: return doc
        val changed = transform(node)
        if (changed == node) return doc
        val starts = ManualStarts.of(doc, ref.slideId, node)
        val next = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, ref.slideId, ref.nodeId) { changed }
        val kept = ManualStarts.replace(next, ref.slideId, ref.nodeId) { step, index -> starts[step]?.takeIf { it.buildIndex == index }?.delayMs }
        return ManualStarts.withoutRevived(doc, kept, ref.slideId)
    }

    /**
     * [build] delivered by [by]. The hand-set starts of the old pieces go: their addresses name pieces
     * that are gone, or by chance other ones. `perBeat` goes too when the new unit has no pieces for it.
     * A build that then plays whole keeps only the stagger that [onWhole] leaves.
     */
    fun withBy(build: Build, by: DeliveryBy): Build {
        if (by == byOf(build)) return build
        fun Stagger.withoutPieces(): Stagger? {
            val kept = copy(manual = emptyMap()).pruneIfDefault()
            return if (by == DeliveryBy.Whole) kept?.onWhole(DocumentTimelineAxisEdits.effectOf(build)) else kept
        }
        // Whole typing fits into its duration also with a spring. Pieces with a spring take their own time.
        val stopsTyping = DocumentTimelineAxisEdits.effectOf(build) == KeyboardTyping.EFFECT_ID && byOf(build) == DeliveryBy.Whole
        val durationMs = build.durationMs.takeUnless { stopsTyping && build.curve is Curve.Spring }
        return when (build) {
            is Build.Enter -> build.copy(
                by = by, stagger = build.stagger?.withoutPieces(), durationMs = durationMs, perBeat = build.perBeat && DataDelivery.isDataUnit(by),
            )
            is Build.Exit -> build.copy(by = by, stagger = build.stagger?.withoutPieces(), durationMs = durationMs)
            is Build.Emphasis -> build.copy(by = by, stagger = build.stagger?.withoutPieces(), durationMs = durationMs)
            else -> build
        }
    }

    /**
     * What stays of a stagger on a build of [effect] that plays whole, where Studio shows no stagger
     * controls. Typing would still read all of it, and its `ms` would replace the typing speed. Any other
     * effect reads none of it, and the gap and the order wait for the next time the build plays in pieces.
     * Reverse without a gap goes, because the deck check would report it.
     */
    private fun Stagger.onWhole(effect: String?): Stagger? = when {
        effect == KeyboardTyping.EFFECT_ID -> null
        reverse && ms == 0 && (totalMs ?: 0) == 0 -> copy(reverse = false).pruneIfDefault()
        else -> this
    }

    /**
     * [build] as a [kind] build of [decl]: its step, id, `after`, timing, curve and stagger stay. Its
     * direction and delivery unit stay where [decl] supports them. A new effect starts from its own
     * default arguments (see [AccentTintStart] for a tint) and drops the old one's channel overrides. A zoom that changes between enter and
     * exit swaps its start and end scale, so it shrinks to the size it grew from. Kind-only fields (an enter's `perBeat`, an emphasis's repeat)
     * stay only within the same kind. When [decl] cannot split the element into the old pieces, the
     * build plays whole, and the stagger and `perBeat` that only pieces use go too (#486). A whole build that
     * gets another effect keeps only the stagger that [onWhole] leaves. An instant [decl],
     * such as Appear, takes no time, whatever the duration was.
     */
    fun withEffect(build: Build, kind: Kind, decl: BuildEffectDeclaration, node: NodeSpec): Build {
        val sameEffect = DocumentTimelineAxisEdits.effectOf(build) == decl.id
        val direction = directionOf(build)?.takeIf { it in decl.supportedDirections }
        val turnsAround = decl.id == ZOOM && kindOf(build) != kind
        val args = when {
            !sameEffect -> AccentTintStart.argsFor(decl, node)
            turnsAround -> argsOf(build).mapKeys { (name, _) -> ZOOM_MIRROR[name] ?: name }
            else -> argsOf(build)
        }
        val channels = if (sameEffect) channelsOf(build) else emptyMap()
        val oldBy = byOf(build)
        val by = oldBy.takeIf { PieceDelivery.unsupportedReason(decl, it, node, kind == Kind.Emphasis) == null } ?: DeliveryBy.Whole
        val keepsPieces = by == oldBy
        val stagger = when (build) {
            is Build.Enter -> build.stagger
            is Build.Exit -> build.stagger
            is Build.Emphasis -> build.stagger
            else -> null
        }?.takeIf { keepsPieces }?.let { if (sameEffect || by != DeliveryBy.Whole) it else it.onWhole(decl.id) }
        val perBeat = keepsPieces && (build as? Build.Enter)?.perBeat == true
        // The default duration of these effects is not a choice of the author, and does not suit another effect:
        // the 0 ms of an instant effect, such as Appear, and the one keystroke of Keyboard. Nor does the
        // default of another effect suit Keyboard, which types at its own speed.
        val old = if (sameEffect) null else DocumentTimelineAxisEdits.effectOf(build)?.let { BuildEffectRegistry.Standard.find(it) }
        val takesNewDuration = old != null && build.durationMs == old.defaultDurationMs &&
            (old.defaultDurationMs == 0 || KeyboardTyping.EFFECT_ID in listOf(old.id, decl.id))
        // An instant effect plays nothing during the old duration: an exit would only wait, and then hide the element.
        val becomesInstant = !sameEffect && decl.defaultDurationMs == 0
        // A spring sets how long the build takes, whatever its duration is.
        val curve = if (becomesInstant && build.curve is Curve.Spring) decl.defaultCurve else build.curve
        // Only the typing of a whole text has a duration next to a spring.
        val stopsTyping = SpringDurations.typesWholeText(node, build) && !KeyboardTyping.typesWholeText(decl.id, by, node)
        val durationMs = when {
            stopsTyping && curve is Curve.Spring -> null
            takesNewDuration || becomesInstant -> KeyboardTyping.newBuildDurationMs(decl)
            else -> build.durationMs
        }
        return when (kind) {
            Kind.Enter -> Build.Enter(
                beat = build.beat, id = build.id, effect = decl.id, direction = direction, args = args, channels = channels,
                by = by, stagger = stagger, perBeat = perBeat, after = build.after,
                delayMs = build.delayMs, durationMs = durationMs, curve = curve, fps = build.fps,
            )
            Kind.Exit -> Build.Exit(
                beat = build.beat, id = build.id, effect = decl.id, direction = direction, args = args, channels = channels,
                by = by, stagger = stagger, after = build.after, delayMs = build.delayMs, durationMs = durationMs, curve = curve,
                fps = build.fps,
            )
            Kind.Emphasis -> Build.Emphasis(
                beat = build.beat, id = build.id, effect = decl.id, direction = direction, args = args, channels = channels,
                by = by, stagger = stagger, after = build.after, delayMs = build.delayMs, durationMs = durationMs, curve = curve,
                fps = build.fps, repeat = (build as? Build.Emphasis)?.repeat, autoReverse = (build as? Build.Emphasis)?.autoReverse ?: false,
            )
        }
    }

    private fun channelsOf(build: Build) = when (build) {
        is Build.Enter -> build.channels
        is Build.Exit -> build.channels
        is Build.Emphasis -> build.channels
        else -> emptyMap()
    }

    private const val ZOOM = "zoom"
    private const val ZOOM_FROM = "fromScale"
    private const val ZOOM_TO = "toScale"
    private val ZOOM_MIRROR = mapOf(ZOOM_FROM to ZOOM_TO, ZOOM_TO to ZOOM_FROM)

    private val DIRECTION_ORDER = listOf(
        "left", "up", "right", "down", "upLeft", "upRight", "downLeft", "downRight",
        "in", "out", "startToEnd", "endToStart", "fromCenter", "clockwise", "counterClockwise", "forward", "backward",
    )
}
