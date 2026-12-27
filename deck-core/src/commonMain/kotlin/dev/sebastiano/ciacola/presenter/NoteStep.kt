package dev.sebastiano.ciacola.presenter

/**
 * The Build Step that a note belongs to after the steps of its slide may have changed, for example because
 * another program saved the deck while the author was typing the note. A step has no id, only a number.
 *
 * [before] holds the note of each step from the time when the author opened [step], and [after] the notes now.
 * The step is where it was when the notes up to it are the same, or counted from the end when the notes after it
 * are. If not, the step with the same note is the one. `null` means that the step cannot be found: a note that is
 * saved by its number would then replace the note of another step.
 */
fun stepOfNote(before: List<String?>, step: Int, after: List<String?>): Int? {
    if (step !in before.indices) return null
    val old = before.map { it.comparableNote() }
    val new = after.map { it.comparableNote() }
    val sameCount = old.size == new.size
    if (sameCount && old[step] == new[step]) return step
    // As many steps as before: the note itself changed.
    return sameStep(old, step, new) ?: step.takeIf { sameCount }
}

/**
 * The place in [after] of the Build Step that was at [step] in [before]. Both lists hold what each step has, and
 * `null` for an empty step. It is the same place when the steps up to it are the same, or the same place counted
 * from the end when the steps after it are. If not, it is the one step with the same content. `null` when none is.
 */
fun <T : Any> sameStep(before: List<T?>, step: Int, after: List<T?>): Int? {
    val content = before.getOrNull(step)
    if (step !in before.indices) return null
    if (after.size > step && before.take(step + 1) == after.take(step + 1)) return step
    val fromStep = before.drop(step)
    if (after.size >= fromStep.size && after.takeLast(fromStep.size) == fromStep) return after.size - fromStep.size
    if (content == null || before.count { it == content } != 1) return null
    return after.indices.singleOrNull { after[it] == content }
}

private fun String?.comparableNote(): String? = this?.trimEnd()?.takeIf { it.isNotBlank() }
