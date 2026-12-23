package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.decks.DeckAgentCli
import dev.sebastiano.ciacola.decks.DeckCanonicalizerCli
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.decks.DeckCliCommands
import dev.sebastiano.ciacola.decks.DeckCliTool
import dev.sebastiano.ciacola.decks.DeckSource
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

    /**
     * The modes, as [DeckAgentCli.routingView] names them, of the commands that may run in the
     * app. Any other mode runs on its own.
     */
    private val appModes = setOf("Lint", "InsightsIgnoreList", "magic-move-pairs")

    /**
     * System properties a routed step may set: `ciacola.deck` is only the default of `--deck`,
     * which a routed step gives itself. Any other property, `ciacola.decks.dir` included (the
     * renderer reads it for fonts and assets), makes the step run on its own.
     */
    private val propertiesInArgs = setOf("ciacola.deck")

    /** Flags whose value is a path that must be made absolute before the app sees it. */
    private val pathFlags = listOf("--out=", "--dir=", "--storyboard-dir=")

    sealed interface Decision {
        /** Send these steps to the app that has [deckPath] open. */
        data class App(val deckPath: String, val steps: List<AppCommandStep>) : Decision

        /**
         * A step formats the decks in [decksDirs] on disk; the whole chain then runs on its own.
         * [problem] says why the folder of a format step is unknown; [decksDirs] is then empty.
         */
        data class Format(val decksDirs: List<String>, val problem: String? = null) : Decision

        /** Run in this JVM; [reason] says why, for the message. */
        data class Direct(val reason: String) : Decision
    }

    fun decide(invocations: List<DeckCli.Invocation>, cwd: File): Decision {
        // Every format step, wherever it is in the chain, is checked before anything runs.
        val formats = invocations.filter(::isFormat)
        if (formats.isNotEmpty()) {
            // The same resolver the canonicalizer uses, so the check covers the folder it formats.
            val dirs = formats.map { format ->
                val dir = runCatching { DeckCanonicalizerCli.decksDir(format.args, cwd) }
                    .getOrElse { return Decision.Format(emptyList(), problem = it.message) }
                canonicalDeckPath(dir.path)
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

    /**
     * True when [args] may contain a step that formats decks, read without resolving anything: any
     * word that names a format command counts. It is deliberately broad, because the command line
     * uses it to refuse, not run, a chain whose check failed.
     */
    fun mayFormat(args: List<String>): Boolean = args.any { word ->
        DeckCliCommands.find(word)?.let { it.tool == DeckCliTool.Canonicalizer && "--verify" !in it.modeArgs } == true
    }

    fun isFormat(invocation: DeckCli.Invocation): Boolean =
        invocation.tool == DeckCliTool.Canonicalizer && "--verify" !in invocation.args &&
            "--import-legacy-overrides" !in invocation.args

    /**
     * True when [args] are a command the app may run, as the deck agent tool itself parses them:
     * a mode from the allow-list; not `--insights=all`, `--playback-check` or `--visual-critique`
     * (they read model settings and keys from the environment, or render on the AWT event thread);
     * an explicit `--deck` and `--dir`, so the app's own `ciacola.deck` and `ciacola.decks.dir`
     * never fill them in; and no flag given twice. The app checks this again before it runs one.
     */
    fun isReadOnly(args: List<String>): Boolean = routingView(args) != null

    private fun routingView(args: List<String>): DeckAgentCli.RoutingView? {
        if (DeckCli.repeatedFlag(args) != null) return null
        if (args.none { it.startsWith("--deck=") } || args.none { it.startsWith("--dir=") }) return null
        val view = DeckAgentCli.routingView(args.toTypedArray()) ?: return null
        val allowed = view.mode in appModes && !view.insightsAll && !view.playbackCheck && !view.visualCritique
        return view.takeIf { allowed }
    }

    /** The arguments with every path made absolute, or null when the step may not run in the app. */
    private fun absoluteStep(args: List<String>, cwd: File): AppCommandStep? {
        if (!isReadOnly(args)) return null
        val absolute = args.map { arg ->
            val pathFlag = pathFlags.firstOrNull { arg.startsWith(it) }
            when {
                pathFlag != null -> pathFlag + absolute(arg.removePrefix(pathFlag), cwd)
                arg.startsWith("--deck=") && isDeckFile(arg.removePrefix("--deck="), cwd) ->
                    "--deck=" + absolute(arg.removePrefix("--deck="), cwd)
                arg.startsWith("--style-guide=") && File(cwd, arg.removePrefix("--style-guide=")).isFile ->
                    "--style-guide=" + absolute(arg.removePrefix("--style-guide="), cwd)
                else -> arg
            }
        }
        return AppCommandStep(tool = "agent", args = absolute)
    }

    /**
     * The canonical path of the deck file [args] read, found the way the tool finds it, or null
     * when the command may not run in the app or reads no deck file on disk.
     */
    fun deckPathOf(args: List<String>): String? {
        val view = routingView(args) ?: return null
        val deck = view.deckArg?.takeIf { it.isNotBlank() } ?: return null
        val source = runCatching { DeckAgentCli.locateDeck(deck, view.dirArg).source }.getOrNull()
        return (source as? DeckSource.File)?.let { canonicalDeckPath(it.file.toString()) }
    }

    /** Whether the tool reads [deck] as a file path rather than a deck id (see DeckAgentCli.locateDeck). */
    private fun isDeckFile(deck: String, cwd: File): Boolean = deck.endsWith(".json") || File(absolute(deck, cwd)).isFile

    private fun absolute(path: String, cwd: File): String =
        File(path).let { if (it.isAbsolute) it.path else File(cwd, path).absolutePath }
}
