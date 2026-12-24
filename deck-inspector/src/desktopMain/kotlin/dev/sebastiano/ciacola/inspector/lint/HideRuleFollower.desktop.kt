package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.NodeRename
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDocument
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult

/**
 * Gives the hide rules of a renamed element its new id. Only rules for an element name one; rules for a
 * slide or the deck stay as they are.
 *
 * A rename waits here until its rules are on disk. When the file cannot be written, the next [save]
 * tries again, and [withWaiting] shows the rules as they will be.
 *
 * The new id can be one that a deleted element had, whose rules are still in the file. The undo of the
 * rename then leaves those rules on that id, and moves only the rules of the renamed element back.
 */
internal class HideRuleFollower {
    /** A [rename] to an id that already had rules. [before] has the rules of both ids, by slide and rule. */
    private class Joined(val rename: NodeRename, val before: Map<Pair<String?, String>, List<InsightsIgnoreEntry>>)

    private class Followed(val rules: InsightsIgnoreDocument, val joined: List<Joined>)

    // A rename can be added on any thread, and a slide check reads the rules off the UI thread.
    private val lock = Any()
    private var waiting: List<NodeRename> = emptyList()
    private var joined: List<Joined> = emptyList()

    val isWaiting: Boolean get() = synchronized(lock) { waiting.isNotEmpty() }

    fun add(rename: NodeRename) = synchronized(lock) { waiting = waiting + rename }

    /** The rules that [load] gives, after the renames that are not saved yet. */
    fun withWaiting(load: () -> InsightsIgnoreDocument): InsightsIgnoreDocument {
        // Taken before the file is read: a save in between leaves nothing to rename twice.
        val (renames, known) = synchronized(lock) { waiting to joined }
        val rules = load()
        return if (renames.isEmpty()) rules else follow(renames, rules, known).rules.canonicalized()
    }

    /** Saves the waiting renames to [store]. Returns a sentence for the author when that fails. */
    fun save(store: InsightsIgnoreStore?): String? {
        val (renames, known) = synchronized(lock) { waiting to joined }
        val loaded = (store?.loadWithResult() as? InsightsIgnoreDecodeResult.Loaded)?.document
        var followed = follow(renames, loaded ?: InsightsIgnoreDocument.Empty, known)
        // Most renames concern no rule: then the file is not written, and a read-only one is no problem.
        if (store != null && (loaded == null || followed.rules != loaded)) {
            val result = store.update { current -> follow(renames, current, known).also { followed = it }.rules }
            if (result !is InsightsIgnoreUpdateResult.Updated) return NOT_SAVED
        }
        synchronized(lock) {
            joined = followed.joined
            waiting = waiting.drop(renames.size)
        }
        return null
    }

    private fun follow(renames: List<NodeRename>, rules: InsightsIgnoreDocument, known: List<Joined>): Followed =
        renames.fold(Followed(rules, known)) { all, rename -> follow(rename, all) }

    private fun follow(rename: NodeRename, all: Followed): Followed {
        fun InsightsIgnoreEntry.isOn(nodeId: String) =
            scope == InsightsIgnoreScope.Element && slideId in rename.slideIds && this.nodeId == nodeId

        val (own, others) = all.rules.ignores.partition { it.isOn(rename.from) }
        val back = all.joined.lastOrNull {
            it.rename.from == rename.to && it.rename.to == rename.from && it.rename.slideIds == rename.slideIds
        }
        val moved = own.flatMap { back?.before?.get(it.slideId to it.rule) ?: listOf(it.copy(nodeId = rename.to)) }
        val taken = others.filter { it.isOn(rename.to) }
        val joined = when {
            back != null -> all.joined - back
            taken.isNotEmpty() -> all.joined + Joined(rename, (taken + own).groupBy { it.slideId to it.rule })
            else -> all.joined
        }
        // Of two equal rules the last one stays: the one of the element that has the id now.
        return Followed(if (own.isEmpty()) all.rules else all.rules.copy(ignores = others + moved), joined)
    }

    private companion object {
        /** Shown in the Issues list. */
        const val NOT_SAVED = "Could not save the hidden insights of a renamed element. " +
            "Studio tries again the next time you hide an insight or rename an element."
    }
}
