package dev.sebastiano.ciacola.review

/**
 * Something the author can do with one review comment, from its pin popup or its Review panel card.
 * Labels use sentence case, the same on both surfaces.
 */
internal enum class PinAction(val label: String) {
    /** Dismiss a comment the agent has applied. */
    Resolve("Resolve"),

    /** Send again after a send failed. */
    Retry("Retry"),

    /** Push a comment that is still waiting, instead of letting an agent pick it up. */
    SendNow("Send now"),

    /** Push a comment again while the agent conversation still has it. */
    SendAgain("Send again"),

    /** Configure the agent conversation that Send pushes to. */
    SetAgent("Set agent…"),

    /** Hand a comment an agent took back, for when that agent has stopped. */
    TakeBack("Take back from agent"),

    /** Record a comment as applied by hand. */
    MarkApplied("Mark as applied"),

    /** Delete a comment that has not been applied, after a confirmation. */
    Discard("Discard…"),
}

/**
 * What a comment offers, on its pin popup and on its Review panel card alike: at most one [primary]
 * button, shown only when it is the obvious next step, and the rarely used rest in an [overflow] menu.
 */
internal data class PinActions(val primary: PinAction?, val overflow: List<PinAction>)

/**
 * Works out [PinActions] for a comment in [status].
 *
 * @param claimed an agent has taken the comment and has not reported back yet.
 * @param pushAvailable a push command exists on this machine.
 * @param agentConfigured a conversation to push to is configured.
 */
internal fun pinActionsFor(
    status: ReviewCommentStatus,
    claimed: Boolean,
    pushAvailable: Boolean,
    agentConfigured: Boolean,
): PinActions {
    if (status == ReviewCommentStatus.Applied) return PinActions(PinAction.Resolve, emptyList())
    val canPush = pushAvailable && agentConfigured
    val setAgent = if (pushAvailable && !agentConfigured) PinAction.SetAgent else null
    if (claimed) {
        // The agent has it: there is nothing to press, only ways out if that agent has stopped.
        return PinActions(null, listOf(PinAction.TakeBack, PinAction.MarkApplied, PinAction.Discard))
    }
    return when (status) {
        ReviewCommentStatus.Failed -> PinActions(
            primary = if (canPush) PinAction.Retry else null,
            overflow = listOfNotNull(setAgent, PinAction.MarkApplied, PinAction.Discard),
        )
        ReviewCommentStatus.Queued -> PinActions(
            primary = null,
            overflow = listOfNotNull(
                if (canPush) PinAction.SendNow else setAgent,
                PinAction.MarkApplied,
                PinAction.Discard,
            ),
        )
        ReviewCommentStatus.Applying -> PinActions(
            primary = null,
            overflow = listOfNotNull(
                if (canPush) PinAction.SendAgain else null,
                PinAction.MarkApplied,
                PinAction.Discard,
            ),
        )
        ReviewCommentStatus.Applied -> error("handled above")
    }
}
