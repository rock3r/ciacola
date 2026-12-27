package dev.sebastiano.ciacola.ui

/**
 * The number in [text] that was pasted into a field which shows [unit], without the spaces around it and
 * without its unit: `120 px` is `120`. A field that shows no unit takes `px`, the unit of the slide.
 * `null` when anything else is left: another unit would change what the number means.
 */
internal fun pastedNumber(text: String, unit: String): String? =
    text.trim().removeUnit(unit.ifEmpty { "px" }).takeIf { it.toDoubleOrNull() != null }

private fun String.removeUnit(unit: String): String =
    if (endsWith(unit, ignoreCase = true)) dropLast(unit.length).trimEnd() else this
