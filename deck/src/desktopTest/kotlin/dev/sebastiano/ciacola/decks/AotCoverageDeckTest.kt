package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.TransitionType
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The AOT coverage deck trains the JDK AOT cache that the app packages ship with. The cache only
 * helps code that the training run plays, so the deck must keep playing every node kind, build
 * effect, transition and registered specimen. When a new one is added, add it to the deck too.
 */
class AotCoverageDeckTest {

    private fun fixture() = listOf(File("docs/decks/aot-coverage.deck.json"), File("../docs/decks/aot-coverage.deck.json"))
        .first { it.isFile }

    private val deck: JsonObject by lazy { Json.parseToJsonElement(fixture().readText()) as JsonObject }

    /** Every value of [key] in every object of the deck, at any depth. */
    private fun valuesOf(key: String): Set<String> {
        val found = mutableSetOf<String>()
        fun walk(element: JsonElement) {
            when (element) {
                is JsonObject -> element.forEach { (k, v) ->
                    if (k == key && v is JsonPrimitive && v.isString) found += v.content
                    walk(v)
                }
                is JsonArray -> element.forEach(::walk)
                else -> Unit
            }
        }
        walk(deck)
        return found
    }

    /** Payload keys of every node of the deck, inside containers and loupes too. */
    private fun nodeKinds(): Set<String> {
        val kinds = mutableSetOf<String>()
        fun walk(nodes: JsonElement?) {
            (nodes as? JsonArray)?.forEach { node ->
                node as JsonObject
                PAYLOADS.filter { it in node }.forEach { kind ->
                    kinds += kind
                    walk((node[kind] as? JsonObject)?.get("children"))
                }
            }
        }
        (deck["slides"] as JsonArray).forEach { walk((it as JsonObject)["nodes"]) }
        return kinds
    }

    @Test
    fun `the coverage deck validates clean`() {
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(fixture().readText()))
        val problems = DeckDocumentCodec.validate(decoded.document, specimens = AllDocumentDecks.allSpecimens).filter {
            it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LintWarning
        }
        assertTrue(problems.isEmpty(), "$problems")
    }

    @Test
    fun `the coverage deck has every node kind`() {
        val missing = PAYLOADS - nodeKinds()
        assertTrue(missing.isEmpty(), "Node kinds missing from the AOT coverage deck: $missing")
    }

    @Test
    fun `the coverage deck plays every build effect`() {
        val used = valuesOf("effect") + valuesOf("unmatchedExit") + valuesOf("unmatchedEnter")
        val missing = BuildEffectRegistry.Standard.all.map { it.id }.toSet() - used
        assertTrue(missing.isEmpty(), "Build effects missing from the AOT coverage deck: $missing")
    }

    @Test
    fun `the coverage deck plays every build kind except clip playback`() {
        // Clip playback needs an animated GIF or WebP asset, and binary assets stay out of Git.
        val missing = setOf("enter", "exit", "emphasis", "change", "sim") - valuesOf("kind")
        assertTrue(missing.isEmpty(), "Build kinds missing from the AOT coverage deck: $missing")
    }

    @Test
    fun `the coverage deck plays every transition`() {
        val all = TransitionType.entries.map { Json.encodeToJsonElement(TransitionType.serializer(), it).jsonPrimitive.content }
        val missing = all.toSet() - valuesOf("type")
        assertTrue(missing.isEmpty(), "Transitions missing from the AOT coverage deck: $missing")
    }

    @Test
    fun `the coverage deck shows every registered specimen`() {
        val missing = AllDocumentDecks.allSpecimens.ids - valuesOf("ref")
        assertTrue(missing.isEmpty(), "Specimens missing from the AOT coverage deck: $missing")
    }

    private companion object {
        val PAYLOADS = setOf(
            "text", "code", "shape", "image", "connector", "specimen", "stack", "row", "column",
            "loupe", "particles", "zoom", "chart", "mark", "table",
        )
    }
}
