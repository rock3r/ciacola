package dev.sebastiano.ciacola.document

/**
 * Lint for the highlighted lines of a code node, as stored and after each change of the code.
 *
 * `CODE_HIGHLIGHT_LINE_MISSING`: the code has no line with that number, so the stage highlights nothing for it.
 */
internal object CodeHighlightLineValidation {

    fun validate(node: NodeSpec, addr: String, issues: MutableList<DocumentIssue>) {
        val stored = node.code ?: return
        val reported = HashSet<Int>()
        fun check(code: CodePayload, address: String, beat: Int?) {
            val lineCount = code.value.lineSequence().count()
            val missing = code.highlightLines.filter { it !in 0 until lineCount && reported.add(it) }
            if (missing.isEmpty()) return
            issues += DocumentIssue(
                severity = IssueSeverity.LintWarning,
                code = "CODE_HIGHLIGHT_LINE_MISSING",
                address = address,
                message = "'highlightLines' of '${node.id}' has ${missing.joinToString()}, but the lines of the code are 0 to ${lineCount - 1}.",
                nodeId = node.id,
                beat = beat,
            )
        }
        check(stored, addr, beat = null)
        for ((index, build) in node.builds.withIndex()) {
            if (build !is Build.Change || "code" !in build.set) continue
            // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
            val code = runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull()?.code ?: continue
            check(code, build.id?.let { "$addr#$it" } ?: "$addr#builds[$index]", build.beat)
        }
    }
}
