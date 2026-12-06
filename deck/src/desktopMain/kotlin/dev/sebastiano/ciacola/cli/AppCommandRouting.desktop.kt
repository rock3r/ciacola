package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.capture.CaptureJson
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.decks.DeckCliTool
import java.io.File

/**
 * Decides which commands a running app may run for the command line, and which deck they read.
 *
 * Only commands that read one deck and write nothing but their own output run in the app: lint,
 * magic-move-pairs, insights-ignore-list, render-slides, export-video and the captures. They read
 * the deck file on disk, as the command line does; they do not see edits the app has not saved.
 * Every other command runs in the command line's own JVM: the ones that read no single deck
 * (verify-canonical, style-guides, verify-rewrite), the review commands (they read the workspace's
 * `.storyboard` folder), and every command that writes. `format` is special: it rewrites deck files
 * on disk, so it is refused while the app has unsaved changes to one of them (see
 * [AppCommandClient]).
 */
internal object AppCommandRouting {

    /** The mode flags of the commands that may run in the app. */
    private val readOnlyModes = setOf(
        "--lint",
        "--magic-move-pairs",
        "--insights-ignore-list",
        "--render-slides",
        "--export-video",
        "--capture-frames",
        "--capture-video",
    )
    private const val REQUEST_PREFIX = "--capture-request="

    /** System properties that the step's own arguments already carry (`--deck`, `--dir`). */
    private val propertiesInArgs = setOf("ciacola.deck", "ciacola.decks.dir")

    /** Flags whose value is a path that must be made absolute before the app sees it. */
    private val pathFlags = listOf("--out=", "--dir=", "--storyboard-dir=")

    sealed interface Decision {
        /** Send these steps to the app that has [deckPath] open. */
        data class App(val deckPath: String, val steps: List<AppCommandStep>) : Decision

        /** The steps format the decks in [decksDir] on disk. */
        data class Format(val decksDir: String) : Decision

        /** Run in this JVM; [reason] says why, for the message. */
        data class Direct(val reason: String) : Decision
    }

    fun decide(invocations: List<DeckCli.Invocation>, cwd: File): Decision {
        if (invocations.size == 1 && isFormat(invocations.single())) {
            val dir = invocations.single().args.firstOrNull { it.startsWith("--dir=") }?.removePrefix("--dir=")
                ?: return Decision.Direct("format has no decks folder")
            return Decision.Format(canonicalDeckPath(absolute(dir, cwd)))
        }
        val steps = mutableListOf<AppCommandStep>()
        var deckPath: String? = null
        for (invocation in invocations) {
            if (invocation.tool != DeckCliTool.Agent) return Decision.Direct("it is not a read-only deck command")
            if ((invocation.systemProperties.keys - propertiesInArgs).isNotEmpty()) {
                return Decision.Direct("it sets system properties")
            }
            val step = absoluteStep(invocation.args, cwd) ?: return Decision.Direct("it is not a read-only deck command")
            val stepDeck = deckPathOf(step.args) ?: return Decision.Direct("its deck file was not found")
            if (deckPath != null && deckPath != stepDeck) return Decision.Direct("its steps read different decks")
            deckPath = stepDeck
            steps += step
        }
        return Decision.App(deckPath ?: return Decision.Direct("it has no steps"), steps)
    }

    fun isFormat(invocation: DeckCli.Invocation): Boolean =
        invocation.tool == DeckCliTool.Canonicalizer && "--verify" !in invocation.args &&
            "--import-legacy-overrides" !in invocation.args

    /** True when [args] are a read-only deck command; the app checks this again before it runs one. */
    fun isReadOnly(args: List<String>): Boolean {
        val modes = args.filter { it in readOnlyModes || it.startsWith(REQUEST_PREFIX) || isOtherMode(it) }
        if (modes.size != 1) return false
        return modes.single() in readOnlyModes || modes.single().startsWith(REQUEST_PREFIX)
    }

    private fun isOtherMode(arg: String): Boolean =
        arg in setOf(
            "--verify-rewrite", "--insights-ignore-add", "--insights-ignore-restore", "--review-wait",
            "--review-export", "--review-clear-applied", "--style-guides",
        ) || arg.startsWith("--review-resolve=")

    /** The arguments with every path made absolute, or null when the step may not run in the app. */
    private fun absoluteStep(args: List<String>, cwd: File): AppCommandStep? {
        if (!isReadOnly(args)) return null
        val absolute = args.map { arg ->
            val pathFlag = pathFlags.firstOrNull { arg.startsWith(it) }
            when {
                pathFlag != null -> pathFlag + absolute(arg.removePrefix(pathFlag), cwd)
                arg.startsWith("--deck=") && looksLikePath(arg.removePrefix("--deck=")) ->
                    "--deck=" + absolute(arg.removePrefix("--deck="), cwd)
                arg.startsWith("--style-guide=") && File(cwd, arg.removePrefix("--style-guide=")).isFile ->
                    "--style-guide=" + absolute(arg.removePrefix("--style-guide="), cwd)
                arg.startsWith(REQUEST_PREFIX) -> REQUEST_PREFIX + absolute(arg.removePrefix(REQUEST_PREFIX), cwd)
                else -> arg
            }
        }
        // A capture request names its own deck and folders: they must be absolute already.
        absolute.firstOrNull { it.startsWith(REQUEST_PREFIX) }?.let { arg ->
            val request = runCatching { CaptureJson.decodeRequest(File(arg.removePrefix(REQUEST_PREFIX)).readText()) }
                .getOrNull() ?: return null
            val relative = listOfNotNull(request.outDir, request.decksDir).any { !File(it).isAbsolute } ||
                (looksLikePath(request.deck) && !File(request.deck).isAbsolute)
            // Without a decks folder the app would look in its own default folder, not this one.
            val noFolder = request.decksDir == null && !looksLikePath(request.deck)
            if (relative || noFolder) return null
        }
        return AppCommandStep(tool = "agent", args = absolute)
    }

    /** The canonical path of the deck file [args] read, or null when it is not a file on disk. */
    fun deckPathOf(args: List<String>): String? {
        val request = args.firstOrNull { it.startsWith(REQUEST_PREFIX) }
        val (deck, dir) = if (request != null) {
            val parsed = runCatching { CaptureJson.decodeRequest(File(request.removePrefix(REQUEST_PREFIX)).readText()) }
                .getOrNull() ?: return null
            parsed.deck to parsed.decksDir
        } else {
            val deck = args.lastOrNull { it.startsWith("--deck=") }?.removePrefix("--deck=")?.trim() ?: return null
            deck to (args.lastOrNull { it.startsWith("--dir=") }?.removePrefix("--dir="))
        }
        val file = if (looksLikePath(deck)) File(deck) else File(dir ?: return null, "$deck.deck.json")
        return if (file.isFile) canonicalDeckPath(file.path) else null
    }

    private fun looksLikePath(deck: String): Boolean = deck.endsWith(".json") || '/' in deck || '\\' in deck

    private fun absolute(path: String, cwd: File): String =
        File(path).let { if (it.isAbsolute) it.path else File(cwd, path).absolutePath }
}
