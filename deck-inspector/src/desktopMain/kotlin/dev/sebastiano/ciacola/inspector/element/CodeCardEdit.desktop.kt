package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.render.codeCardToStore
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/*
 * Code without a surface draws the default card. Code with a surface draws only what that surface says.
 * So an edit of one surface value first stores the default card, or the rest of the card would go away.
 */

/** Keeps the last default card, so its colours are resolved again only when a theme or a palette changes. */
internal class CodeCardCache {
    private var inputs: List<Any?>? = null
    private var card: SurfaceSpec? = null

    fun get(inputs: List<Any?>, resolve: () -> SurfaceSpec): SurfaceSpec {
        card?.let { if (inputs == this.inputs) return it }
        return resolve().also {
            card = it
            this.inputs = inputs
        }
    }
}

/**
 * The default card of code on the slide [slideId] of [document] with the theme the stage shows, as Studio
 * stores it. The code of a slide also draws on its return slides, which can have a palette of their own.
 */
internal fun DocumentElementInspectorController.defaultCodeCard(
    slideId: String? = activeSlide()?.id,
    document: DeckDocument = store.document,
): SurfaceSpec {
    val palettes = document.slides.filter { it.id == slideId || it.reprise == slideId }
        .mapNotNull { ZoomNavigation.drawnPalette(it, document) }.distinct()
    val themeName = stageThemeName()
    return codeCardCache.get(listOf(document.themes, document.defaultTheme, themeName, palettes)) {
        codeCardToStore(document, themeName, palettes)
    }
}

/** The key path of the surface of code. */
internal val CODE_SURFACE = listOf("code", "surface")

/** The surface that [node] draws: code without one draws the default [card], and code without a padding that of the card. */
internal fun shownSurfaceOf(node: NodeSpec, card: SurfaceSpec): SurfaceSpec? {
    val surface = surfaceOf(node)
    if (node.code == null) return surface
    return surface?.copy(padding = surface.padding ?: card.padding) ?: card
}

/**
 * The [value] of the default [card] when [node] is code that draws a card, or `null`. Code with a surface
 * draws a card when that surface has a border: Studio always stores one, and a deck that hides the card
 * (for example with only a padding of 0) has none.
 */
internal fun <T> codeCardDefault(node: NodeSpec, card: SurfaceSpec, value: (SurfaceSpec) -> T?): T? {
    val code = node.code ?: return null
    val surface = code.surface
    return if (surface == null || surface.stroke != null) value(card) else null
}

/** Whether [node] is code that shows the fill of the default [card]. */
internal fun showsDefaultCardFill(node: NodeSpec, card: SurfaceSpec): Boolean {
    val default = codeCardDefault(node, card) { it.fill }
    return default != null && shownSurfaceOf(node, card)?.fill == default
}

/** Whether [patch] sets a value in the surface of code. */
internal fun editsCodeSurface(patch: JsonObject): Boolean = jsonPathValue(patch, CODE_SURFACE) is JsonObject

/**
 * [node] with the default [card] stored where it draws it, on [onlyBeat], or on every build when that is
 * `null`. Every build draws what it drew before: a later build with a surface of its own, for example one
 * that hides the card, takes no value of the stored card over. Other elements stay as they are.
 */
internal fun withStoredCodeCard(node: NodeSpec, card: SurfaceSpec, onlyBeat: Int?, anchorBeats: Set<Int>): NodeSpec {
    if (node.code == null) return node
    return editEachBuild(node, anchorBeats, firstBeat = onlyBeat ?: 0) { was, now, isFirst ->
        val own = was.code?.surface
        if (own == null && onlyBeat != null && !isFirst) return@editEachBuild null
        codeSurfacePatch(now.code?.surface, own ?: card)
    }
}

/** Whether a return slide of [slideId] changes the surface of the code [nodeId] of its hub. */
internal fun hasReturnCodeSurface(document: DeckDocument, slideId: String, nodeId: String): Boolean =
    document.slides.any { it.reprise == slideId && it.changesCodeSurface(nodeId) }

private fun SlideSpec.changesCodeSurface(nodeId: String): Boolean = overrides[nodeId]?.let(::editsCodeSurface) == true

/**
 * [edited] after an edit of the surface [keys] of the code on the slide [slideId] of [before], for which
 * [withStoredCodeCard] stored the default card in [stored]. A return slide with values of its own for that
 * surface would take the rest of the card over, so it takes only the edited [keys].
 */
internal fun withReturnCodeSurfaces(before: DeckDocument, edited: DeckDocument, slideId: String, stored: NodeSpec, keys: Set<String>): DeckDocument {
    if (!hasReturnCodeSurface(before, slideId, stored.id)) return edited
    val withCard = DocumentThemeResolver.updateNodeInSlide(before, slideId, stored.id) { stored }
    fun surfaceOn(slide: SlideSpec, document: DeckDocument): SurfaceSpec? =
        DocumentThemeResolver.findNode(ZoomNavigation.resolveReprise(slide, document.slides.associateBy { it.id }).nodes, stored.id)?.let(::surfaceOf)
    return edited.copy(
        slides = edited.slides.map { slide ->
            if (slide.reprise != slideId || !slide.changesCodeSurface(stored.id)) return@map slide
            val was = surfaceOn(slide, before) ?: return@map slide
            val now = surfaceOn(slide, withCard) ?: return@map slide
            val own = JsonObject(changedValues(surfaceJson(now), surfaceJson(was)) - keys)
            if (own.isEmpty()) return@map slide
            val patch = JsonMergePatch.composeSetPatch(slide.overrides.getValue(stored.id), JsonMergePatch.nestedPatch(CODE_SURFACE, own))
            slide.copy(overrides = slide.overrides + (stored.id to patch))
        },
    )
}

/**
 * Whether Reset gives a value of the default card back: [node] draws a stored card on [onlyBeat], or on
 * any build when that is `null`.
 */
internal fun hasStoredCodeCard(node: NodeSpec, onlyBeat: Int?): Boolean {
    val states = if (onlyBeat == null) node.eachBuildState() else listOf(JsonMergePatch.resolveNodeAtBeat(node, onlyBeat))
    return states.any { it.code?.surface?.stroke != null }
}

/**
 * Resets the value [key] of the stored card of [node] to that of the default [card], on [onlyBeat], or on
 * every build when that is `null`. A surface that then draws the default card is removed again, but not
 * with [keepCard]: a return slide has values of its own for it, and takes the others from the stored card.
 */
internal fun resetCodeCardValue(
    node: NodeSpec,
    card: SurfaceSpec,
    onlyBeat: Int?,
    key: String,
    anchorBeats: Set<Int>,
    keepCard: Boolean = false,
): NodeSpec {
    fun resetPatch(was: NodeSpec, now: NodeSpec) = codeSurfacePatch(now.code?.surface, was.code?.surface?.let { withValueReset(it, card, key) })
    // Each change of a step plays, so the value goes from every one that sets it, and not only from the last.
    val changes = onlyBeat?.takeIf { it > 0 }?.let { beat -> node.changesAfter(beat - 1).filter { node.builds[it].beat == beat } }.orEmpty()
    val reset = if (changes.size < 2) {
        editBuilds(node, onlyBeat, anchorBeats, ::resetPatch)
    } else {
        changes.filter { it == changes.last() || jsonPathValue((node.builds[it] as Build.Change).set, CODE_SURFACE + key) != null }
            .fold(node) { acc, index ->
                resetPatch(JsonMergePatch.resolveNodeAfterBuild(node, index), JsonMergePatch.resolveNodeAfterBuild(acc, index))
                    ?.let { withChangeEdit(acc, index, it) } ?: acc
            }
    }
    if (reset == node || keepCard) return reset
    val clearSurface = JsonMergePatch.nestedPatch(CODE_SURFACE, JsonNull)
    // From the most to the least to remove. Each is right only when every build still draws the same.
    val shorter = when (onlyBeat) {
        null -> sequenceOf(
            { JsonMergePatch.applyToAllBeats(reset, clearSurface, anchorBeats) },
            { withoutBaseSurface(reset) },
            { withoutLaterChangesOf(reset, CODE_SURFACE + key, anchorBeats) },
        )
        0 -> sequenceOf({ withoutBaseSurface(reset) })
        else -> sequenceOf({ JsonMergePatch.removeFromChanges(reset, CODE_SURFACE, onlyBeat, anchorBeats) })
    }
    return shorter.map { it() }.firstOrNull { drawsTheSameCard(reset, it, card) } ?: reset
}

private fun withValueReset(surface: SurfaceSpec, card: SurfaceSpec, key: String): SurfaceSpec? {
    val default = if (surface.stroke != null) card else SurfaceSpec()
    val reset = when (key) {
        "fill" -> surface.copy(fill = default.fill)
        "stroke" -> surface.copy(stroke = default.stroke)
        "cornerRadius" -> surface.copy(cornerRadius = default.cornerRadius)
        "padding" -> surface.copy(padding = default.padding)
        else -> surface
    }
    // An empty surface draws no card, so the last value takes the surface with it.
    return reset.takeUnless { it == SurfaceSpec() && it != surface }
}

private fun withoutBaseSurface(node: NodeSpec): NodeSpec = node.copy(code = node.code?.copy(surface = null))

private fun withoutLaterChangesOf(node: NodeSpec, keyPath: List<String>, anchorBeats: Set<Int>): NodeSpec =
    node.builds.map { it.beat }.filter { it > 0 }.distinct()
        .fold(node) { acc, beat -> JsonMergePatch.removeFromChanges(acc, keyPath, beat, anchorBeats) }

/**
 * Whether [edited] draws the same as [node] on every step, and after each of several changes on one step,
 * because each of them plays. A stored default [card] is the same as none.
 */
internal fun drawsTheSameCard(node: NodeSpec, edited: NodeSpec, card: SurfaceSpec): Boolean {
    fun drawn(shown: NodeSpec) = shown.copy(builds = emptyList(), code = shown.code?.copy(surface = shownSurfaceOf(shown, card)))
    // The state before the changes of [beat], and then after each of them.
    fun states(spec: NodeSpec, beat: Int): List<NodeSpec> =
        listOf(drawn(JsonMergePatch.resolveNodeAtBeat(spec, (beat - 1).coerceAtLeast(0)))) +
            spec.changesAfter(0).filter { spec.builds[it].beat == beat }.map { drawn(JsonMergePatch.resolveNodeAfterBuild(spec, it)) }
    val beats = (node.builds + edited.builds).mapTo(sortedSetOf(0)) { it.beat }
    return beats.all { beat ->
        val was = states(node, beat)
        val now = states(edited, beat)
        // [edited] can lack a change that has nothing left to do, so changes that draw nothing new do not count.
        if (was.size == now.size) was == now else was.withoutRepeats() == now.withoutRepeats()
    }
}

private fun List<NodeSpec>.withoutRepeats(): List<NodeSpec> = filterIndexed { i, state -> i == 0 || state != this[i - 1] }

/** The patch that turns the code surface [now] into [want], or `null` when they are the same. */
private fun codeSurfacePatch(now: SurfaceSpec?, want: SurfaceSpec?): JsonObject? {
    if (now == want) return null
    val value: JsonElement = when {
        want == null -> JsonNull
        now == null -> surfaceJson(want)
        else -> changedValues(surfaceJson(now), surfaceJson(want))
    }
    return JsonMergePatch.nestedPatch(CODE_SURFACE, value)
}

private fun surfaceJson(surface: SurfaceSpec): JsonObject = Json.encodeToJsonElement(SurfaceSpec.serializer(), surface).jsonObject

/** The merge patch from [now] to [want]: the values that differ, and `null` for those that go. */
private fun changedValues(now: JsonObject, want: JsonObject): JsonObject {
    val changed = LinkedHashMap<String, JsonElement>()
    for (key in now.keys + want.keys) {
        val old = now[key]
        val new = want[key]
        if (old == new) continue
        changed[key] = if (old is JsonObject && new is JsonObject) changedValues(old, new) else new ?: JsonNull
    }
    return JsonObject(changed)
}
