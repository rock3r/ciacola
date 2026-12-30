package dev.sebastiano.ciacola.inspector.insights

/**
 * What the Insights settings say after **Clear Saved Results**. [cleared] is how many saved results
 * Studio removed, and [left] how many are still there. Each is `null` when Studio could not read the
 * cache folder. Only a cache that Studio could read is ever called empty.
 */
internal fun verdictCacheClearMessage(cleared: Int?, left: Int?): String = when {
    cleared == null || left == null -> "Could not read the saved results, so some saved results may still be there."
    left > 0 && cleared == 0 -> "Could not clear the saved results. ${verdictsAre(left)} still there."
    left > 0 -> "Cleared ${verdicts(cleared)}, but ${verdictsAre(left)} still there."
    cleared == 0 -> "There are no saved results to clear."
    else -> "Cleared ${verdicts(cleared)}."
}

private fun verdicts(count: Int): String = if (count == 1) "1 saved result" else "$count saved results"

private fun verdictsAre(count: Int): String = if (count == 1) "${verdicts(count)} is" else "${verdicts(count)} are"
