package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomNavigation

/** Works out which other slides of [document] each slide shows. */
internal class ShownSlides(private val document: DeckDocument) {
    private val slidesById: Map<String, SlideSpec> = document.slides.associateBy { it.id }
    private val statesCache = HashMap<String, List<NodeSpec>?>()

    /**
     * [slide], then every slide it shows: the slide it reprises and the targets of its zoom
     * thumbnails, and in turn the slides those show.
     *
     * Zoom targets come from every state in [statesOf]. When a slide's states cannot be resolved,
     * it may show any slide, so every slide of the deck is in the list.
     */
    fun of(slide: SlideSpec): List<SlideSpec> {
        val shown = LinkedHashMap<String, SlideSpec>()
        val queue = ArrayDeque(listOf(slide))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (shown.putIfAbsent(next.id, next) != null) continue
            next.reprise?.let { slidesById[it] }?.let(queue::add)
            val states = statesOf(next)
            if (states == null) {
                document.slides.forEach { shown.putIfAbsent(it.id, it) }
                break
            }
            states.forEach { node -> node.zoom?.target?.let { slidesById[it] }?.let(queue::add) }
        }
        return shown.values.toList()
    }

    /**
     * Every node [slide] can draw, in every state, flattened: the authored nodes, each node after
     * each of its `change` builds (resolved with the renderer's [JsonMergePatch.resolveNodeAfterBuild]),
     * and, for a reprise, the nodes as [ZoomNavigation.resolveReprise] resolves them (the hub settled
     * on its last beat, with the reprise's `overrides` merged on). `null` when a state does not
     * resolve.
     *
     * Of the references that feed a key, only node fields can change between states: zoom targets
     * and specimen refs come from here. A palette is a slide field, which no build or override
     * touches. Loop ids start with a shown slide id or a specimen ref, and font names are read from
     * the slide JSON, which holds every build patch and override.
     */
    fun statesOf(slide: SlideSpec): List<NodeSpec>? = statesCache.getOrPut(slide.id) {
        try {
            val out = ArrayList<NodeSpec>()
            fun walk(raw: NodeSpec) {
                out += allNodes(listOf(raw))
                raw.builds.forEachIndexed { index, build ->
                    if (build is Build.Change) out += allNodes(listOf(JsonMergePatch.resolveNodeAfterBuild(raw, index)))
                }
                raw.children.forEach(::walk)
            }
            slide.nodes.forEach(::walk)
            if (slide.reprise != null) ZoomNavigation.resolveReprise(slide, slidesById).nodes.forEach(::walk)
            out
        } catch (_: Exception) {
            null
        }
    }
}
