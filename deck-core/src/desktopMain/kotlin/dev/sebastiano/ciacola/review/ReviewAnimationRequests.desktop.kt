package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.shortcut.StudioActions

/**
 * A request to ask the agent about one animation, from the timeline.
 *
 * [sceneIndex] and [frameIndex] are where the animation starts (its slide and Build Step), the
 * place a stage comment about it would carry. [anchorBoundsInRoot] is the clicked timeline bar or
 * tick in its window's root coordinates; the composer opens next to it when it is in the same
 * window as the stage ([anchorWindowToken] tells), and next to the element on stage otherwise.
 */
data class ReviewAnimationRequest(
    val animation: ReviewAnimationRef,
    val sceneIndex: Int,
    val frameIndex: Int,
    val anchorBoundsInRoot: Rect? = null,
    val anchorWindowToken: Any? = null,
)

/**
 * The "Ask Agent…" context-menu row for an animation, or null when [requester] is null or
 * [request] is null.
 */
fun askAgentAboutAnimationEntry(
    requester: ReviewAgentRequester?,
    request: ReviewAnimationRequest?,
): CiacolaContextMenuEntry.Action? {
    if (requester == null || request == null) return null
    return CiacolaContextMenuEntry.Action(
        label = StudioActions.AskAgent.title,
        testTag = "ciacola-context-ask-agent-animation",
    ) { requester.askAboutAnimation(request) }
}
