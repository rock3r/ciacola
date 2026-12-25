package dev.sebastiano.ciacola.document

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal expect fun identityHashCode(value: Any): Int

/**
 * RFC 7386 JSON Merge Patch implementation and memoized beat-state resolution helpers for
 * [NodeSpec] and [SlideSpec].
 *
 * Rules:
 * - Objects merge key by key; arrays and primitives replace wholesale.
 * - `null` removes the key from the target object (restoring format/code default, never falling
 *   back to base or an earlier `set`).
 * - Resolution runs on [JsonObject] and decodes the resulting node strictly as [NodeSpec], with
 *   bounded thread-safe LRU memoization so 60fps rendering never repeats JSON round-trips.
 */
object JsonMergePatch {

    private const val MAX_NODE_IDENTITY_ENTRIES: Int = 2_048
    private const val MAX_NODE_STRUCTURAL_ENTRIES: Int = 512
    private const val MAX_SLIDE_IDENTITY_ENTRIES: Int = 512
    private const val MAX_SLIDE_STRUCTURAL_ENTRIES: Int = 128
    private const val MAX_AUX_ENTRIES: Int = 1_024
    private const val MAX_STRUCTURAL_HASH_ENTRIES: Int = 4_096

    private val PADDING_SHORTHANDS: Map<String, List<String>> = mapOf(
        "horizontal" to listOf("left", "right"),
        "vertical" to listOf("top", "bottom"),
    )

    /** The [IdentityIntKey] index under which [structuralHashCache] stores a value's hash. */
    private const val STRUCTURAL_HASH_INDEX: Int = -1

    private class IdentityIntKey(val ref: Any, val index: Int) {
        private val hash: Int = 31 * identityHashCode(ref) + index

        override fun equals(other: Any?): Boolean =
            other is IdentityIntKey && ref === other.ref && index == other.index

        override fun hashCode(): Int = hash
    }

    private val statsLock = Any()
    private var cacheHitCount: Long = 0L
    private var cacheMissCount: Long = 0L
    private var jsonRoundTripCount: Long = 0L

    private val nodeAtBeatIdentityCache = BoundedLruCache<IdentityIntKey, NodeSpec>(MAX_NODE_IDENTITY_ENTRIES)
    private val nodeAtBeatStructuralCache = BoundedLruCache<StructuralIntKey<NodeSpec>, NodeSpec>(MAX_NODE_STRUCTURAL_ENTRIES)
    private val slideAtBeatIdentityCache = BoundedLruCache<IdentityIntKey, List<NodeSpec>>(MAX_SLIDE_IDENTITY_ENTRIES)
    private val slideAtBeatStructuralCache = BoundedLruCache<StructuralIntKey<SlideSpec>, List<NodeSpec>>(MAX_SLIDE_STRUCTURAL_ENTRIES)
    private val nodeJsonAtBeatCache = BoundedLruCache<IdentityIntKey, JsonObject>(MAX_AUX_ENTRIES)
    private val nodeBeforeBuildCache = BoundedLruCache<IdentityIntKey, NodeSpec>(MAX_AUX_ENTRIES)
    private val nodeAfterBuildCache = BoundedLruCache<IdentityIntKey, NodeSpec>(MAX_AUX_ENTRIES)

    // The structural hash of each node or slide instance, so resolving one instance at several beats
    // walks its whole graph once instead of once per beat.
    private val structuralHashCache = BoundedLruCache<IdentityIntKey, Int>(MAX_STRUCTURAL_HASH_ENTRIES)

    private fun <T : Any> structuralKey(value: T, index: Int): StructuralIntKey<T> {
        val idKey = IdentityIntKey(value, STRUCTURAL_HASH_INDEX)
        val valueHash = structuralHashCache.get(idKey) ?: value.hashCode().also { structuralHashCache.put(idKey, it) }
        return StructuralIntKey(value, index, valueHash)
    }

    internal data class ResolutionCacheStats(
        val hits: Long,
        val misses: Long,
        val jsonRoundTrips: Long,
    )

    internal fun cacheStatsForTesting(): ResolutionCacheStats = withDocumentLock(statsLock) {
        ResolutionCacheStats(
            hits = cacheHitCount,
            misses = cacheMissCount,
            jsonRoundTrips = jsonRoundTripCount,
        )
    }

    internal fun clearCachesForTesting() {
        nodeAtBeatIdentityCache.clear()
        nodeAtBeatStructuralCache.clear()
        slideAtBeatIdentityCache.clear()
        slideAtBeatStructuralCache.clear()
        nodeJsonAtBeatCache.clear()
        nodeBeforeBuildCache.clear()
        nodeAfterBuildCache.clear()
        structuralHashCache.clear()
        withDocumentLock(statsLock) {
            cacheHitCount = 0L
            cacheMissCount = 0L
            jsonRoundTripCount = 0L
        }
    }

    private fun recordHit() = withDocumentLock(statsLock) { cacheHitCount++ }
    private fun recordMiss(roundTrip: Boolean) = withDocumentLock(statsLock) {
        cacheMissCount++
        if (roundTrip) jsonRoundTripCount++
    }

    @OptIn(ExperimentalSerializationApi::class)
    internal val strictJson: Json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = false
        explicitNulls = false
        isLenient = false
        allowSpecialFloatingPointValues = false
    }

    /**
     * Applies RFC 7386 Merge Patch [patch] to [target].
     *
     * When [patch] is not a [JsonObject], returns [patch] directly.
     * When [patch] is a [JsonObject], recursively merges keys and deletes any member mapped to
     * [JsonNull].
     */
    fun apply(target: JsonElement, patch: JsonElement): JsonElement {
        if (patch !is JsonObject) return patch
        val base = if (target is JsonObject) target else JsonObject(emptyMap())
        val result = LinkedHashMap<String, JsonElement>(base.size + patch.size)
        result.putAll(base)
        for ((key, value) in patch) {
            if (value is JsonNull) {
                result.remove(key)
            } else {
                val existing = result[key]
                result[key] = if (existing is JsonObject && value is JsonObject) {
                    apply(paddingAsSides(key, existing), paddingAsSides(key, value))
                } else if (value is JsonObject) {
                    // Strip nulls inside a newly introduced sub-object per RFC 7386.
                    apply(JsonObject(emptyMap()), paddingAsSides(key, value))
                } else {
                    value
                }
            }
        }
        return JsonObject(result)
    }

    /**
     * The [value] of a `padding` [key], a state or a patch, with `horizontal` and `vertical` replaced by
     * the sides they stand for. A side wins over the shorthand when both are there, so a merge compares
     * sides only: else a shorthand changes nothing over a side, and a removed side falls back to an older
     * shorthand. The value of any other key stays as it is.
     */
    private fun paddingAsSides(key: String, value: JsonObject): JsonObject {
        if (key != "padding" || PADDING_SHORTHANDS.keys.none { it in value }) return value
        val result = LinkedHashMap<String, JsonElement>(value)
        for ((shorthand, sides) in PADDING_SHORTHANDS) {
            val both = result.remove(shorthand) ?: continue
            for (side in sides) {
                if (value[side] == null || value[side] is JsonNull) result[side] = both
            }
        }
        return JsonObject(result)
    }

    /**
     * Merges [patch] onto an existing RFC 7386 `set` patch object while **preserving** explicit
     * [JsonNull] entries (since `null` inside `set` is the stored removal marker, distinct from
     * an absent key).
     */
    fun composeSetPatch(
        existingSet: JsonObject,
        deltaPatch: JsonObject,
        priorState: JsonObject? = null,
    ): JsonObject = composeSetPatchRecursive(
        existingSet = existingSet,
        deltaPatch = deltaPatch,
        priorState = priorState,
        rootPriorState = null,
        path = emptyList(),
    )

    private fun composeSetPatchRecursive(
        existingSet: JsonObject,
        deltaPatch: JsonObject,
        priorState: JsonObject?,
        rootPriorState: JsonObject?,
        path: List<String>,
    ): JsonObject {
        val result = LinkedHashMap<String, JsonElement>(existingSet.size + deltaPatch.size)
        result.putAll(existingSet)
        for ((key, value) in deltaPatch) {
            val prev = result[key]
            val childPath = path + key
            result[key] = when {
                prev is JsonObject && value is JsonObject -> composeSetPatchRecursive(
                    existingSet = paddingAsSides(key, prev),
                    deltaPatch = paddingAsSides(key, value),
                    priorState = priorState?.get(key) as? JsonObject,
                    rootPriorState = rootPriorState,
                    path = childPath,
                )
                prev is JsonNull && value is JsonObject -> {
                    if (!hasNonNullLeaf(value)) {
                        JsonNull
                    } else {
                        val priorObj = priorState?.get(key) as? JsonObject
                        if (priorObj != null) {
                            val expanded = composeSetPatchRecursive(
                                existingSet = expandNullResetExcluding(priorObj, value),
                                deltaPatch = value,
                                priorState = priorObj,
                                rootPriorState = null,
                                path = childPath,
                            )
                            val valid = rootPriorState == null ||
                                canDecodeNodeJson(apply(rootPriorState, nestedPatch(childPath, expanded)).jsonObject)
                            if (valid) expanded else value
                        } else {
                            value
                        }
                    }
                }
                else -> value
            }
        }
        return JsonObject(result)
    }

    /**
     * Removes every leaf key present in [keysToStrip] from [setPatch], pruning any nested objects
     * that become empty as a result. When [setPatch] holds a whole-object [JsonNull] reset and
     * [keysToStrip] only updates nested subkeys, expands the reset against [priorState] so
     * untouched sibling keys stay reset instead of re-inheriting ancestor values.
     */
    fun stripKeysFromSet(
        setPatch: JsonObject,
        keysToStrip: JsonObject,
        priorState: JsonObject? = null,
    ): JsonObject = stripKeysFromSetRecursive(
        setPatch = setPatch,
        keysToStrip = keysToStrip,
        priorState = priorState,
        rootPriorState = null,
        path = emptyList(),
    )

    private fun stripKeysFromSetRecursive(
        setPatch: JsonObject,
        keysToStrip: JsonObject,
        priorState: JsonObject?,
        rootPriorState: JsonObject?,
        path: List<String>,
    ): JsonObject {
        val result = LinkedHashMap<String, JsonElement>(setPatch.size)
        for ((key, existingValue) in setPatch) {
            val stripValue = keysToStrip[key]
            val childPath = path + key
            when {
                stripValue == null -> result[key] = existingValue
                stripValue is JsonObject && existingValue is JsonObject -> {
                    val pruned = stripKeysFromSetRecursive(
                        setPatch = paddingAsSides(key, existingValue),
                        keysToStrip = paddingAsSides(key, stripValue),
                        priorState = priorState?.get(key) as? JsonObject,
                        rootPriorState = rootPriorState,
                        path = childPath,
                    )
                    if (pruned.isNotEmpty()) {
                        result[key] = pruned
                    }
                }
                stripValue is JsonObject && existingValue is JsonNull -> {
                    if (!hasNonNullLeaf(stripValue)) {
                        result[key] = JsonNull
                    } else {
                        val priorObj = priorState?.get(key) as? JsonObject
                        if (priorObj != null) {
                            val expanded = expandNullResetExcluding(paddingAsSides(key, priorObj), paddingAsSides(key, stripValue))
                            if (expanded.isNotEmpty()) {
                                val valid = rootPriorState == null ||
                                    canDecodeNodeJson(apply(rootPriorState, nestedPatch(childPath, expanded)).jsonObject)
                                result[key] = if (valid) expanded else JsonNull
                            }
                        }
                    }
                }
                else -> Unit // Leaf overridden across all beats -> drop from this beat's set.
            }
        }
        return JsonObject(result)
    }

    private fun hasNonNullLeaf(obj: JsonObject): Boolean = obj.values.any { v ->
        when (v) {
            is JsonNull -> false
            is JsonObject -> hasNonNullLeaf(v)
            else -> true
        }
    }

    private fun expandNullResetExcluding(priorObj: JsonObject, excluded: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        for ((k, priorVal) in priorObj) {
            val exVal = excluded[k]
            when {
                exVal == null || exVal is JsonNull -> out[k] = JsonNull
                exVal is JsonObject && priorVal is JsonObject -> {
                    val nested = expandNullResetExcluding(priorVal, exVal)
                    if (nested.isNotEmpty()) out[k] = nested
                }
                else -> Unit // Concrete leaf in excluded inherits from ancestor instead of resetting.
            }
        }
        return JsonObject(out)
    }

    private fun canDecodeNodeJson(json: JsonObject): Boolean =
        runCatching { strictJson.decodeFromJsonElement(NodeSpec.serializer(), json) }.isSuccess

    /**
     * Resolves all top-level (and nested container) nodes of [slide] at [beat], memoized in a
     * bounded LRU cache keyed by `(slide identity/value, beat)`.
     */
    fun resolveSlideNodesAtBeat(slide: SlideSpec, beat: Int): List<NodeSpec> {
        if (slide.nodes.isEmpty()) return emptyList()
        val idKey = IdentityIntKey(slide, beat)
        slideAtBeatIdentityCache.get(idKey)?.let {
            recordHit()
            return it
        }
        val structKey = structuralKey(slide, beat)
        slideAtBeatStructuralCache.get(structKey)?.let {
            slideAtBeatIdentityCache.put(idKey, it)
            recordHit()
            return it
        }
        recordMiss(roundTrip = false)
        var changed = false
        val resolved = ArrayList<NodeSpec>(slide.nodes.size)
        for (node in slide.nodes) {
            val r = resolveNodeAtBeat(node, beat)
            if (r !== node) changed = true
            resolved.add(r)
        }
        val result = if (changed) resolved else slide.nodes
        slideAtBeatIdentityCache.put(idKey, result)
        slideAtBeatStructuralCache.put(structKey, result)
        return result
    }

    /**
     * Resolves [node]'s raw JSON representation at [beat] by applying every `change` build with
     * `build.beat <= beat` in list order via RFC 7386 Merge Patch.
     */
    fun resolveNodeJsonAtBeat(node: NodeSpec, beat: Int): JsonObject {
        val idKey = IdentityIntKey(node, beat)
        nodeJsonAtBeatCache.get(idKey)?.let {
            recordHit()
            return it
        }
        recordMiss(roundTrip = true)
        val computed = computeResolvedNodeJsonAtBeat(node, beat)
        nodeJsonAtBeatCache.put(idKey, computed)
        return computed
    }

    /**
     * Resolves [node] at [beat] by applying every `change` build with `build.beat <= beat` in list
     * order and decoding the resulting [JsonObject] back to [NodeSpec].
     *
     * Fast-paths nodes with no applicable `Build.Change` without JSON serialization, and memoizes
     * patched results in a bounded LRU cache so per-frame animation renders never repeat JSON
     * encode/decode work.
     */
    fun resolveNodeAtBeat(node: NodeSpec, beat: Int): NodeSpec {
        if (node.builds.isEmpty() && !hasContainerPayload(node)) return node

        val idKey = IdentityIntKey(node, beat)
        nodeAtBeatIdentityCache.get(idKey)?.let {
            recordHit()
            return it
        }

        if (!hasApplicableChangeAtBeat(node, beat)) {
            val withChildren = resolveChildrenAtBeat(node, beat)
            if (withChildren === node) return node
            nodeAtBeatIdentityCache.put(idKey, withChildren)
            return withChildren
        }

        val structKey = structuralKey(node, beat)
        nodeAtBeatStructuralCache.get(structKey)?.let {
            nodeAtBeatIdentityCache.put(idKey, it)
            recordHit()
            return it
        }

        recordMiss(roundTrip = true)
        val resolvedJson = computeResolvedNodeJsonAtBeat(node, beat)
        val decoded = strictJson.decodeFromJsonElement(NodeSpec.serializer(), resolvedJson)
        val result = resolveChildrenAtBeat(decoded, beat)
        nodeAtBeatIdentityCache.put(idKey, result)
        nodeAtBeatStructuralCache.put(structKey, result)
        return result
    }

    /**
     * Resolves [node] immediately before [buildIndex] (applying all earlier `change` builds with
     * `build.beat < targetBeat` OR same beat with index `< buildIndex`). See also [isRestingChange].
     */
    fun resolveNodeBeforeBuild(node: NodeSpec, buildIndex: Int): NodeSpec {
        val targetBuild = node.builds[buildIndex]
        if (!hasChangeBefore(node, targetBuild, buildIndex, inclusive = false)) return node
        val idKey = IdentityIntKey(node, buildIndex)
        nodeBeforeBuildCache.get(idKey)?.let {
            recordHit()
            return it
        }
        recordMiss(roundTrip = true)
        var current = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        for ((idx, b) in chronologicalChangeBuilds(node.builds)) {
            if (b.beat < targetBuild.beat || (b.beat == targetBuild.beat && idx < buildIndex) || isRestingChange(b, targetBuild)) {
                current = apply(current, b.set).jsonObject
            }
        }
        val decoded = strictJson.decodeFromJsonElement(NodeSpec.serializer(), current)
        nodeBeforeBuildCache.put(idKey, decoded)
        return decoded
    }

    /**
     * Resolves [node] immediately after [buildIndex] (inclusive of [buildIndex] if it is a `change`).
     * See also [isRestingChange].
     */
    fun resolveNodeAfterBuild(node: NodeSpec, buildIndex: Int): NodeSpec {
        val targetBuild = node.builds[buildIndex]
        if (!hasChangeBefore(node, targetBuild, buildIndex, inclusive = true)) return node
        val idKey = IdentityIntKey(node, buildIndex)
        nodeAfterBuildCache.get(idKey)?.let {
            recordHit()
            return it
        }
        recordMiss(roundTrip = true)
        var current = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        for ((idx, b) in chronologicalChangeBuilds(node.builds)) {
            if (b.beat < targetBuild.beat || (b.beat == targetBuild.beat && idx <= buildIndex) || isRestingChange(b, targetBuild)) {
                current = apply(current, b.set).jsonObject
            }
        }
        val decoded = strictJson.decodeFromJsonElement(NodeSpec.serializer(), current)
        nodeAfterBuildCache.put(idKey, decoded)
        return decoded
    }

    /**
     * Returns whether [node] is present at rest on [beat]:
     * - Absent before its earliest `enter` build's beat (a node with no `enter` is present from beat 0).
     * - Absent from its earliest `exit` build's beat onwards (unless re-entered later, evaluated in beat order).
     */
    fun isNodePresentAtBeat(node: NodeSpec, beat: Int): Boolean {
        val hasEnter = node.builds.any { it is Build.Enter }
        var present = !hasEnter
        val ordered = node.builds
            .withIndex()
            .sortedWith(compareBy<IndexedValue<Build>> { it.value.beat }.thenBy { it.index })
        for ((_, build) in ordered) {
            if (build.beat > beat) break
            when (build) {
                is Build.Enter -> present = true
                is Build.Exit -> present = false
                is Build.Emphasis, is Build.Change, is Build.Playback, is Build.Sim -> Unit
            }
        }
        return present
    }

    /**
     * Returns whether [node] is visible during `AtStart` (before beat-0 `enter` builds have played):
     * nodes with an `enter` on beat 0 are hidden at `AtStart`; nodes without any `enter` are present.
     */
    fun isNodePresentAtStart(node: NodeSpec): Boolean =
        node.builds.none { it is Build.Enter }

    /**
     * Returns the beat indices on [slide] where any build sequences after [nodeId] via
     * `after = "<nodeId>"` (referencing [nodeId]'s last build on that beat).
     */
    fun referencedNodeAnchorBeats(slide: SlideSpec, nodeId: String): Set<Int> {
        val beats = HashSet<Int>()
        fun visit(nodes: List<NodeSpec>) {
            for (n in nodes) {
                for (b in n.builds) {
                    if (b.after == nodeId) beats += b.beat
                }
                visit(n.children)
            }
        }
        visit(slide.nodes)
        return beats
    }

    private fun shouldKeepEmptyChangeBuild(
        build: Build.Change,
        preservedAnchorBeats: Set<Int>,
        hasParticipatingSameBeatSuccessor: Boolean,
    ): Boolean = build.id != null ||
        build.path != null ||
        build.morph != null ||
        build.beat in preservedAnchorBeats ||
        (build.beat > 0 && hasParticipatingSameBeatSuccessor)

    private fun computeNodeJsonBeforeBuild(node: NodeSpec, buildIndex: Int): JsonObject {
        val targetBuild = node.builds[buildIndex]
        var current = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        for ((idx, b) in chronologicalChangeBuilds(node.builds)) {
            if (b.beat < targetBuild.beat || (b.beat == targetBuild.beat && idx < buildIndex)) {
                current = apply(current, b.set).jsonObject
            }
        }
        return current
    }

    private fun stripAndPruneChangeBuilds(
        builds: List<Build>,
        patch: JsonObject,
        onlyBeat: Int?,
        preservedAnchorBeats: Set<Int>,
        mergedBaseJson: JsonObject,
    ): List<Build> {
        val strippedSets = arrayOfNulls<JsonObject>(builds.size)
        var runningState = mergedBaseJson
        for ((idx, build) in chronologicalChangeBuilds(builds)) {
            if (onlyBeat != null && build.beat != onlyBeat) {
                runningState = apply(runningState, build.set).jsonObject
            } else {
                val stripped = stripKeysFromSetRecursive(
                    setPatch = build.set,
                    keysToStrip = patch,
                    priorState = runningState,
                    rootPriorState = runningState,
                    path = emptyList(),
                )
                strippedSets[idx] = stripped
                runningState = apply(runningState, stripped).jsonObject
            }
        }

        val keptReversed = ArrayList<Build>(builds.size)
        val beatsWithSurvivingSuccessor = HashSet<Int>()
        for (i in builds.lastIndex downTo 0) {
            val build = builds[i]
            val stripped = strippedSets[i]
            val candidate: Build? = if (build !is Build.Change || stripped == null) {
                build
            } else {
                val keep = stripped.isNotEmpty() || shouldKeepEmptyChangeBuild(
                    build = build,
                    preservedAnchorBeats = preservedAnchorBeats,
                    hasParticipatingSameBeatSuccessor = build.beat in beatsWithSurvivingSuccessor,
                )
                if (keep) build.copy(set = stripped) else null
            }
            if (candidate != null) {
                keptReversed += candidate
                if (candidate.beat > 0) {
                    beatsWithSurvivingSuccessor += candidate.beat
                }
            }
        }
        keptReversed.reverse()
        return keptReversed
    }

    /**
     * Applies an edit [patch] to [node] while parked on [beat]:
     * - Beat 0: applies [patch] to the base node via RFC 7386 Merge Patch and reconciles any
     *   existing beat-0 `change` builds by stripping the patched keys so [resolveNodeAtBeat]
     *   reflects the edit immediately (pruning empty anonymous beat-0 changes unless [beat] is in
     *   [preservedAnchorBeats]).
     * - Beat `b > 0`: merges [patch] into the **last** `change` build of [node] on beat `b`, or
     *   inserts a new `Build.Change(beat = b, set = patch)` before the first `change` build on a
     *   later beat so chronological override order is preserved.
     *
     * A patch of `frame` or `rotation` also updates the end of the node's motion paths ([MotionPathEnds]).
     */
    fun applyEditAtBeat(
        node: NodeSpec,
        beat: Int,
        patch: JsonObject,
        preservedAnchorBeats: Set<Int> = emptySet(),
    ): NodeSpec {
        require(beat >= 0) { "Beat index must be >= 0, got $beat" }
        if (beat == 0) {
            val baseJson = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
            val merged = apply(baseJson, patch).jsonObject
            val patchedBase = strictJson.decodeFromJsonElement(NodeSpec.serializer(), merged)
            val reconciledBuilds = stripAndPruneChangeBuilds(
                builds = patchedBase.builds,
                patch = patch,
                onlyBeat = 0,
                preservedAnchorBeats = preservedAnchorBeats,
                mergedBaseJson = merged,
            )
            return withPathEnds(node, patchedBase.copy(builds = reconciledBuilds), patch, turns = true)
        }
        val lastChangeIdx = node.builds.indexOfLast { it is Build.Change && it.beat == beat }
        val updatedBuilds = node.builds.toMutableList()
        if (lastChangeIdx >= 0) {
            val existing = updatedBuilds[lastChangeIdx] as Build.Change
            val priorJson = computeNodeJsonBeforeBuild(node, lastChangeIdx)
            updatedBuilds[lastChangeIdx] = existing.copy(
                set = composeSetPatchRecursive(
                    existingSet = existing.set,
                    deltaPatch = patch,
                    priorState = priorJson,
                    rootPriorState = priorJson,
                    path = emptyList(),
                ),
            )
        } else {
            val newChange = Build.Change(beat = beat, set = patch)
            val insertIdx = updatedBuilds.indexOfFirst { it is Build.Change && it.beat > beat }
            if (insertIdx >= 0) {
                updatedBuilds.add(insertIdx, newChange)
            } else {
                updatedBuilds.add(newChange)
            }
        }
        return withPathEnds(node, node.copy(builds = updatedBuilds), patch, turns = true)
    }

    /**
     * [after] with its motion paths still ending where their moves end, when [patch] moves the node or,
     * with [turns], rotates it. One rotation for all beats is what the author asked for: it stays.
     */
    private fun withPathEnds(before: NodeSpec, after: NodeSpec, patch: JsonObject, turns: Boolean = false): NodeSpec =
        if ("frame" in patch || (turns && "rotation" in patch)) MotionPathEnds.follow(before, after) else after

    /**
     * Applies [patch] across all beats (*Apply to all beats*):
     * mutates the base node AND removes all patched keys from every `change` build's `set` so the
     * value holds on every beat. Empty `change` builds with no `id`/`path`/`morph` are pruned
     * unless their beat is in [preservedAnchorBeats] (referenced via `after = "<nodeId>"`) or
     * they precede a surviving participating build on the same node and beat (`beat > 0`).
     */
    fun applyToAllBeats(
        node: NodeSpec,
        patch: JsonObject,
        preservedAnchorBeats: Set<Int> = emptySet(),
    ): NodeSpec {
        val baseJson = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        val mergedBase = apply(baseJson, patch).jsonObject
        val patchedBase = strictJson.decodeFromJsonElement(NodeSpec.serializer(), mergedBase)
        val cleanedBuilds = stripAndPruneChangeBuilds(
            builds = patchedBase.builds,
            patch = patch,
            onlyBeat = null,
            preservedAnchorBeats = preservedAnchorBeats,
            mergedBaseJson = mergedBase,
        )
        return withPathEnds(node, patchedBase.copy(builds = cleanedBuilds), patch)
    }

    /**
     * Resets the property at [keyPath] on [beat] (*Reset*):
     * - Beat 0: removes [keyPath] from the base node.
     * - Beat `b > 0`: writes explicit `null` at [keyPath] in that beat's last `change` build's
     *   `set` (creating one if needed).
     */
    fun resetAtBeat(
        node: NodeSpec,
        beat: Int,
        keyPath: List<String>,
        preservedAnchorBeats: Set<Int> = emptySet(),
    ): NodeSpec {
        require(keyPath.isNotEmpty()) { "keyPath must not be empty." }
        val nullPatch = nestedPatch(keyPath, JsonNull)
        return applyEditAtBeat(node, beat, nullPatch, preservedAnchorBeats)
    }

    /**
     * Removes [keyPath] from every `change` build of [node] on [beat], and leaves the base node as it is.
     * Changes left empty go as in [applyToAllBeats].
     */
    fun removeFromChanges(
        node: NodeSpec,
        keyPath: List<String>,
        beat: Int,
        preservedAnchorBeats: Set<Int> = emptySet(),
    ): NodeSpec {
        val patch = nestedPatch(keyPath, JsonNull)
        val builds = stripAndPruneChangeBuilds(
            builds = node.builds,
            patch = patch,
            onlyBeat = beat,
            preservedAnchorBeats = preservedAnchorBeats,
            mergedBaseJson = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject,
        )
        return withPathEnds(node, node.copy(builds = builds), patch, turns = true)
    }

    /** Builds a nested [JsonObject] setting [keyPath] to [leafValue]. */
    fun nestedPatch(keyPath: List<String>, leafValue: JsonElement): JsonObject {
        require(keyPath.isNotEmpty()) { "keyPath must not be empty." }
        var current: JsonElement = leafValue
        for (i in keyPath.lastIndex downTo 0) {
            current = JsonObject(mapOf(keyPath[i] to current))
        }
        return current.jsonObject
    }

    private fun computeResolvedNodeJsonAtBeat(node: NodeSpec, beat: Int): JsonObject {
        var current = strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        for ((_, build) in chronologicalChangeBuilds(node.builds)) {
            if (build.beat <= beat) {
                current = apply(current, build.set).jsonObject
            }
        }
        return current
    }

    /**
     * Returns all [Build.Change] entries paired with their original index, ordered chronologically
     * by `(beat, originalIndex)` so earlier-beat changes never override later beats while same-beat
     * ordering stays intact.
     */
    private fun chronologicalChangeBuilds(builds: List<Build>): List<IndexedValue<Build.Change>> {
        val changes = ArrayList<IndexedValue<Build.Change>>(builds.size)
        var prevBeat = Int.MIN_VALUE
        var outOfOrder = false
        for ((idx, b) in builds.withIndex()) {
            if (b is Build.Change) {
                if (b.beat < prevBeat) outOfOrder = true
                prevBeat = b.beat
                changes.add(IndexedValue(idx, b))
            }
        }
        if (outOfOrder) {
            changes.sortWith(compareBy<IndexedValue<Build.Change>> { it.value.beat }.thenBy { it.index })
        }
        return changes
    }

    private fun hasContainerPayload(node: NodeSpec): Boolean =
        node.stack != null || node.row != null || node.column != null || node.loupe != null

    private fun hasApplicableChangeAtBeat(node: NodeSpec, beat: Int): Boolean {
        for (b in node.builds) {
            if (b is Build.Change && b.beat <= beat) return true
        }
        return false
    }

    /**
     * A `change` on the first step never plays: it is how the node rests there. So an effect on that step
     * ([target]) plays on the changed node, also when the `change` comes later in the list.
     */
    private fun isRestingChange(change: Build.Change, target: Build): Boolean =
        change.beat == 0 && target.beat == 0 && target !is Build.Change

    private fun hasChangeBefore(node: NodeSpec, target: Build, buildIndex: Int, inclusive: Boolean): Boolean {
        for ((idx, b) in node.builds.withIndex()) {
            if (b is Build.Change) {
                if (b.beat < target.beat || isRestingChange(b, target)) return true
                if (b.beat == target.beat && (if (inclusive) idx <= buildIndex else idx < buildIndex)) return true
            }
        }
        return false
    }

    private fun resolveChildrenList(children: List<NodeSpec>, beat: Int): List<NodeSpec>? {
        if (children.isEmpty()) return null
        var changed = false
        val out = ArrayList<NodeSpec>(children.size)
        for (child in children) {
            val resolved = resolveNodeAtBeat(child, beat)
            if (resolved !== child) changed = true
            out.add(resolved)
        }
        return if (changed) out else null
    }

    private fun resolveChildrenAtBeat(node: NodeSpec, beat: Int): NodeSpec = when {
        node.stack != null -> resolveChildrenList(node.stack.children, beat)?.let {
            node.copy(stack = node.stack.copy(children = it))
        } ?: node

        node.row != null -> resolveChildrenList(node.row.children, beat)?.let {
            node.copy(row = node.row.copy(children = it))
        } ?: node

        node.column != null -> resolveChildrenList(node.column.children, beat)?.let {
            node.copy(column = node.column.copy(children = it))
        } ?: node

        node.loupe != null -> resolveChildrenList(node.loupe.children, beat)?.let {
            node.copy(loupe = node.loupe.copy(children = it))
        } ?: node

        else -> node
    }
}
