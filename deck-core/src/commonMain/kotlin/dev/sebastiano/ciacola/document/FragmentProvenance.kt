package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

/**
 * Describes a single UTF-16 range edit emitted by an inline text editor.
 */
@Immutable
data class TextRangeEdit(
    val start: Int,
    val removedLength: Int,
    val insertedText: String,
) {
    val oldEnd: Int get() = start + removedLength
    val deltaLength: Int get() = insertedText.length - removedLength

    fun applyTo(oldText: String): String {
        require(start in 0..oldText.length) { "Edit start $start out of bounds for length ${oldText.length}." }
        require(removedLength >= 0 && oldEnd <= oldText.length) {
            "Edit removedLength $removedLength out of bounds at start=$start for length ${oldText.length}."
        }
        return buildString(oldText.length + deltaLength) {
            append(oldText, 0, start)
            append(insertedText)
            append(oldText, oldEnd, oldText.length)
        }
    }
}

@Immutable
data class ManualDelayRemapNotice(
    val oldAddress: String,
    val reason: String,
    /**
     * Whether a leading `-` in [oldAddress] marks a Magic Move exit fragment. Only Morph keys have
     * exit fragments; a delivery key such as `-a#0` names the word `-a` itself.
     */
    val allowExitPrefix: Boolean = true,
) {
    /**
     * The fragment as the author reads it: `“word”`, `“word” (2nd)` for a later occurrence, or
     * `“word” (leaving)` for a Magic Move exit fragment. Studio shows this, never the raw
     * `word#1` key in [oldAddress] (#180).
     */
    val fragmentName: String
        get() {
            val parsed = FragmentProvenance.parseAddress(oldAddress, allowExitPrefix) ?: return "a fragment"
            val details = buildList {
                if (parsed.occurrence > 0) add(ordinal(parsed.occurrence + 1))
                if (parsed.isExit) add("leaving")
            }
            val quoted = "“${parsed.tokenText}”"
            return if (details.isEmpty()) quoted else "$quoted (${details.joinToString(", ")})"
        }

    private fun ordinal(n: Int): String {
        val suffix = when {
            n % 100 in 11..13 -> "th"
            n % 10 == 1 -> "st"
            n % 10 == 2 -> "nd"
            n % 10 == 3 -> "rd"
            else -> "th"
        }
        return "$n$suffix"
    }
}

@Immutable
data class ManualDelayRemapResult(
    val updatedManual: Map<String, Int>,
    val notices: List<ManualDelayRemapNotice>,
)

@Immutable
data class ParsedFragmentAddress(
    val isExit: Boolean,
    val tokenText: String,
    val occurrence: Int,
    /** Whether the key had a leading zero (`->#00`), which marks a leaving piece. See [ManualDelayKeys]. */
    val isPadded: Boolean = false,
) {
    /** The key with [newOccurrence], in the form it was parsed from. */
    fun formatWithOccurrence(newOccurrence: Int): String {
        val zero = if (isPadded) "0" else ""
        return if (isExit) "-$tokenText#$zero$newOccurrence" else "$tokenText#$newOccurrence"
    }
}

/**
 * Fragment manual-delay edit-provenance remapper.
 *
 * Uses the exact same [TextTokenizer] as the planner so that no surviving manual-delay entry can
 * ever silently slide onto a different occurrence of a repeated token.
 */
object FragmentProvenance {

    /**
     * Parses a manual-delay key such as `"function#0"` or `"-shader#1"`.
     * Returns `null` if the string does not match the `<token>#<nonNegativeInt>` format.
     *
     * Only Magic Move keys carry the `-` exit prefix. A delivery word such as `-a` keeps its
     * hyphen, so pass [allowExitPrefix] `false` for delivery keys.
     *
     * A leading zero in the occurrence (`->#00`) marks a leaving piece, so a Magic Move key with the
     * zero but without the prefix addresses nothing.
     */
    fun parseAddress(address: String, allowExitPrefix: Boolean = true): ParsedFragmentAddress? {
        val hashIdx = address.lastIndexOf('#')
        if (hashIdx <= 0 || hashIdx == address.lastIndex) return null
        val occ = address.substring(hashIdx + 1).toIntOrNull() ?: return null
        if (occ < 0) return null
        val rawPrefix = address.substring(0, hashIdx)
        val isExit = allowExitPrefix && rawPrefix.startsWith('-') && rawPrefix.length > 1
        val tokenText = if (isExit) rawPrefix.substring(1) else rawPrefix
        if (tokenText.isEmpty()) return null
        val isPadded = allowExitPrefix && ManualDelayKeys.isPadded(address)
        if (isPadded && !isExit) return null
        return ParsedFragmentAddress(isExit = isExit, tokenText = tokenText, occurrence = occ, isPadded = isPadded)
    }

    /**
     * Remaps `stagger.manual` entries for a known inline range edit `(start, removedLength, insertedText)`
     * applied to [oldText]:
     * 1. Locates the addressed fragment's UTF-16 `[start, endExclusive)` range in [oldText] and
     *    maps it through [edit] (ranges strictly after the edit shift by `deltaLength`; ranges
     *    strictly before stay unchanged; any range touched/overlapped by the edit is unmapped).
     * 2. Re-tokenizes the new text with [TextTokenizer.tokenize].
     * 3. Keeps the entry ONLY if the mapped range equals the exact UTF-16 range of one token in
     *    the new tokenization AND that token's text is unchanged, rewriting the address to the
     *    token's new occurrence index.
     * 4. Otherwise drops the entry and emits a [ManualDelayRemapNotice].
     *
     * Entries belonging to the other side (e.g. exit `-...` addresses when editing the target text,
     * or non-exit addresses when [editingExitSource] is `true`) are preserved untouched.
     *
     * When the target text is edited, a key such as `->#0` is the arriving `->` if [oldText] has that
     * piece. If only the new text has it, the key is a leaving piece's and gets its leading zero.
     */
    fun remapForRangeEdit(
        oldText: String,
        edit: TextRangeEdit,
        manual: Map<String, Int>,
        by: FragmentUnit,
        editingExitSource: Boolean = false,
    ): ManualDelayRemapResult {
        if (manual.isEmpty()) return ManualDelayRemapResult(emptyMap(), emptyList())
        val newText = edit.applyTo(oldText)
        val oldTokens = TextTokenizer.tokenizeFragments(oldText, by)
        val newTokens = TextTokenizer.tokenizeFragments(newText, by)

        val oldByKey = oldTokens.associateBy { it.address }
        val oldTargets = if (editingExitSource) emptySet<String>() else oldByKey.keys
        val newTargets = if (editingExitSource || by !is MorphBy) emptySet<String>() else newTokens.mapTo(HashSet()) { it.address }
        val newByRange = newTokens.associateBy { it.start to it.endExclusive }

        val updated = LinkedHashMap<String, Int>()
        val notices = mutableListOf<ManualDelayRemapNotice>()

        for ((rawKey, delayMs) in ManualDelayKeys.padClashingExits(manual, newTargets, ownedByTarget = oldTargets)) {
            val allowExitPrefix = by is MorphBy && rawKey !in oldTargets
            val parsed = parseAddress(rawKey, allowExitPrefix)
            if (parsed == null || parsed.isExit != editingExitSource) {
                updated[rawKey] = delayMs
                continue
            }

            val lookupKey = "${parsed.tokenText}#${parsed.occurrence}"
            val oldToken = oldByKey[lookupKey]
            if (oldToken == null) {
                notices += ManualDelayRemapNotice(
                    oldAddress = rawKey,
                    allowExitPrefix = allowExitPrefix,
                    reason = "Fragment '$rawKey' was not present in the previous text and was removed.",
                )
                continue
            }

            val mappedRange = mapRangeThroughEdit(oldToken.start, oldToken.endExclusive, edit)
            if (mappedRange == null) {
                notices += ManualDelayRemapNotice(
                    oldAddress = rawKey,
                    allowExitPrefix = allowExitPrefix,
                    reason = "Edit overlapped fragment '$rawKey'; manual delay removed.",
                )
                continue
            }

            val exactNewToken = newByRange[mappedRange]
            if (exactNewToken != null && exactNewToken.text == oldToken.text) {
                val newAddress = parsed.formatWithOccurrence(exactNewToken.occurrence)
                updated[newAddress] = delayMs
            } else {
                notices += ManualDelayRemapNotice(
                    oldAddress = rawKey,
                    allowExitPrefix = allowExitPrefix,
                    reason = "Re-tokenization changed fragment boundaries or text for '$rawKey'; manual delay removed.",
                )
            }
        }

        return ManualDelayRemapResult(updatedManual = updated, notices = notices)
    }

    /**
     * Remaps `stagger.manual` entries for a whole-text replacement without edit-range provenance:
     * - An entry survives ONLY if its token text occurs **exactly once** in [oldText] AND
     *   **exactly once** in [newText].
     * - Every other entry for that side is removed with a [ManualDelayRemapNotice].
     */
    fun remapForWholeReplacement(
        oldText: String,
        newText: String,
        manual: Map<String, Int>,
        by: FragmentUnit,
        editingExitSource: Boolean = false,
    ): ManualDelayRemapResult {
        if (manual.isEmpty()) return ManualDelayRemapResult(emptyMap(), emptyList())
        val oldCounts = TextTokenizer.tokenizeFragments(oldText, by).groupingBy { it.text }.eachCount()
        val newCounts = TextTokenizer.tokenizeFragments(newText, by).groupingBy { it.text }.eachCount()
        // As in [remapForRangeEdit]: which keys with a leading `-` are target pieces.
        val oldTargets = if (editingExitSource) emptySet<String>() else ManualDelayKeys.targetAddresses(oldText, by)
        val newTargets = if (editingExitSource || by !is MorphBy) emptySet<String>() else ManualDelayKeys.targetAddresses(newText, by)

        val updated = LinkedHashMap<String, Int>()
        val notices = mutableListOf<ManualDelayRemapNotice>()

        for ((rawKey, delayMs) in ManualDelayKeys.padClashingExits(manual, newTargets, ownedByTarget = oldTargets)) {
            val allowExitPrefix = by is MorphBy && rawKey !in oldTargets
            val parsed = parseAddress(rawKey, allowExitPrefix)
            if (parsed == null || parsed.isExit != editingExitSource) {
                updated[rawKey] = delayMs
                continue
            }

            val oldCount = oldCounts[parsed.tokenText] ?: 0
            val newCount = newCounts[parsed.tokenText] ?: 0
            if (oldCount == 1 && newCount == 1 && parsed.occurrence == 0) {
                updated[parsed.formatWithOccurrence(0)] = delayMs
            } else {
                notices += ManualDelayRemapNotice(
                    oldAddress = rawKey,
                    allowExitPrefix = allowExitPrefix,
                    reason = "Whole-text replacement cannot preserve provenance for '$rawKey' " +
                        "(occurrences: old=$oldCount, new=$newCount); manual delay removed.",
                )
            }
        }

        return ManualDelayRemapResult(updatedManual = updated, notices = notices)
    }

    /**
     * Remaps `stagger.manual` entries when only the two texts are known. An entry survives when its
     * piece is outside the part that differs ([RichTextValueEdits.computeMinimalRangeEdit]), as in
     * [remapForRangeEdit], or when [remapForWholeReplacement] knows it by its unique text.
     */
    fun remapForReplacement(
        oldText: String,
        newText: String,
        manual: Map<String, Int>,
        by: FragmentUnit,
        editingExitSource: Boolean = false,
    ): ManualDelayRemapResult {
        val edit = RichTextValueEdits.computeMinimalRangeEdit(oldText, newText)
        if (manual.isEmpty() || edit == null) return ManualDelayRemapResult(manual, emptyList())
        val unique = remapForWholeReplacement(oldText, newText, manual, by, editingExitSource)
        val outside = remapForRangeEdit(oldText, edit, manual, by, editingExitSource)
        val lost = unique.notices.mapTo(HashSet()) { it.oldAddress }
        return ManualDelayRemapResult(unique.updatedManual + outside.updatedManual, outside.notices.filter { it.oldAddress in lost })
    }

    /**
     * Evaluates an **external** edit to a file (which Studio does not rewrite automatically) and
     * produces lint warnings for any manual-delay entry whose token text is not unique in both
     * [oldText] and [newText].
     *
     * With [editingExitSource], [targetText] is the text the morph ends on. A key such as `->#0`
     * that addresses a piece of it is the arriving `->`, so an edit of the source text is fine.
     */
    fun lintExternalEdit(
        oldText: String,
        newText: String,
        manual: Map<String, Int>,
        by: FragmentUnit,
        addressPrefix: String,
        editingExitSource: Boolean = false,
        targetText: String? = null,
    ): List<DocumentIssue> {
        if (manual.isEmpty() || oldText == newText) return emptyList()
        val oldCounts = TextTokenizer.tokenizeFragments(oldText, by).groupingBy { it.text }.eachCount()
        val newCounts = TextTokenizer.tokenizeFragments(newText, by).groupingBy { it.text }.eachCount()
        val targets = if (editingExitSource) {
            ManualDelayKeys.targetAddresses(targetText.orEmpty(), by)
        } else {
            ManualDelayKeys.targetAddresses(oldText, by) + ManualDelayKeys.targetAddresses(newText, by)
        }

        val issues = mutableListOf<DocumentIssue>()
        for (rawKey in manual.keys) {
            val parsed = parseAddress(rawKey, allowExitPrefix = by is MorphBy && rawKey !in targets) ?: continue
            if (parsed.isExit != editingExitSource) continue
            val oldCount = oldCounts[parsed.tokenText] ?: 0
            val newCount = newCounts[parsed.tokenText] ?: 0
            if (oldCount != 1 || newCount != 1) {
                issues += DocumentIssue(
                    severity = IssueSeverity.LintWarning,
                    code = "MANUAL_DELAY_EXTERNAL_EDIT_AMBIGUOUS",
                    address = addressPrefix,
                    message = "External text edit changed a node with manual delay '$rawKey' whose token " +
                        "'${parsed.tokenText}' is not unique in both texts (old=$oldCount, new=$newCount); " +
                        "it may now address a different fragment.",
                )
            }
        }
        return issues
    }

    /**
     * Inspects all text nodes across [oldDocument] and [newDocument] after an external file edit
     * and collects [lintExternalEdit] warnings for any node whose text changed while carrying
     * `stagger.manual` entries.
     */
    fun lintExternalDocumentEdit(
        oldDocument: DeckDocument,
        newDocument: DeckDocument,
    ): List<DocumentIssue> {
        val oldSlides = oldDocument.slides.associateBy { it.id }
        val issues = mutableListOf<DocumentIssue>()
        for (newSlide in newDocument.slides) {
            val oldSlide = oldSlides[newSlide.id] ?: continue
            val oldNodes = collectNodesById(oldSlide.nodes)
            val newNodes = collectNodesById(newSlide.nodes)
            for ((nodeId, newNode) in newNodes) {
                val oldNode = oldNodes[nodeId] ?: continue
                if (newNode.kind != NodeKind.Text || oldNode.kind != NodeKind.Text) continue
                val baseOldText = oldNode.text?.value?.plainText.orEmpty()
                val baseNewText = newNode.text?.value?.plainText.orEmpty()

                for ((bIdx, build) in newNode.builds.withIndex()) {
                    val buildAddr = build.id?.let { "${newSlide.id}/$nodeId#$it" } ?: "${newSlide.id}/$nodeId#builds[$bIdx]"
                    when (build) {
                        is Build.Enter -> {
                            val manual = build.stagger?.manual.orEmpty()
                            val by = deliveryTextUnit(build.effect, build.by, newNode) ?: continue
                            if (manual.isEmpty()) continue
                            val (oldText, newText) = deliveredTexts(oldNode, newNode, bIdx, build.by)
                            issues += lintExternalEdit(oldText, newText, manual, by, buildAddr, editingExitSource = false)
                        }
                        is Build.Exit -> {
                            val manual = build.stagger?.manual.orEmpty()
                            val by = deliveryTextUnit(build.effect, build.by, newNode) ?: continue
                            if (manual.isEmpty()) continue
                            val (oldText, newText) = deliveredTexts(oldNode, newNode, bIdx, build.by)
                            issues += lintExternalEdit(oldText, newText, manual, by, buildAddr, editingExitSource = false)
                        }
                        is Build.Emphasis -> {
                            val manual = build.stagger?.manual.orEmpty()
                            val by = deliveryTextUnit(build.effect, build.by, newNode) ?: continue
                            if (manual.isEmpty()) continue
                            val (oldText, newText) = deliveredTexts(oldNode, newNode, bIdx, build.by)
                            issues += lintExternalEdit(oldText, newText, manual, by, buildAddr, editingExitSource = false)
                        }
                        is Build.Change -> {
                            val morph = build.morph ?: newNode.text?.morph ?: continue
                            val manual = morph.stagger?.manual.orEmpty()
                            if (manual.isEmpty()) continue
                            val oldTarget = JsonMergePatch.resolveNodeAtBeat(oldNode, build.beat).text?.value?.plainText.orEmpty()
                            val newTarget = JsonMergePatch.resolveNodeAtBeat(newNode, build.beat).text?.value?.plainText.orEmpty()
                            issues += lintExternalEdit(oldTarget, newTarget, manual, morph.by, buildAddr, editingExitSource = false)
                            if (build.beat > 0) {
                                val oldSrc = JsonMergePatch.resolveNodeAtBeat(oldNode, build.beat - 1).text?.value?.plainText.orEmpty()
                                val newSrc = JsonMergePatch.resolveNodeAtBeat(newNode, build.beat - 1).text?.value?.plainText.orEmpty()
                                issues += lintExternalEdit(oldSrc, newSrc, manual, morph.by, buildAddr, editingExitSource = true, targetText = newTarget)
                            }
                        }
                        is Build.Playback, is Build.Sim -> Unit
                    }
                }
                // Also lint node-level text.morph.stagger.manual against beat-0 text changes if unused above.
                val nodeMorph = newNode.text?.morph
                val nodeManual = nodeMorph?.stagger?.manual.orEmpty()
                if (nodeManual.isNotEmpty() && newNode.builds.none { it is Build.Change }) {
                    issues += lintExternalEdit(baseOldText, baseNewText, nodeManual, nodeMorph!!.by, "${newSlide.id}/$nodeId", editingExitSource = false)
                }
            }
        }

        // Also lint cross-slide transition.text[nodeId].stagger.manual across active slide pairs.
        val activeNewSlides = newDocument.slides.filter { !it.skipped }
        for (i in 0 until activeNewSlides.lastIndex) {
            val newFrom = activeNewSlides[i]
            val newTo = activeNewSlides[i + 1]
            val transText = newFrom.transition?.text.orEmpty()
            if (transText.isEmpty()) continue
            val oldFrom = oldSlides[newFrom.id]
            val oldTo = oldSlides[newTo.id]
            val oldFromNodes = oldFrom?.let { collectNodesById(it.nodes) }.orEmpty()
            val newFromNodes = collectNodesById(newFrom.nodes)
            val oldToNodes = oldTo?.let { collectNodesById(it.nodes) }.orEmpty()
            val newToNodes = collectNodesById(newTo.nodes)
            val oldFromLastBeat = oldFrom?.beats?.lastIndex?.coerceAtLeast(0) ?: 0
            val newFromLastBeat = newFrom.beats.lastIndex.coerceAtLeast(0)
            for ((nodeId, morph) in transText) {
                val manual = morph.stagger?.manual.orEmpty()
                if (manual.isEmpty()) continue
                val addr = "${newFrom.id}/transition/text/$nodeId"
                val newToNode = newToNodes[nodeId]
                // The entry has the arriving node's id. The leaving node can have another one.
                val oldFromNode = if (nodeId in oldToNodes) pairedNode(oldToNodes, nodeId, oldFromNodes) else oldFromNodes[nodeId]
                val newFromNode = if (newToNode != null) pairedNode(newToNodes, nodeId, newFromNodes) else newFromNodes[nodeId]
                val newDst = newToNode?.takeIf { it.kind == NodeKind.Text }
                    ?.let { JsonMergePatch.resolveNodeAtBeat(it, 0).text?.value?.plainText }.orEmpty()
                if (oldFromNode?.kind == NodeKind.Text && newFromNode?.kind == NodeKind.Text) {
                    val oldSrc = JsonMergePatch.resolveNodeAtBeat(oldFromNode, oldFromLastBeat).text?.value?.plainText.orEmpty()
                    val newSrc = JsonMergePatch.resolveNodeAtBeat(newFromNode, newFromLastBeat).text?.value?.plainText.orEmpty()
                    issues += lintExternalEdit(oldSrc, newSrc, manual, morph.by, addr, editingExitSource = true, targetText = newDst)
                }
                val oldToNode = oldToNodes[nodeId]
                if (oldToNode?.kind == NodeKind.Text && newToNode?.kind == NodeKind.Text) {
                    val oldDst = JsonMergePatch.resolveNodeAtBeat(oldToNode, 0).text?.value?.plainText.orEmpty()
                    issues += lintExternalEdit(oldDst, newDst, manual, morph.by, addr, editingExitSource = false)
                }
            }
        }
        return issues
    }

    /**
     * The text whose pieces the enter, exit or emphasis at [newIndex] of [newNode] plays, in [oldNode] and in
     * [newNode]. An edit of a later change on the same beat leaves it as it is. When [oldNode] does not have
     * that build, both are the text on its beat, or on the beat before an exit.
     */
    private fun deliveredTexts(oldNode: NodeSpec, newNode: NodeSpec, newIndex: Int, by: DeliveryBy): Pair<String, String> {
        val build = newNode.builds[newIndex]
        // Equal builds on one node are told apart by their order.
        val nth = newNode.builds.take(newIndex).count { it == build }
        val oldIndex = oldNode.builds.indices.filter { oldNode.builds[it] == build }.getOrNull(nth)
        fun text(node: NodeSpec, index: Int?): String {
            val shown = if (index != null) {
                PieceDelivery.nodeWhenBuildStarts(node, build, index, by)
            } else {
                JsonMergePatch.resolveNodeAtBeat(node, if (build is Build.Exit && build.beat > 0) build.beat - 1 else build.beat)
            }
            return shown.text?.value?.plainText.orEmpty()
        }
        return text(oldNode, oldIndex) to text(newNode, newIndex.takeIf { oldIndex != null })
    }

    private fun collectNodesById(nodes: List<NodeSpec>): Map<String, NodeSpec> {
        val map = LinkedHashMap<String, NodeSpec>()
        fun visit(list: List<NodeSpec>) {
            for (n in list) {
                map[n.id] = n
                if (n.children.isNotEmpty()) visit(n.children)
            }
        }
        visit(nodes)
        return map
    }

    /**
     * The node of [toNodes] that a Magic Move pairs with [nodeId] of [fromNodes], in either direction: by
     * `match` key, or by id without one. The first node of a slide with a key is the one that pairs.
     */
    private fun pairedNode(fromNodes: Map<String, NodeSpec>, nodeId: String, toNodes: Map<String, NodeSpec>): NodeSpec? {
        val node = fromNodes[nodeId] ?: return null
        if (fromNodes.values.first { CrossSlideGeometry.pairsWith(it, node) } !== node) return null
        return toNodes.values.firstOrNull { CrossSlideGeometry.pairsWith(it, node) }
    }

    /**
     * The unit of the pieces that a build with [effect] and [by] makes of the text of [node], or `null`
     * when it does not split the text. `keyboard` types whole text by character.
     */
    private fun deliveryTextUnit(effect: String, by: DeliveryBy, node: NodeSpec): FragmentUnit? = when (by) {
        DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character -> by
        DeliveryBy.Whole -> DeliveryBy.Character.takeIf { KeyboardTyping.typesWholeText(effect, by, node) }
        DeliveryBy.Child, DeliveryBy.Series, DeliveryBy.Set, DeliveryBy.ElementInSeries, DeliveryBy.ElementInSet,
        DeliveryBy.Row, DeliveryBy.Column, DeliveryBy.Cell -> null
    }

    /**
     * Maps `[tokStart, tokEnd)` through [edit].
     *
     * Rules:
     * - Strictly before edit (`tokEnd <= edit.start`): unchanged, PROVIDED a zero-length insertion
     *   at `tokEnd` does not break boundaries (which step 3 re-tokenization catches!). Wait: an
     *   insertion strictly inside `(tokStart, tokEnd)` overlaps and returns `null`. An insertion at
     *   `edit.start == tokStart` shifts the token right by `insertedText.length` (so typing `"item "`
     *   at offset 0 shifts `"item"@0..4` to `5..9`, and typing `'x'` at offset 0 produces `"xitem"@0..5`
     *   which fails step 3 because mapped range `1..5` != `0..5`!).
     * - An insertion at `edit.start == tokEnd` leaves `[tokStart, tokEnd)` unshifted (so typing `" item"`
     *   at offset 4 leaves `"item"@0..4` matching `0..4`, while typing `'x'` or `\u0301` at offset 4
     *   produces `"itemx"@0..5` or `"item\u0301"@0..5`, failing step 3!).
     * - Any non-empty removal overlapping `[tokStart, tokEnd)` (`edit.removedLength > 0 && edit.start < tokEnd && edit.oldEnd > tokStart`)
     *   unmaps the token (`null`).
     */
    private fun mapRangeThroughEdit(tokStart: Int, tokEnd: Int, edit: TextRangeEdit): Pair<Int, Int>? {
        if (edit.removedLength == 0) {
            // Pure insertion at edit.start
            return when {
                edit.start <= tokStart -> (tokStart + edit.deltaLength) to (tokEnd + edit.deltaLength)
                edit.start >= tokEnd -> tokStart to tokEnd
                else -> null // Insertion strictly inside the token
            }
        }
        // Deletion / replacement of [edit.start, edit.oldEnd)
        return when {
            edit.oldEnd <= tokStart -> (tokStart + edit.deltaLength) to (tokEnd + edit.deltaLength)
            edit.start >= tokEnd -> tokStart to tokEnd
            else -> null // Overlaps token
        }
    }

    /**
     * Remaps `stagger.manual` entries across [nodeAfter]'s text morph and builds, comparing each
     * build's actual before/after text states against [nodeBefore] so unaffected beats and builds
     * keep their fragment delays untouched.
     *
     * [arrivesWithOwnMorph] says whether a Magic Move ends on the node's first text and uses the
     * node's own morph.
     */
    internal fun remapTextNodeManualDelays(
        nodeBefore: NodeSpec,
        nodeAfter: NodeSpec,
        arrivesWithOwnMorph: Boolean,
        editedBeat: Int,
        oldText: String,
        newText: String,
        remap: (manual: Map<String, Int>, by: FragmentUnit, isExit: Boolean) -> ManualDelayRemapResult,
        noticesOut: MutableList<ManualDelayRemapNotice>,
    ): NodeSpec {
        fun textAtBeat(n: NodeSpec, b: Int): String =
            JsonMergePatch.resolveNodeAtBeat(n, b).text?.value?.plainText.orEmpty()

        fun textBeforeBuild(n: NodeSpec, idx: Int): String =
            JsonMergePatch.resolveNodeBeforeBuild(n, idx).text?.value?.plainText.orEmpty()

        fun textAfterBuild(n: NodeSpec, idx: Int): String =
            JsonMergePatch.resolveNodeAfterBuild(n, idx).text?.value?.plainText.orEmpty()

        fun usesNodeMorph(build: Build): Boolean = build is Build.Change && build.morph == null

        /** The target pieces of the change builds that use the node's own morph. */
        fun inheritedTargets(n: NodeSpec, by: FragmentUnit): Set<String> =
            n.builds.indices.filter { usesNodeMorph(n.builds[it]) }
                .flatMapTo(HashSet()) { ManualDelayKeys.targetAddresses(textAfterBuild(n, it), by) }

        fun remapSide(
            manual: Map<String, Int>,
            by: FragmentUnit,
            beforeText: String,
            afterText: String,
            isExit: Boolean,
            targets: Set<String> = emptySet(),
        ): Map<String, Int> {
            if (manual.isEmpty() || beforeText == afterText) return manual
            val remapKeys = { keys: Map<String, Int> ->
                if (beforeText == oldText && afterText == newText) {
                    remap(keys, by, isExit)
                } else {
                    remapForReplacement(beforeText, afterText, keys, by, isExit)
                }
            }
            val res = if (isExit) ManualDelayKeys.remapExits(manual, targets, remapKeys) else remapKeys(manual)
            noticesOut += res.notices
            return res.updatedManual
        }

        /** The delays of the enter, exit or emphasis at [newIdx] in [nodeAfter], on the pieces that it plays now. */
        fun remapDelivery(manual: Map<String, Int>, unit: FragmentUnit, by: DeliveryBy, newIdx: Int): Map<String, Int> {
            val (before, after) = deliveredTexts(nodeBefore, nodeAfter, newIdx, by)
            return remapSide(manual, unit, before, after, isExit = false)
        }

        val oldIndexForNewBuild: List<Int?> = mapOldBuildIndices(nodeBefore, nodeAfter, editedBeat)
        var inheritedMorphTargetChange: Pair<String, String>? = null
        var inheritedMorphExitChange: Pair<String, String>? = null

        val updatedBuilds = nodeAfter.builds.mapIndexed { newIdx, build ->
            val oldIdx = oldIndexForNewBuild[newIdx]
            when (build) {
                is Build.Change -> {
                    val beforeSrc = if (oldIdx != null) {
                        textBeforeBuild(nodeBefore, oldIdx)
                    } else {
                        textAtBeat(nodeBefore, (build.beat - 1).coerceAtLeast(0))
                    }
                    val afterSrc = textBeforeBuild(nodeAfter, newIdx)
                    val beforeDst = if (oldIdx != null) {
                        textAfterBuild(nodeBefore, oldIdx)
                    } else {
                        textAtBeat(nodeBefore, build.beat)
                    }
                    val afterDst = textAfterBuild(nodeAfter, newIdx)

                    val morph = build.morph
                    if (morph == null) {
                        if (beforeDst != afterDst && inheritedMorphTargetChange == null) {
                            inheritedMorphTargetChange = beforeDst to afterDst
                        }
                        if (beforeSrc != afterSrc && inheritedMorphExitChange == null) {
                            inheritedMorphExitChange = beforeSrc to afterSrc
                        }
                        build
                    } else {
                        val stagger = morph.stagger
                        if (stagger != null && stagger.manual.isNotEmpty()) {
                            var manual = remapSide(stagger.manual, morph.by, beforeDst, afterDst, isExit = false)
                            val targets = ManualDelayKeys.targetAddresses(afterDst, morph.by)
                            manual = remapSide(manual, morph.by, beforeSrc, afterSrc, isExit = true, targets = targets)
                            if (manual == stagger.manual) {
                                build
                            } else {
                                build.copy(morph = morph.copy(stagger = stagger.copy(manual = manual)))
                            }
                        } else {
                            build
                        }
                    }
                }
                is Build.Enter -> {
                    val stagger = build.stagger
                    val by = deliveryTextUnit(build.effect, build.by, nodeAfter)
                    if (stagger != null && by != null && stagger.manual.isNotEmpty()) {
                        val manual = remapDelivery(stagger.manual, by, build.by, newIdx)
                        if (manual == stagger.manual) build else build.copy(stagger = stagger.copy(manual = manual))
                    } else {
                        build
                    }
                }
                is Build.Exit -> {
                    val stagger = build.stagger
                    val by = deliveryTextUnit(build.effect, build.by, nodeAfter)
                    if (stagger != null && by != null && stagger.manual.isNotEmpty()) {
                        val manual = remapDelivery(stagger.manual, by, build.by, newIdx)
                        if (manual == stagger.manual) build else build.copy(stagger = stagger.copy(manual = manual))
                    } else {
                        build
                    }
                }
                is Build.Emphasis -> {
                    val stagger = build.stagger
                    val by = deliveryTextUnit(build.effect, build.by, nodeAfter)
                    if (stagger != null && by != null && stagger.manual.isNotEmpty()) {
                        val manual = remapDelivery(stagger.manual, by, build.by, newIdx)
                        if (manual == stagger.manual) build else build.copy(stagger = stagger.copy(manual = manual))
                    } else {
                        build
                    }
                }
                is Build.Playback, is Build.Sim -> build
            }
        }

        // Also inspect pruned Build.Change entries that inherited `node.text.morph` so stale
        // inherited target/exit delays are still remapped when the change build disappears.
        val matchedOldIndices = oldIndexForNewBuild.filterNotNullTo(HashSet())
        for ((oldIdx, oldBuild) in nodeBefore.builds.withIndex()) {
            if (oldIdx in matchedOldIndices || oldBuild !is Build.Change || oldBuild.morph != null) continue
            val beforeSrc = textBeforeBuild(nodeBefore, oldIdx)
            val afterSrc = textAtBeat(nodeAfter, (oldBuild.beat - 1).coerceAtLeast(0))
            val beforeDst = textAfterBuild(nodeBefore, oldIdx)
            val afterDst = textAtBeat(nodeAfter, oldBuild.beat)
            if (beforeDst != afterDst && inheritedMorphTargetChange == null) {
                inheritedMorphTargetChange = beforeDst to afterDst
            }
            if (beforeSrc != afterSrc && inheritedMorphExitChange == null) {
                inheritedMorphExitChange = beforeSrc to afterSrc
            }
        }

        val updatedText = nodeAfter.text?.let { tp ->
            val morph = tp.morph
            val stagger = morph?.stagger
            if (morph != null && stagger != null && stagger.manual.isNotEmpty()) {
                val baseBefore = textAtBeat(nodeBefore, 0)
                val baseAfter = textAtBeat(nodeAfter, 0)
                var manual = stagger.manual
                // A change build and a Magic Move to the next slide start from the first text. They do not
                // end on it, so it does not say whether a key such as `->#0` is an arriving piece. Those
                // keys skip this remap. The remap for the build or the next slide handles them.
                val firstTextIsTarget = arrivesWithOwnMorph && nodeBefore.builds.none(::usesNodeMorph)
                val undecided: Map<String, Int> = if (baseBefore != baseAfter && !firstTextIsTarget) {
                    manual.filterKeys { parseAddress(it)?.isExit == true }
                } else {
                    emptyMap()
                }
                val targetPair = if (baseBefore != baseAfter) baseBefore to baseAfter else inheritedMorphTargetChange
                if (targetPair != null) {
                    manual = remapSide(manual - undecided.keys, morph.by, targetPair.first, targetPair.second, isExit = false) + undecided
                }
                val exitPair = inheritedMorphExitChange
                if (exitPair != null) {
                    val targets = inheritedTargets(nodeAfter, morph.by)
                    manual = remapSide(manual, morph.by, exitPair.first, exitPair.second, isExit = true, targets = targets)
                }
                if (manual == stagger.manual) tp else tp.copy(morph = morph.copy(stagger = stagger.copy(manual = manual)))
            } else {
                tp
            }
        }

        return nodeAfter.copy(text = updatedText, builds = updatedBuilds)
    }

    /** [slide] as it is drawn. A return slide stores no nodes: it draws those of its hub's last step. */
    private fun drawn(document: DeckDocument, slide: SlideSpec): SlideSpec =
        if (slide.reprise == null) slide else ZoomNavigation.resolveReprise(slide, document.slides.associateBy { it.id })

    /** The nodes that [slide] draws, by id. */
    private fun drawnNodesById(document: DeckDocument, slide: SlideSpec): Map<String, NodeSpec> =
        collectNodesById(drawn(document, slide).nodes)

    /** Whether a Magic Move ends on the first text of [nodeId] on [slideId] and uses that node's own morph. */
    internal fun arrivesWithOwnMorph(document: DeckDocument, slideId: String, nodeId: String): Boolean {
        val index = document.slides.indexOfFirst { it.id == slideId }
        if (index < 0 || document.slides[index].skipped) return false
        val previous = document.slides.take(index).lastOrNull { !it.skipped } ?: return false
        val transition = previous.transition?.takeIf { it.type == TransitionType.MagicMove } ?: return false
        if (nodeId in transition.text) return false
        val leaving = pairedNode(collectNodesById(document.slides[index].nodes), nodeId, drawnNodesById(document, previous))
        return leaving?.kind == NodeKind.Text
    }

    /**
     * Remaps cross-slide `transition.text[nodeId].stagger.manual` (and inherited cross-slide
     * `text.morph` delays when no transition override is present) whenever editing [nodeId] on
     * [slideId] changes the slide's outgoing last-beat text or incoming beat-0 text. The return slides
     * of [slideId] show the same node, so the transitions next to them follow the text they show.
     */
    internal fun remapCrossSlideTransitionManualDelays(
        documentBefore: DeckDocument,
        documentAfter: DeckDocument,
        slideId: String,
        nodeId: String,
        oldText: String,
        newText: String,
        remap: (manual: Map<String, Int>, by: FragmentUnit, isExit: Boolean) -> ManualDelayRemapResult,
        noticesOut: MutableList<ManualDelayRemapNotice>,
    ): DeckDocument =
        // Last slide first: when a transition joins two of them, the pieces that arrive are remapped before
        // those that leave, which need the new arriving text to tell the two apart.
        documentAfter.slides.filter { it.id == slideId || it.reprise == slideId }.asReversed().fold(documentAfter) { document, slide ->
            remapTransitionsNextTo(documentBefore, document, slide.id, nodeId, oldText, newText, remap, noticesOut)
        }

    /** [remapCrossSlideTransitionManualDelays] for the transitions into and out of one slide that shows [nodeId]. */
    private fun remapTransitionsNextTo(
        documentBefore: DeckDocument,
        documentAfter: DeckDocument,
        slideId: String,
        nodeId: String,
        oldText: String,
        newText: String,
        remap: (manual: Map<String, Int>, by: FragmentUnit, isExit: Boolean) -> ManualDelayRemapResult,
        noticesOut: MutableList<ManualDelayRemapNotice>,
    ): DeckDocument {
        val slideIdx = documentAfter.slides.indexOfFirst { it.id == slideId }
        if (slideIdx < 0) return documentAfter
        val slideBefore = documentBefore.slides.firstOrNull { it.id == slideId }?.let { drawn(documentBefore, it) } ?: return documentAfter
        val slideAfter = drawn(documentAfter, documentAfter.slides[slideIdx])
        val nodeBefore = collectNodesById(slideBefore.nodes)[nodeId] ?: return documentAfter
        val nodesAfter = collectNodesById(slideAfter.nodes)
        val nodeAfter = nodesAfter[nodeId] ?: return documentAfter
        if (nodeBefore.kind != NodeKind.Text || nodeAfter.kind != NodeKind.Text) return documentAfter

        val nextNodes = documentAfter.slides.drop(slideIdx + 1).firstOrNull { !it.skipped }?.let { drawnNodesById(documentAfter, it) }.orEmpty()
        val nextNode = pairedNode(nodesAfter, nodeId, nextNodes)
        // `transition.text` has the arriving node's id, which differs from [nodeId] when a `match` key pairs them.
        val outgoingId = nextNode?.id ?: nodeId.takeIf { it !in nextNodes }

        // The text the outgoing transition ends on.
        val arrivingText = nextNode
            ?.takeIf { it.kind == NodeKind.Text }
            ?.let { JsonMergePatch.resolveNodeAtBeat(it, 0).text?.value?.plainText }.orEmpty()

        fun remapManual(
            manual: Map<String, Int>,
            by: FragmentUnit,
            before: String,
            after: String,
            isExit: Boolean,
        ): Map<String, Int> {
            if (manual.isEmpty() || before == after) return manual
            val remapKeys = { keys: Map<String, Int> ->
                if (before == oldText && after == newText) {
                    remap(keys, by, isExit)
                } else {
                    remapForReplacement(before, after, keys, by, isExit)
                }
            }
            val res = if (isExit) {
                ManualDelayKeys.remapExits(manual, ManualDelayKeys.targetAddresses(arrivingText, by), remapKeys)
            } else {
                remapKeys(manual)
            }
            noticesOut += res.notices
            return res.updatedManual
        }

        fun updateTransitionMorph(
            slide: SlideSpec,
            arrivingId: String?,
            before: String,
            after: String,
            isExit: Boolean,
        ): SlideSpec {
            val tr = slide.transition ?: return slide
            if (arrivingId == null) return slide
            val morph = tr.text[arrivingId] ?: return slide
            val stagger = morph.stagger ?: return slide
            val updatedManual = remapManual(stagger.manual, morph.by, before, after, isExit)
            if (updatedManual == stagger.manual) return slide
            val updatedTextMap = LinkedHashMap(tr.text).apply {
                put(arrivingId, morph.copy(stagger = stagger.copy(manual = updatedManual)))
            }
            return slide.copy(transition = tr.copy(text = updatedTextMap))
        }

        fun updateNodeInheritedMorph(
            slide: SlideSpec,
            targetNodeId: String,
            before: String,
            after: String,
            isExit: Boolean,
            onlyWhenNoChangeBuilds: Boolean = false,
        ): SlideSpec {
            fun keysOfSide(manual: Map<String, Int>?) = manual.orEmpty().filterKeys { (parseAddress(it)?.isExit == true) == isExit }
            // The edited node's own delays can be next to a return slide too. They follow one edit only once.
            val original = documentBefore.slides.firstOrNull { it.id == slide.id }
                ?.let { collectNodesById(it.nodes)[targetNodeId] }?.text?.morph?.stagger?.manual

            fun rewrite(nodes: List<NodeSpec>): List<NodeSpec> = nodes.map { n ->
                val updatedNode = if (n.id == targetNodeId && n.text != null && (!onlyWhenNoChangeBuilds || n.builds.none { it is Build.Change })) {
                    val morph = n.text.morph
                    val stagger = morph?.stagger
                    if (morph != null && stagger != null && stagger.manual.isNotEmpty() && keysOfSide(stagger.manual) == keysOfSide(original)) {
                        val updatedManual = remapManual(stagger.manual, morph.by, before, after, isExit)
                        if (updatedManual == stagger.manual) {
                            n
                        } else {
                            n.copy(text = n.text.copy(morph = morph.copy(stagger = stagger.copy(manual = updatedManual))))
                        }
                    } else {
                        n
                    }
                } else {
                    n
                }
                when {
                    updatedNode.stack != null -> updatedNode.copy(stack = updatedNode.stack.copy(children = rewrite(updatedNode.children)))
                    updatedNode.row != null -> updatedNode.copy(row = updatedNode.row.copy(children = rewrite(updatedNode.children)))
                    updatedNode.column != null -> updatedNode.copy(column = updatedNode.column.copy(children = rewrite(updatedNode.children)))
                    updatedNode.loupe != null -> updatedNode.copy(loupe = updatedNode.loupe.copy(children = rewrite(updatedNode.children)))
                    else -> updatedNode
                }
            }
            return slide.copy(nodes = rewrite(slide.nodes))
        }

        // Only a Magic Move plays a node's own morph between two slides. After another transition those
        // delays belong to the changes on the node's own slide, whose text is not edited here.
        fun leavesByMagicMove(slide: SlideSpec) =
            (slide.transition ?: documentAfter.themeTransition(themeName = null))?.type == TransitionType.MagicMove

        val updatedSlides = documentAfter.slides.toMutableList()
        var changed = false

        // 1. Outgoing transition from `slideId` (uses `slideId`'s last beat as exit source).
        val lastBeatBefore = slideBefore.beats.lastIndex.coerceAtLeast(0)
        val lastBeatAfter = slideAfter.beats.lastIndex.coerceAtLeast(0)
        val beforeFromText = JsonMergePatch.resolveNodeAtBeat(nodeBefore, lastBeatBefore).text?.value?.plainText.orEmpty()
        val afterFromText = JsonMergePatch.resolveNodeAtBeat(nodeAfter, lastBeatAfter).text?.value?.plainText.orEmpty()
        if (beforeFromText != afterFromText) {
            val remappedOut = updateTransitionMorph(updatedSlides[slideIdx], outgoingId, beforeFromText, afterFromText, isExit = true)
            if (remappedOut !== updatedSlides[slideIdx]) {
                updatedSlides[slideIdx] = remappedOut
                changed = true
            } else if (
                !slideAfter.skipped && nextNode != null && nextNode.id !in slideAfter.transition?.text.orEmpty() && leavesByMagicMove(slideAfter)
            ) {
                val nextIdx = ((slideIdx + 1) until updatedSlides.size).firstOrNull { !updatedSlides[it].skipped }
                if (nextIdx != null) {
                    if (nextNode.kind == NodeKind.Text) {
                        if (nextNode.text?.morph != null) {
                            val remappedNext = updateNodeInheritedMorph(
                                slide = updatedSlides[nextIdx],
                                targetNodeId = nextNode.id,
                                before = beforeFromText,
                                after = afterFromText,
                                isExit = true,
                            )
                            if (remappedNext !== updatedSlides[nextIdx]) {
                                updatedSlides[nextIdx] = remappedNext
                                changed = true
                            }
                        } else {
                            val remappedSelf = updateNodeInheritedMorph(
                                slide = updatedSlides[slideIdx],
                                targetNodeId = nodeId,
                                before = beforeFromText,
                                after = afterFromText,
                                isExit = true,
                                onlyWhenNoChangeBuilds = true,
                            )
                            if (remappedSelf !== updatedSlides[slideIdx]) {
                                updatedSlides[slideIdx] = remappedSelf
                                changed = true
                            }
                        }
                    }
                }
            }
        }

        // 2. Incoming transition into `slideId` from nearest preceding active slide (uses `slideId` beat 0 as target).
        if (!slideAfter.skipped) {
            val prevIdx = (slideIdx - 1 downTo 0).firstOrNull { !updatedSlides[it].skipped }
            if (prevIdx != null) {
                val beforeToText = JsonMergePatch.resolveNodeAtBeat(nodeBefore, 0).text?.value?.plainText.orEmpty()
                val afterToText = JsonMergePatch.resolveNodeAtBeat(nodeAfter, 0).text?.value?.plainText.orEmpty()
                if (beforeToText != afterToText) {
                    val prevNode = pairedNode(nodesAfter, nodeId, drawnNodesById(documentAfter, updatedSlides[prevIdx]))
                    val remappedPrev = updateTransitionMorph(updatedSlides[prevIdx], nodeId, beforeToText, afterToText, isExit = false)
                    if (remappedPrev !== updatedSlides[prevIdx]) {
                        updatedSlides[prevIdx] = remappedPrev
                        changed = true
                    } else if (
                        prevNode != null && updatedSlides[prevIdx].transition?.text?.containsKey(nodeId) != true &&
                        nodeAfter.text?.morph == null && leavesByMagicMove(updatedSlides[prevIdx])
                    ) {
                        val remappedPrevNode = updateNodeInheritedMorph(
                            slide = updatedSlides[prevIdx],
                            targetNodeId = prevNode.id,
                            before = beforeToText,
                            after = afterToText,
                            isExit = false,
                            onlyWhenNoChangeBuilds = true,
                        )
                        if (remappedPrevNode !== updatedSlides[prevIdx]) {
                            updatedSlides[prevIdx] = remappedPrevNode
                            changed = true
                        }
                    }
                }
            }
        }

        return if (changed) documentAfter.copy(slides = updatedSlides) else documentAfter
    }

    private fun mapOldBuildIndices(
        nodeBefore: NodeSpec,
        nodeAfter: NodeSpec,
        editedBeat: Int,
    ): List<Int?> {
        if (editedBeat > 0) {
            if (nodeAfter.builds.size == nodeBefore.builds.size) {
                return List(nodeAfter.builds.size) { it }
            }
            val insertIdx = nodeBefore.builds.indexOfFirst { it is Build.Change && it.beat > editedBeat }
                .let { if (it >= 0) it else nodeBefore.builds.size }
            return List(nodeAfter.builds.size) { newIdx ->
                when {
                    newIdx < insertIdx -> newIdx
                    newIdx == insertIdx -> null
                    else -> newIdx - 1
                }
            }
        }
        val result = ArrayList<Int?>(nodeAfter.builds.size)
        var oldCursor = 0
        for (afterBuild in nodeAfter.builds) {
            if (afterBuild !is Build.Change) {
                while (oldCursor < nodeBefore.builds.size && nodeBefore.builds[oldCursor] != afterBuild) {
                    oldCursor++
                }
            } else {
                while (oldCursor < nodeBefore.builds.size) {
                    val cand = nodeBefore.builds[oldCursor]
                    if (
                        cand is Build.Change &&
                        cand.beat == afterBuild.beat &&
                        cand.id == afterBuild.id &&
                        cand.path == afterBuild.path &&
                        cand.morph == afterBuild.morph &&
                        cand.after == afterBuild.after &&
                        cand.delayMs == afterBuild.delayMs &&
                        cand.durationMs == afterBuild.durationMs &&
                        cand.curve == afterBuild.curve &&
                        afterBuild.set.keys.all { it in cand.set }
                    ) {
                        break
                    }
                    oldCursor++
                }
            }
            result += oldCursor.takeIf { it < nodeBefore.builds.size }
            if (oldCursor < nodeBefore.builds.size) oldCursor++
        }
        return result
    }
}
