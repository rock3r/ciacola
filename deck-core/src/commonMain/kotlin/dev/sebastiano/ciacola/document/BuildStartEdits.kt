package dev.sebastiano.ciacola.document

/** When a build starts, in Keynote's terms (#147). */
enum class BuildStart(val label: String) {
    /** It opens its own step: it plays on a click. */
    OnClick("On click"),

    /**
     * It starts together with the build before it in the slide's order: it waits for the same as that one, or
     * both wait for nothing and start with their step. Its own delay counts from there. The previous build's
     * delay does not move it.
     */
    WithPrevious("With previous"),

    /**
     * It plays when the build before it ends (`after`), or it opens a step that the step before
     * moves on to by itself (that step's `autoAdvanceMs`).
     */
    AfterPrevious("After previous"),

    /** The first build of step 0: it plays as the slide arrives, so it has no click or previous build. */
    WithSlide("With slide"),
}

/**
 * Reads and sets a build's [BuildStart] on top of steps (`beat`) and `after`.
 *
 * The slide's build order is step by step, then node order (depth first), then each node's own build
 * order, except that a build comes after the one its `after` names; "previous" is the build just before
 * in that order. Setting a start is one document edit:
 * - **On click** opens a new step right after the build's own and moves the build there with every
 *   build after it in its step (its click group), as Keynote does. Later steps shift up through
 *   [DeckStructureEdits.insertBeat]. An `after` that would point across the new step boundary is
 *   cleared. A node's manual delay (`stagger.manual`) goes with the build that it delays.
 * - **With previous** / **After previous** on a build that opens its step merges that step into the
 *   one before ([DeckStructureEdits.deleteBeat], which also merges notes and shifts later steps). After
 *   previous then sets `after` to the previous build: `node#id`, or `node` when it is that node's
 *   last build on the step, giving it a free `bN` id when it needs one. The merged step keeps the
 *   removed step's `autoAdvanceMs`, so the deck still leaves it the way it left the removed step.
 * - **With previous** gives the build the wait of the previous one ([BuildWaits.waits]): the same `after`, or
 *   the build before the previous one in its element, which that one follows by list order. When the previous
 *   build waits for two builds, it is the one that ends last. When it waits for nothing, `after` is cleared.
 *   A manual delay does not count on a build that waits, as with **After previous**.
 *
 * Reading a build that does not open its step:
 * - The previous build is of the same element: **After previous**.
 * - It waits for the same as the previous build, or both wait for nothing: **With previous**.
 * - It waits for something else, the previous build or one further back: **After previous**.
 * - It waits for nothing and the previous build waits: none of these ([startsApart]). It starts with the step,
 *   long before the previous one. Decks can have this, and it stays as it is until the author picks a start.
 *
 * The builds that start with a build go along when it takes **With previous** or **After previous**: those that
 * read **With previous** in a row behind it, and on a merged step all that started on its click. On a build
 * that takes **On click**, the ones behind it move to the new step with it and start on that click.
 *
 * Two builds that play together have no order of their own in the document, so the node order decides. When a
 * build takes **With previous** and its node is earlier on the slide, it reads as **On click** afterwards, and
 * the other build reads as **With previous**. Both still play on the same click. **On click** on the other build
 * separates them again. When both wait for a third build, the first of the two reads as **After previous**.
 *
 * Exits and emphasis merged into step 0 play in the slide's entrance, timed like on any other step.
 * A change cannot join step 0: there it is part of the slide's resting state and never animates.
 * Nothing can wait for a clip playback or particle simulation build, so **After previous** looks past them.
 *
 * A build that opens step N, where step N - 1 has `autoAdvanceMs`, plays by itself when presenting:
 * it reads as **After previous**, with that wait ([autoAdvanceWaitMs]). **On click** then clears step
 * N - 1's `autoAdvanceMs`, and [setAutoAdvanceWait] edits it. No other start writes `autoAdvanceMs`.
 */
object BuildStartEdits {

    /** One build in the slide's order. */
    data class Entry(val nodeId: String, val index: Int, val build: Build)

    /**
     * The slide's builds in order: by step, then node order (depth first), then build order. A build
     * that waits for another one (`after`) comes behind it, also when its node is earlier on the slide.
     */
    fun order(slide: SlideSpec): List<Entry> {
        val entries = ArrayList<Entry>()
        fun visit(nodes: List<NodeSpec>) {
            for (node in nodes) {
                node.builds.forEachIndexed { i, b -> entries += Entry(node.id, i, b) }
                visit(node.children)
            }
        }
        visit(slide.nodes)
        val sorted = entries.sortedBy { it.build.beat }
        if (sorted.none { it.build.after != null }) return sorted
        val nodes = allNodes(slide)
        return sorted.groupBy { it.build.beat }.values.flatMap { behindWhatTheyWaitFor(it, nodes) }
    }

    /** [step], the builds of one step, with each build behind the ones it waits for. A cycle keeps its order. */
    private fun behindWhatTheyWaitFor(step: List<Entry>, nodes: Map<String, NodeSpec>): List<Entry> {
        if (step.none { it.build.after != null }) return step
        val waiting = step.toMutableList()
        val ordered = ArrayList<Entry>(step.size)
        fun isReady(entry: Entry): Boolean {
            val target = entry.build.after?.let { resolveAfter(nodes, it, entry.build.beat) }
            return waiting.none { other ->
                if (other.nodeId == entry.nodeId) other.index < entry.index else target == (other.nodeId to other.index)
            }
        }
        while (waiting.isNotEmpty()) {
            val next = waiting.indexOfFirst(::isReady).coerceAtLeast(0)
            ordered += waiting.removeAt(next)
        }
        return ordered
    }

    /**
     * How [nodeId]'s build [buildIndex] starts. `null` when there is no such build, and when no start describes
     * it ([startsApart]). Pass the [document] of the slide when there is one: its theme can set how long a build
     * takes, and that decides which of two waits ends last.
     */
    fun startOf(slide: SlideSpec, nodeId: String, buildIndex: Int, document: DeckDocument? = null): BuildStart? {
        val order = order(slide)
        val i = order.indexOfFirst { it.nodeId == nodeId && it.index == buildIndex }
        if (i < 0) return null
        return if (autoAdvanceAt(slide, order, i) != null) BuildStart.AfterPrevious else startAt(slide, order, i, document)
    }

    /**
     * Whether [nodeId]'s build [buildIndex] starts with its step although the build before it waits for another
     * one. It plays neither with nor after that one, and it does not open the step, so [startOf] is `null`.
     */
    fun startsApart(slide: SlideSpec, nodeId: String, buildIndex: Int): Boolean {
        val order = order(slide)
        val i = order.indexOfFirst { it.nodeId == nodeId && it.index == buildIndex }
        return i >= 0 && startAt(slide, order, i) == null
    }

    /**
     * How long after the step before comes to rest [nodeId]'s build [buildIndex] starts, when it opens a
     * step that the step before moves on to by itself: that step's `autoAdvanceMs`, plus the build's own
     * `delayMs`, plus [inheritedMs] (the phase and stagger offsets the planner adds on top of that delay).
     * `null` when the build waits for a click or plays with or after another build.
     */
    fun autoAdvanceWaitMs(slide: SlideSpec, nodeId: String, buildIndex: Int, inheritedMs: Int = 0): Int? {
        val order = order(slide)
        val i = order.indexOfFirst { it.nodeId == nodeId && it.index == buildIndex }
        if (i < 0) return null
        val auto = autoAdvanceAt(slide, order, i) ?: return null
        return auto + (order[i].build.delayMs ?: 0) + inheritedMs.coerceAtLeast(0)
    }

    /**
     * Sets [autoAdvanceWaitMs] to [waitMs]: the step before's `autoAdvanceMs` takes the wait beyond the
     * build's own `delayMs` and [inheritedMs]. A wait shorter than those shortens the build's own delay
     * and auto-advances at once; the inherited offsets are never shortened here, so the wait can not go
     * below [inheritedMs]. Does nothing when the build does not open an auto-advanced step.
     */
    fun setAutoAdvanceWait(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        waitMs: Int,
        inheritedMs: Int = 0,
    ): DeckDocument {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return document
        val order = order(slide)
        val i = order.indexOfFirst { it.nodeId == nodeId && it.index == buildIndex }
        if (i < 0 || autoAdvanceAt(slide, order, i) == null) return document
        val wait = (waitMs - inheritedMs.coerceAtLeast(0)).coerceAtLeast(0)
        val ownDelay = order[i].build.delayMs ?: 0
        val withAuto = setStepAutoAdvance(document, slideId, order[i].build.beat - 1, (wait - ownDelay).coerceAtLeast(0))
        return if (wait >= ownDelay) withAuto else updateBuild(withAuto, slideId, nodeId, buildIndex) { it.withDelay(wait) }
    }

    /** The starts [nodeId]'s build [buildIndex] can take, current one included. */
    fun available(slide: SlideSpec, nodeId: String, buildIndex: Int, document: DeckDocument? = null): Set<BuildStart> {
        val order = order(slide)
        val i = order.indexOfFirst { it.nodeId == nodeId && it.index == buildIndex }
        if (i < 0) return emptySet()
        val target = order[i]
        // A previous build behind empty steps is out of reach: joining it would drop those clicks.
        val prev = order.getOrNull(i - 1)?.takeIf { it.build.beat >= target.build.beat - 1 }
        val current = startAt(slide, order, i, document)
        if (current == BuildStart.WithSlide) return setOf(BuildStart.WithSlide)
        // Step 0 plays the slide's entrance, where a change is the slide's resting state and never animates.
        val landsOnStepZero = target.build.beat == 0 || (target.build.beat == 1 && prev?.build?.beat == 0)
        val autoAdvanced = autoAdvanceAt(slide, order, i) != null
        // An auto-advanced step opener shows After previous; it stays selectable as the current start.
        if (target.build is Build.Change && landsOnStepZero) {
            return setOfNotNull(BuildStart.OnClick, if (autoAdvanced) BuildStart.AfterPrevious else current)
        }
        return buildSet {
            add(BuildStart.OnClick)
            // Builds of one node on one step always play one after another, so "with" needs another node.
            if (prev != null && prev.nodeId != target.nodeId) add(BuildStart.WithPrevious)
            val canWait = prev != null && waitedFor(order, i) != null
            if (canWait || autoAdvanced || current == BuildStart.AfterPrevious) add(BuildStart.AfterPrevious)
        }
    }

    /** Gives the build [start]. [specimens] is for the specimen tracks on the steps that move ([DeckStructureEdits.insertBeat]). */
    fun setStart(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        start: BuildStart,
        specimens: DeckSpecimenRegistry,
    ): DeckDocument = setStartLocating(document, slideId, nodeId, buildIndex, start, specimens).first

    /** [setStart], with the build's index in its node afterwards (a merged step reorders the node's builds). */
    fun setStartLocating(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        start: BuildStart,
        specimens: DeckSpecimenRegistry,
    ): Pair<DeckDocument, Int> {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return document to buildIndex
        val order = order(slide)
        val i = order.indexOfFirst { it.nodeId == nodeId && it.index == buildIndex }
        if (i < 0 || start !in available(slide, nodeId, buildIndex, document)) return document to buildIndex
        val target = order[i]
        val auto = autoAdvanceAt(slide, order, i)
        if (auto != null && start == BuildStart.OnClick) {
            // The build already opens its step: waiting for a click only turns off the step before's auto-advance.
            return setStepAutoAdvance(document, slideId, target.build.beat - 1, null) to buildIndex
        }
        if ((if (auto != null) BuildStart.AfterPrevious else startAt(slide, order, i, document)) == start) return document to buildIndex
        val prev = if (start == BuildStart.AfterPrevious) waitedFor(order, i) else order.getOrNull(i - 1)
        return when (start) {
            BuildStart.OnClick -> splitOff(document, slide, order, i, specimens) to buildIndex
            BuildStart.WithPrevious, BuildStart.AfterPrevious -> {
                val opensStep = prev == null || prev.build.beat != target.build.beat
                val beat = target.build.beat
                val nodes = allNodes(slide)
                fun landed(entry: Entry): Int =
                    if (opensStep) indexAfterMerge(nodes.getValue(entry.nodeId).builds, entry.index, beat) else entry.index
                // The merged step moves on the way the removed one did: deleteBeat takes care of it.
                val doc = if (opensStep) DeckStructureEdits.deleteBeat(document, slideId, beat, specimens) else document
                val targetIndex = landed(target)
                val landedNodes = allNodes(doc.slides.first { it.id == slideId })
                val targetBeat = landedNodes.getValue(nodeId).builds[targetIndex].beat
                val previous = prev?.let { BuildWaits.Place(it.nodeId, landed(it)) }
                    ?.takeIf { landedNodes[it.nodeId]?.builds?.getOrNull(it.index)?.beat == targetBeat }
                // Its code change can be part of a later one now ([MergedCodeChanges]), which has its place and its waits.
                val previousIsGone = prev != null && opensStep &&
                    isRemovedByMerge(nodes.getValue(prev.nodeId).builds, prev.index, beat)
                val wait = when {
                    // Playback and simulation builds are not on the step's timeline, so they never wait.
                    previous == null || !target.build.playsOnStep -> null
                    start == BuildStart.AfterPrevious && !previousIsGone -> BuildWaits.Wait(previous, null)
                    else -> BuildWaits(doc, slideId).let { it.lastEnding(it.waits(previous)) }
                }
                val (withId, after) = when {
                    wait == null -> doc to null
                    wait.after != null -> doc to wait.after
                    else -> afterRef(doc, slideId, wait.place.nodeId, wait.place.index)
                }
                val result = companions(document, slide, order, i, wholeStep = opensStep, waits = wait != null)
                    .fold(setAfter(withId, slideId, nodeId, targetIndex, after)) { edited, companion ->
                        setAfter(edited, slideId, companion.nodeId, landed(companion), after)
                    }
                // A manual delay that `after` kept from counting must not start to count. A merged step has
                // other step numbers, but the build that opened it waited for nothing.
                (if (opensStep) result else ManualStarts.withoutRevived(document, result, slideId)) to targetIndex
            }
            BuildStart.WithSlide -> document to buildIndex
        }
    }

    /** Step N - 1's `autoAdvanceMs` when `order[i]` opens step N (`>= 1`), else `null`. */
    private fun autoAdvanceAt(slide: SlideSpec, order: List<Entry>, i: Int): Int? {
        if (!opensStep(order, i)) return null
        return slide.beats.getOrNull(order[i].build.beat - 1)?.autoAdvanceMs
    }

    private fun setStepAutoAdvance(document: DeckDocument, slideId: String, beat: Int, autoAdvanceMs: Int?) =
        DeckStructureEdits.updateSlide(document, slideId) { s ->
            if (beat !in s.beats.indices || s.beats[beat].autoAdvanceMs == autoAdvanceMs) {
                s
            } else {
                s.copy(beats = s.beats.toMutableList().apply { this[beat] = this[beat].copy(autoAdvanceMs = autoAdvanceMs) })
            }
        }

    private fun Build.withDelay(ms: Int): Build = when (this) {
        is Build.Enter -> copy(delayMs = ms)
        is Build.Exit -> copy(delayMs = ms)
        is Build.Emphasis -> copy(delayMs = ms)
        is Build.Change -> copy(delayMs = ms)
        is Build.Sim -> copy(delayMs = ms)
        is Build.Playback -> this
    }

    private fun opensStep(order: List<Entry>, i: Int): Boolean = order.getOrNull(i - 1)?.build?.beat != order[i].build.beat

    /** The start of `order[i]` without auto-advance, or `null` when none describes it ([startsApart]). */
    private fun startAt(slide: SlideSpec, order: List<Entry>, i: Int, document: DeckDocument? = null): BuildStart? {
        val target = order[i]
        if (opensStep(order, i)) return if (target.build.beat == 0) BuildStart.WithSlide else BuildStart.OnClick
        val prev = order[i - 1]
        if (prev.nodeId == target.nodeId) return BuildStart.AfterPrevious
        // Not on the step's timeline, so it can not wait.
        if (!target.build.playsOn(target.build.beat)) return BuildStart.WithPrevious
        val waits = if (document != null) BuildWaits(document, slide.id) else BuildWaits(slide)
        return when {
            waits.waitsLike(target.place, prev.place) -> BuildStart.WithPrevious
            waits.waits(target.place).isNotEmpty() -> BuildStart.AfterPrevious
            else -> null
        }
    }

    private val Entry.place: BuildWaits.Place get() = BuildWaits.Place(nodeId, index)

    /**
     * The builds that start with `order[i]` and get its new wait: the ones in a row behind it, or with
     * [wholeStep] all of its step. When the new start has no wait ([waits] is `false`), only those that wait now.
     */
    private fun companions(
        document: DeckDocument,
        slide: SlideSpec,
        order: List<Entry>,
        i: Int,
        wholeStep: Boolean,
        waits: Boolean,
    ): List<Entry> {
        val target = order[i]
        val now = BuildWaits(document, slide.id)
        val behind = order.drop(i + 1)
            .takeWhile { it.build.beat == target.build.beat }
            .filter { it.build.playsOn(it.build.beat) }
        fun startsWithTarget(entry: Entry) = now.waitsLike(entry.place, target.place)
        val together = if (wholeStep) behind.filter(::startsWithTarget) else behind.takeWhile(::startsWithTarget)
        return if (waits) together else together.filter { now.waits(it.place).isNotEmpty() }
    }

    /**
     * The build `order[i]` waits for as "After previous": the last one before it, on the step of the
     * previous build, that can be waited for.
     */
    private fun waitedFor(order: List<Entry>, i: Int): Entry? {
        val beat = order.getOrNull(i - 1)?.build?.beat ?: return null
        return order.subList(0, i).lastOrNull { it.build.beat == beat && it.build.playsOnStep }
    }

    /** Clip playback and particle simulation builds have no start and end on the step's timeline. */
    private val Build.playsOnStep: Boolean get() = this !is Build.Playback && this !is Build.Sim

    /** Moves `order[i]` and the builds after it on its step to a new step right after it. */
    private fun splitOff(document: DeckDocument, slide: SlideSpec, order: List<Entry>, i: Int, specimens: DeckSpecimenRegistry): DeckDocument {
        val beat = order[i].build.beat
        val group = order.drop(i).takeWhile { it.build.beat == beat }
        val moved = group.map { it.nodeId to it.index }.toSet()
        val target = order[i].nodeId to order[i].index
        val nodes = allNodes(slide)
        fun crossesBoundary(nodeId: String, index: Int, build: Build): Boolean {
            val ref = resolveAfter(nodes, build.after ?: return false, beat) ?: return false
            return (nodeId to index in moved) != (ref in moved)
        }
        fun losesAfter(nodeId: String, index: Int, build: Build) = nodeId to index == target || crossesBoundary(nodeId, index, build)

        // A manual delay is stored per node and step, and only delays the node's first build there. It
        // leaves the step with that build. One that `after` kept from counting must not start to count.
        val manual = slide.beats.getOrNull(beat)?.stagger?.manual.orEmpty()
        val leaving = group.map { nodes.getValue(it.nodeId) }.distinctBy { it.id }.filter { node ->
            val staying = node.builds.filterIndexed { idx, b -> node.id to idx !in moved && b.playsOnStep }
            node.id in manual && !SegmentPlanner.hasBuildOn(node.copy(builds = staying), beat, slide.beats.lastIndex)
        }.map { it.id }.toSet()
        val arriving = manual.filterKeys { id ->
            val first = group.firstOrNull { it.nodeId == id && it.build.playsOnStep }
            id in leaving && first != null && (first.build.after == null || !losesAfter(id, first.index, first.build))
        }
        // The builds that move keep the timing of their step: they still start one after another, in the same phases.
        val splitStep = slide.beats.getOrNull(beat)
        val movedStagger = splitStep?.stagger?.copy(manual = arriving)?.takeIf { it != Stagger() }
        // The new step ends where the split one did, so it takes over its auto-advance; the split step
        // now waits for the click.
        val inserted = DeckStructureEdits.insertBeat(document, slide.id, beat + 1, specimens).let { doc ->
            val auto = slide.beats.getOrNull(beat)?.autoAdvanceMs ?: return@let doc
            setStepAutoAdvance(setStepAutoAdvance(doc, slide.id, beat + 1, auto), slide.id, beat, null)
        }
        return DeckStructureEdits.updateSlide(inserted, slide.id) { s ->
            val beats = s.beats.mapIndexed { index, spec ->
                when {
                    index == beat -> spec.withoutManualDelays(leaving)
                    index == beat + 1 -> spec.copy(phases = splitStep?.phases, stagger = movedStagger)
                    else -> spec
                }
            }
            s.copy(beats = beats, nodes = s.nodes.map { n ->
                rewrite(n) { node ->
                    node.copy(builds = node.builds.mapIndexed { idx, b ->
                        val key = node.id to idx
                        // insertBeat shifted later steps; this build's original is at the same index.
                        val original = nodes.getValue(node.id).builds[idx]
                        var next = if (key in moved) b.withBeat(beat + 1) else b
                        if (original.beat == beat && losesAfter(node.id, idx, original)) next = next.withAfter(null)
                        next
                    })
                }
            })
        }
    }

    /** The build an `after` on [beat] points at: `node#id`, or the node's last build on [beat] that can be waited for. */
    private fun resolveAfter(nodes: Map<String, NodeSpec>, after: String, beat: Int): Pair<String, Int>? {
        val nodeId = after.substringBefore('#')
        val builds = nodes[nodeId]?.builds ?: return null
        val index = if ('#' in after) {
            val id = after.substringAfter('#')
            builds.indexOfFirst { it.id == id && it.beat == beat && it.playsOnStep }
        } else {
            builds.indexOfLast { it.beat == beat && it.playsOnStep }
        }
        return if (index >= 0) nodeId to index else null
    }

    /**
     * [reordered], which is [before] with the builds of [nodeId] in another order, where each build of the
     * node that now waits for itself loses its `after`. A loop that [before] has stays. [originalIndices]
     * gives the index in [before] of each build.
     */
    internal fun withoutNewLoops(before: SlideSpec, reordered: SlideSpec, nodeId: String, originalIndices: List<Int>): SlideSpec {
        val nodesBefore = allNodes(before)
        return originalIndices.foldIndexed(reordered) { index, slide, originalIndex ->
            if (!waitsForItself(allNodes(slide), nodeId, index) || waitsForItself(nodesBefore, nodeId, originalIndex)) {
                return@foldIndexed slide
            }
            slide.copy(nodes = slide.nodes.map { root ->
                rewrite(root) { node ->
                    if (node.id != nodeId) node else node.copy(builds = node.builds.mapIndexed { i, b -> if (i == index) b.withAfter(null) else b })
                }
            })
        }
    }

    /** Whether the `after` of [nodeId]'s build [index] leads back to that build. Builds of one node wait for the one before. */
    private fun waitsForItself(nodes: Map<String, NodeSpec>, nodeId: String, index: Int): Boolean {
        val beat = nodes.getValue(nodeId).builds[index].beat
        fun waitedFor(id: String, i: Int) = nodes.getValue(id).builds[i].after?.let { resolveAfter(nodes, it, beat) }
        val waiting = ArrayDeque(listOfNotNull(waitedFor(nodeId, index)))
        val seen = HashSet<Pair<String, Int>>()
        while (waiting.isNotEmpty()) {
            val next = waiting.removeLast()
            if (next == nodeId to index) return true
            if (!seen.add(next)) continue
            val (id, i) = next
            waitedFor(id, i)?.let { waiting += it }
            val previous = nodes.getValue(id).builds.subList(0, i).indexOfLast { it.beat == beat }
            if (previous >= 0) waiting += id to previous
        }
        return false
    }

    /** `node#id` (or `node` for its last build on the step) for [nodeId]'s build [index], with an id given if needed. */
    private fun afterRef(document: DeckDocument, slideId: String, nodeId: String, index: Int): Pair<DeckDocument, String> {
        val slide = document.slides.first { it.id == slideId }
        val builds = allNodes(slide).getValue(nodeId).builds
        val build = builds[index]
        build.id?.let { return document to "$nodeId#$it" }
        if (builds.indexOfLast { it.beat == build.beat } == index) return document to nodeId
        val used = builds.mapNotNull { it.id }.toSet()
        val id = generateSequence(1) { it + 1 }.map { "b$it" }.first { it !in used }
        return updateBuild(document, slideId, nodeId, index) { it.withId(id) } to "$nodeId#$id"
    }

    private fun setAfter(document: DeckDocument, slideId: String, nodeId: String, index: Int, after: String?) =
        updateBuild(document, slideId, nodeId, index) { it.withAfter(after) }

    private fun updateBuild(document: DeckDocument, slideId: String, nodeId: String, index: Int, transform: (Build) -> Build) =
        DeckStructureEdits.updateSlide(document, slideId) { s ->
            s.copy(nodes = s.nodes.map { n ->
                rewrite(n) { node ->
                    if (node.id != nodeId) node else node.copy(builds = node.builds.mapIndexed { i, b -> if (i == index) transform(b) else b })
                }
            })
        }

    /**
     * Where build [index] of [builds] lands when [DeckStructureEdits.deleteBeat] merges step [beat] into
     * `beat - 1`: earlier steps first, then `beat - 1`'s builds, then the merged ones, then later steps,
     * each keeping its order. Two code changes that meet on `beat - 1` become one ([MergedCodeChanges.indexAfterFold]).
     */
    private fun indexAfterMerge(builds: List<Build>, index: Int, beat: Int): Int =
        MergedCodeChanges.indexAfterFold(merged(builds, beat), beat - 1, mergedIndex(builds, index, beat))

    /** Whether build [index] of [builds] goes in that merge, because a later change replaces the code it sets. */
    private fun isRemovedByMerge(builds: List<Build>, index: Int, beat: Int): Boolean =
        MergedCodeChanges.removes(merged(builds, beat), beat - 1, mergedIndex(builds, index, beat))

    /** [builds] on their steps and in their order after the merge, before the code changes become one. */
    private fun merged(builds: List<Build>, beat: Int): List<Build> =
        builds.indices.sortedBy { mergedIndex(builds, it, beat) }.map { i -> builds[i].let { if (it.beat >= beat) it.withBeat(it.beat - 1) else it } }

    private fun mergedIndex(builds: List<Build>, index: Int, beat: Int): Int {
        fun bucket(b: Build) = when {
            b.beat < beat - 1 -> 0
            b.beat == beat - 1 -> 1
            b.beat == beat -> 2
            else -> 3
        }
        val own = bucket(builds[index])
        return builds.count { bucket(it) < own } + builds.withIndex().count { (i, b) -> i < index && bucket(b) == own }
    }

    private fun allNodes(slide: SlideSpec): Map<String, NodeSpec> {
        val map = LinkedHashMap<String, NodeSpec>()
        fun visit(nodes: List<NodeSpec>) {
            for (n in nodes) {
                map[n.id] = n
                visit(n.children)
            }
        }
        visit(slide.nodes)
        return map
    }

    private fun rewrite(node: NodeSpec, transform: (NodeSpec) -> NodeSpec): NodeSpec {
        val updated = transform(node)
        return updated.withChildren(updated.children.map { rewrite(it, transform) })
    }
}
