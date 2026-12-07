package dev.sebastiano.ciacola.review

import androidx.compose.runtime.staticCompositionLocalOf
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap

/**
 * Opens the review request composer aimed at one slide element, so the author can ask their coding
 * agent to change it.
 *
 * This is a way *in* to the existing review composer, not another way to send: the composer still
 * owns Send and Queue. Lives in deck-core so every surface that lists elements (stage, layers,
 * timeline) can offer it without depending on deck-review or on the Studio shell.
 */
fun interface ReviewAgentRequester {
    /**
     * Opens the composer at [nodeId], or at the slide when [nodeId] is null. Returns false when it
     * cannot open now (presenting, or a composer is already open).
     */
    fun askAbout(nodeId: String?): Boolean

    /**
     * Opens one composer about every element in [nodeIds], primary first, or about the slide when
     * the list is empty. The default asks about the first element only, for requesters that know
     * one target.
     */
    fun askAboutElements(nodeIds: List<String>): Boolean = askAbout(nodeIds.firstOrNull())

    /**
     * Opens the composer about one animation (a build, a transition or a Build Step), next to the
     * timeline item that asked. Returns false when it cannot open now, or when this requester does
     * not handle animations (the default).
     */
    fun askAboutAnimation(request: ReviewAnimationRequest): Boolean = false
}

/** The Studio's [ReviewAgentRequester], provided for every Studio window; null outside Studio. */
val LocalReviewAgentRequester = staticCompositionLocalOf<ReviewAgentRequester?> { null }

/** The "Ask Agent…" context-menu row for [nodeId], or null when there is no [requester]. */
fun askAgentContextMenuEntry(
    requester: ReviewAgentRequester?,
    nodeId: String?,
    keymap: StudioKeymap = StudioKeymap.Default,
): CiacolaContextMenuEntry.Action? = askAgentContextMenuEntry(requester, listOfNotNull(nodeId), keymap)

/**
 * The "Ask Agent…" context-menu row about every element in [nodeIds] (primary first), or null when
 * there is no [requester]. Several ids open one composer about all of them; an empty list asks
 * about the slide.
 */
fun askAgentContextMenuEntry(
    requester: ReviewAgentRequester?,
    nodeIds: List<String>,
    keymap: StudioKeymap = StudioKeymap.Default,
): CiacolaContextMenuEntry.Action? {
    if (requester == null) return null
    return CiacolaContextMenuEntry.Action(
        label = StudioActions.AskAgent.title,
        shortcutHint = keymap.shortcutText(StudioActions.AskAgent),
        testTag = "ciacola-context-ask-agent",
    ) {
        if (nodeIds.size > 1) requester.askAboutElements(nodeIds) else requester.askAbout(nodeIds.firstOrNull())
    }
}

/**
 * [entries] followed by a divider and "Ask Agent…" for [nodeId]. Unchanged when there is no
 * [requester], so a surface can call this unconditionally.
 */
fun withAskAgentEntry(
    entries: List<CiacolaContextMenuEntry>,
    requester: ReviewAgentRequester?,
    nodeId: String?,
): List<CiacolaContextMenuEntry> =
    joinContextMenuSections(listOf(entries, listOfNotNull(askAgentContextMenuEntry(requester, nodeId))))
