package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeBuilds
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.json.JsonElement

/**
 * Which effects the effect browser offers disabled for an element: an effect that drives a variable
 * font axis is disabled unless every face the element's text draws in declares that axis. The faces
 * come from [catalog], which reads the same shared font resolver the renderer uses.
 */
internal object EffectAvailability {

    /**
     * Why [decl] cannot play on [node] under [themeName], or `null` when it can. [args] are the arguments of
     * an existing build, which can name another axis than the default one. See
     * [AxisEffects.unavailableReason] for a [lenient] answer.
     */
    fun unavailableReason(
        doc: DeckDocument,
        themeName: String?,
        node: NodeSpec?,
        decl: BuildEffectDeclaration,
        catalog: FontAxisCatalog,
        args: Map<String, JsonElement>? = null,
        lenient: Boolean = false,
    ): String? {
        if (decl.id !in AxisEffects.IDS) return null
        val theme = doc.themes[themeName ?: doc.defaultTheme] ?: doc.themes.values.firstOrNull()
        val faces = node?.let { AxisEffects.textFaces(it, theme) }.orEmpty()
        return AxisEffects.unavailableReason(decl.id, faces, catalog, args, lenient)
    }

    /**
     * [node] as a new build added at [beat] sees it: with every `change` up to and including that beat
     * applied, since a new build goes after the builds already on its beat.
     */
    fun nodeAtBeat(node: NodeSpec, beat: Int): NodeSpec = JsonMergePatch.resolveNodeAtBeat(node, beat)

    /**
     * [node] as the effect picker of build [buildIndex] must check it. An effect build plays on the
     * element as [DocumentTimelineAxisEdits.nodeAtBuild] resolves it. A Change build is different:
     * picking an effect replaces the Change and drops its patch, so the new effect plays on the
     * element as it is before the build (#486). A Change to a variable font must not enable an axis
     * effect that the static font before it cannot play, and the reverse.
     */
    fun nodeForPicker(node: NodeSpec, buildIndex: Int): NodeSpec = runCatching {
        if (node.builds.getOrNull(buildIndex) is Build.Change) {
            JsonMergePatch.resolveNodeBeforeBuild(node, buildIndex)
        } else {
            DocumentTimelineAxisEdits.nodeAtBuild(node, buildIndex)
        }
    }.getOrDefault(node) // A change that does not decode is a load error with its own message.

    /**
     * Whether an effect picked for build [buildIndex] of [node] plays on a glass loupe. An effect picked for a
     * Change build replaces it, so a mode that this Change sets does not count.
     */
    fun playsOnGlassLoupe(node: NodeSpec, buildIndex: Int): Boolean {
        val build = node.builds.getOrNull(buildIndex) ?: return false
        val shown = if (build is Build.Change) node.copy(builds = node.builds.filterIndexed { i, _ -> i != buildIndex }) else node
        return LoupeBuilds.isGlassDuring(shown, build.beat)
    }

    /** [unavailableReason] for every axis effect of [effects], so a picker looks each one up once. */
    fun reasons(
        doc: DeckDocument,
        themeName: String?,
        node: NodeSpec?,
        effects: List<BuildEffectDeclaration>,
        catalog: FontAxisCatalog,
    ): Map<String, String> = buildMap {
        for (decl in effects) {
            unavailableReason(doc, themeName, node, decl, catalog)?.let { put(decl.id, it) }
        }
    }
}
