package dev.sebastiano.ciacola.document

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The effect table in section 5 of `docs/DECK-SCHEMA.md` says what [BuildEffectRegistry.Standard] declares.
 *
 * The table is written by hand. An argument reads `` `name` (notes, `default`) ``: its default is the value
 * after the word "default", or else the last value in the brackets. An argument without a default value, such
 * as the `fonts` of `fontCycle`, is only checked by name. Everything after the first full stop is free text.
 */
class EffectTableDocsTest {
    private class Row(cells: List<String>) {
        val id = cells[0].codes().first()
        val facts = mapOf(
            "emphasis only" to cells[0].contains("(emphasis)").toString(),
            "tier" to cells[1],
            "kinds" to if (cells[2].startsWith("All")) "All" else cells[2].codes().sorted().toString(),
            "piece delivery" to cells[3],
            "directions" to if (cells[4].startsWith("8-way")) "8-way" else cells[4].codes().sorted().toString(),
            "duration" to cells[5].codes().first(),
        )
        val args: Map<String, String> = documentedArgs(cells[6])
    }

    @Test
    fun theEffectTableMatchesTheRegistry() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val rows = File(root, "docs/DECK-SCHEMA.md").readLines()
            .dropWhile { !it.startsWith("## 5. Build Effects") }.drop(1)
            .takeWhile { !it.startsWith("#") }
            .filter { it.startsWith("| `") }
            .map { line -> Row(line.trim('|', ' ').split(" | ").map(String::trim)) }
        val effects = BuildEffectRegistry.Standard.all
        assertEquals(effects.map { it.id }.sorted(), rows.map { it.id }.sorted(), "one row for each effect")

        val differences = effects.flatMap { effect ->
            val row = rows.single { it.id == effect.id }
            val facts = effect.facts().mapNotNull { (name, declared) -> difference(name, declared, row.facts[name]) }
            val declaredArgs = effect.args.associate { it.name to effect.defaultOf(it) }
            val args = (declaredArgs.keys + row.args.keys).mapNotNull { name ->
                val documented = row.args[name]
                if (documented != null && name in declaredArgs && declaredArgs[name] == null) null
                else difference("`$name`", if (name in declaredArgs) declaredArgs[name] ?: "an argument" else null, documented)
            }
            (facts + args).map { "${effect.id}: $it" }
        }
        assertEquals("", differences.joinToString("\n"), "docs/DECK-SCHEMA.md, section 5, differs from the code")
    }

    private fun difference(name: String, declared: String?, documented: String?): String? =
        if (declared == documented) null else "$name is ${declared ?: "not declared"}, the table says ${documented ?: "nothing"}"

    private fun BuildEffectDeclaration.facts() = mapOf(
        "emphasis only" to isEmphasis.toString(),
        "tier" to tier.name,
        "kinds" to if (supportedNodeKinds == NodeKind.entries.toSet()) "All" else supportedNodeKinds.map { it.payloadKey }.sorted().toString(),
        "piece delivery" to if (supportsPieceDelivery) "Yes" else "No",
        "directions" to if (supportedDirections == EIGHT_WAY) "8-way" else supportedDirections.sorted().toString(),
        "duration" to "$defaultDurationMs ms",
    )

    /** The default of [spec] as the table writes it, or `null` when it has none to write. */
    private fun BuildEffectDeclaration.defaultOf(spec: ParamSpec<*>): String? {
        val exit = exitDefaults[spec.name]
        return when {
            exit != null -> "enter ${number(spec.defaultValue as Float)}, exit ${number(exit)}"
            spec is ParamSpec.ColorParam && spec.themeToken != null -> "the slide's ${spec.themeToken}"
            spec is ParamSpec.ColorParam -> "#" + (spec.defaultValue.value shr 32).toString(16).uppercase().removePrefix("FF")
            spec is ParamSpec.FloatParam -> number(spec.defaultValue)
            else -> spec.defaultValue.toString().ifEmpty { null }
        }
    }

    private companion object {
        val EIGHT_WAY = setOf("left", "right", "up", "down", "upLeft", "upRight", "downLeft", "downRight")
        val CODE = Regex("`([^`]+)`")
        val ARG_START = Regex("`([A-Za-z]+)` \\(")
        val NAMED_DEFAULT = Regex("default (the slide's \\w+|`[^`]+`)")
        val ENTER_EXIT = Regex("`enter` `([^`]+)`, `exit` `([^`]+)`")

        fun String.codes(): List<String> = CODE.findAll(this).map { it.groupValues[1] }.toList()

        fun number(value: Float): String = value.toBigDecimal().stripTrailingZeros().toPlainString()

        /** Name and default of each argument in [cell]. A bracket inside a note belongs to that note. */
        fun documentedArgs(cell: String): Map<String, String> {
            val args = linkedMapOf<String, String>()
            var from = 0
            while (true) {
                val start = ARG_START.find(cell, from) ?: return args
                if (". " in cell.substring(from, start.range.first)) return args
                var depth = 1
                var end = start.range.last + 1
                while (depth > 0) {
                    when (cell[end++]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                }
                args[start.groupValues[1]] = documentedDefault(cell.substring(start.range.last + 1, end - 1))
                from = end
            }
        }

        fun documentedDefault(notes: String): String {
            ENTER_EXIT.find(notes)?.let { return "enter ${it.groupValues[1]}, exit ${it.groupValues[2]}" }
            val named = NAMED_DEFAULT.find(notes)?.groupValues?.get(1)
            return named?.trim('`') ?: notes.codes().lastOrNull() ?: "no default"
        }
    }
}
