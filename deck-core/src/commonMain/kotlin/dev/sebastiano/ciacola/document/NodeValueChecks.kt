package dev.sebastiano.ciacola.document

/**
 * Checks of single values that hold for a node as authored, and for the same node after a patch: a
 * `change` build's `set`, or a reprise's `overrides`. Each check looks at one state of a node, so a
 * value gets the same check wherever the deck sets it.
 */
internal object NodeValueChecks {

    /** Checks [node] as the deck stores it. [parent] is the container that holds it, or `null` on the slide itself. */
    fun validate(node: NodeSpec, parent: NodeSpec?, address: String, issues: MutableList<DocumentIssue>) {
        TextValueChecks.check(node, address, issues)
        DrawnNumberChecks.check(node, address, issues)
        LayoutNameChecks.check(node, parent, address, issues)
    }

    /** Checks what a patch changed: a problem that [before] has too is reported there, not again at [address]. */
    fun validatePatched(
        before: NodeSpec,
        after: NodeSpec,
        parent: NodeSpec?,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        val found = mutableListOf<DocumentIssue>().also { validate(after, parent, address, it) }
        if (found.isEmpty()) return
        val known = mutableListOf<DocumentIssue>().also { validate(before, parent, address, it) }
        issues += found - known.toSet()
    }
}
