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
    if (new.size > step && old.take(step + 1) == new.take(step + 1)) return step
    val fromStep = old.drop(step)
    if (new.size >= fromStep.size && new.takeLast(fromStep.size) == fromStep) return new.size - fromStep.size
    if (old[step] != null && old.count { it == old[step] } == 1) {
        new.indices.singleOrNull { new[it] == old[step] }?.let { return it }
    }
    // As many steps as before: the note itself changed.
    return step.takeIf { sameCount }
}

private fun String?.comparableNote(): String? = this?.trimEnd()?.takeIf { it.isNotBlank() }
