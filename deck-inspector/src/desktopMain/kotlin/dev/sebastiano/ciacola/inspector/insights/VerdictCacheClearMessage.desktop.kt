package dev.sebastiano.ciacola.inspector.insights

/**
 * What the Insights settings say after **Clear verdict cache**. [cleared] is how many cached verdicts
 * Studio removed, and [left] how many are still there. Each is `null` when Studio could not read the
 * cache folder. Only a cache that Studio could read is ever called empty.
 */
internal fun verdictCacheClearMessage(cleared: Int?, left: Int?): String = when {
    cleared == null || left == null -> "Could not read the verdict cache, so some cached verdicts may still be there."
    left > 0 && cleared == 0 -> "Could not clear the verdict cache. ${verdictsAre(left)} still there."
    left > 0 -> "Cleared ${verdicts(cleared)}, but ${verdictsAre(left)} still there."
    cleared == 0 -> "Verdict cache is already empty."
    else -> "Cleared ${verdicts(cleared)}."
}

private fun verdicts(count: Int): String = if (count == 1) "1 cached verdict" else "$count cached verdicts"

private fun verdictsAre(count: Int): String = if (count == 1) "${verdicts(count)} is" else "${verdicts(count)} are"
