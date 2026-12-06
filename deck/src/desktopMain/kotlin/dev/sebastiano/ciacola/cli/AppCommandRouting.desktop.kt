package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.decks.DeckCliTool
import java.io.File

/**
 * Decides which commands a running app may run for the command line, and which deck they read.
 *
 * The app runs only an allow-list of commands that read one deck, write nothing but their own
 * output, never use the AWT event thread and do not depend on the environment: `lint` (without
 * `--insights=all`, `--visual-critique` or `--playback-check`), `magic-move-pairs` and
 * `insights-ignore-list`. They read the deck file on disk, as the command line does; they do not
 * see edits the app has not saved.
 *
 * Everything else runs in the command line's own JVM. That includes `render-slides`,
 * `export-video` and the captures: they render on the AWT event thread, which would freeze the
 * app's windows while they run. `lint --insights=all` and `--visual-critique` read model settings
 * and keys from environment variables, which the app may not share. `format` is special: it
 * rewrites deck files on disk, so a chain with a `format` step anywhere is refused while the app
 * has unsaved changes to one of them (see [AppCommandClient]).
 */
internal object AppCommandRouting {

    /** The mode flags of the commands that may run in the app. Any other mode runs on its own. */
    private val appModes = setOf("--lint", "--magic-move-pairs", "--insights-ignore-list")

    /**
     * Flags that make a command render on the AWT event thread, or read model settings and keys
     * from the environment. A step with one of them, or with `--insights=all`, runs on its own.
     */
    private val appRefusedFlags = setOf("--playback-check", "--visual-critique")

    /** System properties that the step's own arguments already carry (`--deck`, `--dir`). */
    private val propertiesInArgs = setOf("ciacola.deck", "ciacola.decks.dir")

    /** Flags whose value is a path that must be made absolute before the app sees it. */
    private val pathFlags = listOf("--out=", "--dir=", "--storyboard-dir=")

    sealed interface Decision {
        /** Send these steps to the app that has [deckPath] open. */
        data class App(val deckPath: String, val steps: List<AppCommandStep>) : Decision

        /** A step formats the decks in [decksDirs] on disk; the whole chain then runs on its own. */
        data class Format(val decksDirs: List<String>) : Decision

        /** Run in this JVM; [reason] says why, for the message. */
        data class Direct(val reason: String) : Decision
    }

    fun decide(invocations: List<DeckCli.Invocation>, cwd: File): Decision {
        // Every format step, wherever it is in the chain, is checked before anything runs.
        val formats = invocations.filter(::isFormat)
        if (formats.isNotEmpty()) {
            val dirs = formats.map { format ->
                val dir = format.args.lastOrNull { it.startsWith("--dir=") }?.removePrefix("--dir=")
                    ?: return Decision.Format(emptyList())
                canonicalDeckPath(absolute(dir, cwd))
            }
            return Decision.Format(dirs.distinct())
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

    /**
     * True when [args] are a command the app may run: exactly one mode flag, from the allow-list,
     * and none of the refused flags. The app checks this again before it runs one.
     */
    fun isReadOnly(args: List<String>): Boolean {
        val modes = args.filter(::isModeFlag)
        if (modes.size != 1 || modes.single() !in appModes) return false
        // The tool keeps the last --insights value.
        val insights = args.lastOrNull { it.startsWith("--insights=") }?.removePrefix("--insights=")?.trim()?.lowercase()
        return args.none { it in appRefusedFlags } && insights != "all"
    }

    /** Every mode flag of the deck agent tool, so that a second mode is never missed. */
    private fun isModeFlag(arg: String): Boolean =
        arg in appModes || arg in setOf(
            "--render-slides", "--export-video", "--capture-frames", "--capture-video", "--verify-rewrite",
            "--insights-ignore-add", "--insights-ignore-restore", "--review-wait", "--review-export",
            "--review-clear-applied", "--style-guides",
        ) || arg.startsWith("--review-resolve=") || arg.startsWith("--capture-request=")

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
                else -> arg
            }
        }
        return AppCommandStep(tool = "agent", args = absolute)
    }

    /** The canonical path of the deck file [args] read, or null when it is not a file on disk. */
    fun deckPathOf(args: List<String>): String? {
        val deck = args.lastOrNull { it.startsWith("--deck=") }?.removePrefix("--deck=")?.trim() ?: return null
        val dir = args.lastOrNull { it.startsWith("--dir=") }?.removePrefix("--dir=")
        val file = if (looksLikePath(deck)) File(deck) else File(dir ?: return null, "$deck.deck.json")
        return if (file.isFile) canonicalDeckPath(file.path) else null
    }

    private fun looksLikePath(deck: String): Boolean = deck.endsWith(".json") || '/' in deck || '\\' in deck

    private fun absolute(path: String, cwd: File): String =
        File(path).let { if (it.isAbsolute) it.path else File(cwd, path).absolutePath }
}
