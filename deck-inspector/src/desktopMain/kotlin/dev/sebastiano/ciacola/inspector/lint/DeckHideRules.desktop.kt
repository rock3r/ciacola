package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.NodeRename
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDocument
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import java.nio.file.Path

/**
 * The rules that hide Insights of one deck, and the sidecar file that keeps them.
 * [DocumentDeckLintController] owns it and shows its state.
 */
internal class DeckHideRules(
    private val store: DeckDocumentStore,
    private val deckDir: () -> Path?,
    private val assetsDir: () -> Path?,
    ignoreStore: InsightsIgnoreStore?,
) {
    private var ignoreStoreBacking: InsightsIgnoreStore? by mutableStateOf(ignoreStore)

    var ignoreStore: InsightsIgnoreStore?
        get() = ignoreStoreBacking
        set(value) {
            if (ignoreStoreBacking !== value) {
                ignoreStoreBacking = value
                ignoreRevision++
                reloadHideRules()
            }
        }

    var hideRules: InsightsIgnoreDocument by mutableStateOf(InsightsIgnoreDocument.Empty)

    private val hideRuleFollower = HideRuleFollower()

    /** Why the hide rules of a renamed element are not saved yet, for the Issues list; `null` when they are. */
    var hideRulesNotice: String? by mutableStateOf(null)
        private set

    var ignoreRevision: Long by mutableLongStateOf(0L)
        private set

    fun effectiveIgnoreStore(): InsightsIgnoreStore? =
        ignoreStore ?: DocumentDeckStructuralInsights.resolveDefaultIgnoreStore(
            deckId = store.document.id,
            deckDir = deckDir(),
            assetsDir = assetsDir(),
        )

    fun loadSuppressedIgnores(): InsightsIgnoreDecodeResult {
        val resolved = effectiveIgnoreStore() ?: return InsightsIgnoreDecodeResult.Loaded(InsightsIgnoreDocument.Empty)
        return resolved.loadWithResult()
    }

    fun reloadHideRules() {
        val loaded = loadHideRulesDocument()
        if (loaded != hideRules) hideRules = loaded
    }

    fun loadHideRulesDocument(): InsightsIgnoreDocument =
        hideRuleFollower.withWaiting {
            (loadSuppressedIgnores() as? InsightsIgnoreDecodeResult.Loaded)?.document ?: InsightsIgnoreDocument.Empty
        }

    fun follow(rename: NodeRename) = hideRuleFollower.add(rename)

    fun saveFollowedHideRules() {
        if (!hideRuleFollower.isWaiting) return
        hideRulesNotice = hideRuleFollower.save(effectiveIgnoreStore())
        ignoreRevision++
        reloadHideRules()
    }

    fun suppressInsight(
        issue: DocumentLintIssue,
        scope: InsightsIgnoreScope,
        note: String? = null,
    ): InsightsIgnoreUpdateResult {
        saveFollowedHideRules()
        val storeTarget = effectiveIgnoreStore()
            ?: return InsightsIgnoreUpdateResult.ReadOnly(HIDING_UNAVAILABLE)
        val entry = InsightsIgnoreEntry(
            rule = issue.code,
            scope = scope,
            slideId = issue.slideId,
            nodeId = issue.nodeId,
            note = note,
        ).normalized()
        if (!entry.isApplicable()) {
            return InsightsIgnoreUpdateResult.Rejected(cannotHideReason(scope))
        }
        val result = storeTarget.update { current ->
            current.copy(ignores = current.ignores + entry)
        }
        if (result is InsightsIgnoreUpdateResult.Updated) {
            ignoreRevision++
            hideRules = hideRuleFollower.withWaiting { result.document }
        }
        return result
    }

    fun unhideInsight(issue: DocumentLintIssue): Boolean {
        saveFollowedHideRules()
        val storeTarget = effectiveIgnoreStore() ?: return false
        val removed = storeTarget.restoreWhere { entry ->
            entry.normalized().matches(issue.code, issue.slideId, issue.nodeId)
        }
        if (!removed) return false
        ignoreRevision++
        reloadHideRules()
        return true
    }
}

/** The scope one-click Hide uses: the element when the finding has one, otherwise the slide. */
fun defaultHideScope(issue: DocumentLintIssue): InsightsIgnoreScope =
    if (issue.nodeId.isNullOrBlank()) InsightsIgnoreScope.Slide else InsightsIgnoreScope.Element

internal fun isHiddenBy(issue: DocumentLintIssue, rules: InsightsIgnoreDocument): Boolean =
    issue.severity == LintSeverity.Insight &&
        rules.ignores.isNotEmpty() &&
        rules.isIgnored(rule = issue.code, slideId = issue.slideId, nodeId = issue.nodeId)
