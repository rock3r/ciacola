package dev.bnorm.storyboard.easel.overview

/**
 * This text as slide search compares it: without accents and in one letter case, so `perche` finds
 * `Perché`. An accent stored as a separate mark counts the same as one that is part of its letter.
 */
fun String.foldForSlideSearch(): String = buildString {
    for (char in this@foldForSlideSearch.decomposeAccents()) {
        // Through upper case first, as in an ignoreCase comparison, so "ς" and "σ" are equal too.
        if (!char.isAccentMark()) append(char.uppercaseChar().lowercaseChar())
    }
}

/** Whether this is one of the marks that [decomposeAccents] splits off a letter. */
internal fun Char.isAccentMark(): Boolean = this in '\u0300'..'\u036F'

/** Splits every accented letter into its letter and a separate mark (Unicode NFD). */
internal expect fun String.decomposeAccents(): String
