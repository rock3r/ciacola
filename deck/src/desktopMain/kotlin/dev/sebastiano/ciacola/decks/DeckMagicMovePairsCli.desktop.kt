package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import java.io.PrintStream

/**
 * `--magic-move-pairs`: prints, for each Magic Move boundary of a deck, the elements that travel.
 *
 * One line per pair: the two slide ids, the pairing key, the node kind, and whether the key came
 * from a `match` key or from equal ids. It prints ids only, never slide text.
 */
internal object DeckMagicMovePairsCli {

    const val FLAG: String = "--magic-move-pairs"

    fun handles(args: Array<String>): Boolean = FLAG in args

    /** The `--deck` and `--dir` values [run] uses. */
    internal fun deckArgs(args: Array<String>): Pair<String?, String?> =
        args.firstOrNull { it.startsWith("--deck=") }?.removePrefix("--deck=") to
            args.firstOrNull { it.startsWith("--dir=") }?.removePrefix("--dir=")

    /** The error [run] reports for [args] before it does any work, or null. */
    internal fun argumentError(args: Array<String>): String? {
        if (asksForHelp(args)) return null
        val unknown = args.firstOrNull { it != FLAG && !it.startsWith("--deck=") && !it.startsWith("--dir=") }
        return when {
            unknown != null -> "Unknown flag: $unknown. $FLAG takes --deck=<id|path> and --dir=<decks folder>"
            emptyOptionError(args) != null -> emptyOptionError(args)
            deckArgs(args).first.isNullOrBlank() -> "$FLAG needs --deck=<id|path>"
            else -> null
        }
    }

    private fun asksForHelp(args: Array<String>): Boolean = "--help" in args || "-h" in args

    fun run(args: Array<String>, out: PrintStream = System.out): Int {
        if (asksForHelp(args)) {
            out.println("Usage: ${CiacolaCommand.current().prefix} magic-move-pairs --deck=<id|path> [--dir=<decks folder>]")
            out.println("Prints the elements that travel in each Magic Move of the deck. It prints ids only.")
            return 0
        }
        argumentError(args)?.let { problem ->
            System.err.println("Error: $problem")
            return 1
        }
        val (deckArg, dirArg) = deckArgs(args)
        val resolved = runCatching { DeckAgentCli.resolveAndDecodeDeck(deckArg.orEmpty(), dirArg) }.getOrElse { err ->
            System.err.println("Error: ${err.message ?: "Failed to open deck"}")
            return 1
        }
        val doc = when (val decoded = resolved.decodeResult) {
            is DeckDecodeResult.Success -> decoded.document
            is DeckDecodeResult.ReadOnlyNewerFormat -> {
                System.err.println("Error: ${decoded.message}")
                return 1
            }
            is DeckDecodeResult.Failure -> {
                printDeckErrors(resolved.source, decoded.errors)
                return 1
            }
        }
        printPairs(doc, out)
        return 0
    }

    /** Writes the pair report for [doc] to [out]. */
    fun printPairs(doc: DeckDocument, out: PrintStream) {
        val theme = doc.defaultTheme?.let { doc.themes[it] } ?: doc.themes.values.firstOrNull()
        // A reprise declares no nodes: it plays with its hub's, so pair those.
        val slides = ZoomNavigation.resolveReprises(doc).slides.filterNot { it.skipped }
        var boundaries = 0
        for ((from, to) in slides.zipWithNext()) {
            val transition = from.transition ?: theme?.motion?.transition
            if (transition?.type != TransitionType.MagicMove) continue
            boundaries++
            val pairs = CrossSlideGeometry.matchCrossSlidePairs(from, to, doc.stage).pairs
            out.println("${from.id} -> ${to.id}: ${pairs.size} pair(s)")
            val toNodes = flatten(to)
            for (pair in pairs) {
                val toNode = toNodes[pair.nodeId]
                val source = if (toNode?.match != null) "match" else "id"
                val key = toNode?.match ?: pair.nodeId
                val ids = if (pair.fromNodeId == pair.nodeId) pair.nodeId else "${pair.fromNodeId} -> ${pair.nodeId}"
                out.println("  key=$key kind=${pair.kind.name.lowercase()} source=$source ids=$ids")
            }
        }
        if (boundaries == 0) out.println("No Magic Move boundaries.")
    }

    private fun flatten(slide: SlideSpec): Map<String, NodeSpec> {
        val out = HashMap<String, NodeSpec>()
        fun walk(nodes: List<NodeSpec>) {
            for (n in nodes) {
                out[n.id] = n
                walk(n.children)
            }
        }
        walk(slide.nodes)
        return out
    }
}
