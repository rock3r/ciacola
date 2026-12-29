package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import java.io.IOException
import kotlin.system.exitProcess

/**
 * Entry point of scripts/ciacola-cli, and of the program in an app package when its first argument is a
 * command: runs the headless deck tools without Gradle.
 *
 * Each step is a command and its arguments. A command is either a short name with the tool's own
 * flags (`lint --deck=foundation --json`) or a `:deck:` Gradle task name with the same
 * `-Pciacola.*` properties the task takes (`lintDeck -Pciacola.deck=foundation`). Both run the
 * same code with the same arguments as the Gradle task, so the output and the outcome are the same.
 *
 * Steps separated by `--then` run one after the other in this JVM and stop at the first failure,
 * like `&&` in a shell. The exit code is the code of the last step that ran. Every step is read and
 * checked before the first one runs, so a mistake in a later step never leaves the chain half done.
 */
object DeckCli {
    const val THEN: String = "--then"

    /** Set by the staged argument file: the repository decks folder, which format and verify always use. */
    private const val DEFAULT_DECKS_DIR_PROPERTY = "ciacola.cli.defaultDecksDir"

    /** Options whose value is a path, or can be one: a deck is an id or a file, a font a family or a file. */
    private val pathFlags = setOf(
        "--out", "--dir", "--deck", "--storyboard-dir", "--style-guide", "--import", "--capture-request",
        "--display", "--body", "--code",
    )

    /** Options that take a text, or `@` and the path of a file with the text. */
    private val textOrFileFlags = setOf("--before", "--after")

    @JvmStatic
    fun main(args: Array<String>) {
        val code = run(args)
        System.out.flush()
        System.err.flush()
        exitProcess(code)
    }

    private val helpWords = setOf("help", "--help", "-h")

    /** True when [args] start with a deck command or ask for help, so the app should not open a window. */
    fun isCommand(args: Array<String>): Boolean {
        val first = args.firstOrNull() ?: return false
        return first == "agent" || first in helpWords || DeckCliCommands.find(first) != null
    }

    fun run(args: Array<String>): Int {
        if (args.isEmpty() || args.first() in helpWords) {
            (if (args.isEmpty()) System.err else System.out).println(usage(CiacolaCommand.current()))
            return if (args.isEmpty()) 1 else 0
        }
        val invocations = runCatching { resolveChain(args.toList()) }.getOrElse { error ->
            System.err.println("Error: ${error.message}")
            return 2
        }
        var code = 0
        for (invocation in invocations) {
            code = runInvocation(invocation)
            if (code != 0) return code
        }
        return code
    }

    /** A resolved step: which tool, its arguments, and the system properties to set while it runs. */
    internal data class Invocation(
        val tool: DeckCliTool,
        val args: List<String>,
        val systemProperties: Map<String, String> = emptyMap(),
        val warnings: List<String> = emptyList(),
    )

    internal fun splitSteps(args: List<String>): List<List<String>> {
        val steps = mutableListOf<MutableList<String>>(mutableListOf())
        for (arg in args) {
            if (arg == THEN) steps += mutableListOf<String>() else steps.last() += arg
        }
        require(steps.none { it.isEmpty() }) { "Every $THEN must have a command before and after it." }
        return steps
    }

    /**
     * The first `--name=value` flag that [args] give more than once, or null. The tools do not
     * agree on which copy wins (the canonicalizer and magic-move-pairs take the first, the agent
     * tool the last), so [resolve] refuses a repeated flag instead of guessing.
     */
    internal fun repeatedFlag(args: List<String>): String? {
        val seen = mutableSetOf<String>()
        return args.filter { it.startsWith("--") && '=' in it }
            .map { it.substringBefore('=') }
            .firstOrNull { !seen.add(it) }
    }

    /**
     * Splits [args] into steps, resolves every step and, in a chain of more than one step, checks
     * each step's arguments the way its tool parses them. Throws [IllegalArgumentException] for the
     * first problem, before anything runs. A single step is left to its tool, which reports its own
     * argument errors before it does any work.
     */
    internal fun resolveChain(args: List<String>): List<Invocation> {
        val steps = splitSteps(args)
        val invocations = steps.map(::resolve)
        if (invocations.size > 1) {
            invocations.forEachIndexed { index, invocation ->
                argumentError(invocation)?.let { problem ->
                    val step = "step ${index + 1} (${steps[index].first()})"
                    throw IllegalArgumentException("$step: ${problem.trimEnd('.')}. No step ran.")
                }
            }
        }
        return invocations
    }

    /** What the step's tool would reject in its arguments, or null; nothing runs. */
    private fun argumentError(invocation: Invocation): String? = withProperties(invocation) {
        val args = invocation.args.toTypedArray()
        when (invocation.tool) {
            DeckCliTool.Agent -> DeckAgentCli.argumentError(args)
            DeckCliTool.Canonicalizer -> if ("--import-legacy-overrides" in args) {
                null
            } else {
                runCatching { DeckCanonicalizerCli.decksDir(args.toList()) }.exceptionOrNull()
                    ?.let { it.message ?: it::class.simpleName }
            }
        }
    }

    internal fun resolve(step: List<String>): Invocation {
        val invocation = expandHome(resolveStep(step))
        repeatedFlag(invocation.args)?.let { flag ->
            throw IllegalArgumentException("$flag is given more than once. Give it once.")
        }
        return invocation
    }

    /**
     * Replaces a leading `~` with the home folder in every option that takes a path. The shell leaves
     * it alone in `--out=~/x`, and the tools would then use a folder that is really called `~`.
     */
    private fun expandHome(invocation: Invocation): Invocation = invocation.copy(
        args = invocation.args.map { arg ->
            val flag = arg.substringBefore('=')
            val value = arg.substringAfter('=', "")
            when {
                '=' !in arg -> arg
                flag in pathFlags -> "$flag=${homePath(value)}"
                flag in textOrFileFlags && value.startsWith("@") -> "$flag=@${homePath(value.drop(1))}"
                else -> arg
            }
        },
        systemProperties = invocation.systemProperties.mapValues { homePath(it.value) },
    )

    private fun homePath(path: String): String =
        if (path == "~" || path.startsWith("~/")) System.getProperty("user.home") + path.drop(1) else path

    private fun resolveStep(step: List<String>): Invocation {
        val name = step.first()
        val rest = step.drop(1)
        if (name == "agent") return withSystemProperties(rest) { args, _ -> Invocation(DeckCliTool.Agent, args) }
        val command = DeckCliCommands.find(name)
            ?: throw IllegalArgumentException("Unknown command '$name'. Run `${CiacolaCommand.current().line("help")}` for the list.")
        val bareName = name.removePrefix(":deck:").removePrefix("deck:")
        val isGradleName = command.gradleTask.isNotEmpty() && bareName == command.gradleTask
        return if (isGradleName) {
            resolveGradleStyle(command, rest)
        } else {
            withSystemProperties(rest) { args, properties ->
                resolveNative(command, args, properties[DECKS_DIR_SYSTEM_PROPERTY])
            }
        }
    }

    /** Takes `-D<key>=<value>` arguments out of [args] and sets them while the step runs. */
    private fun withSystemProperties(
        args: List<String>,
        resolve: (List<String>, Map<String, String>) -> Invocation,
    ): Invocation {
        val (properties, rest) = args.partition { it.startsWith("-D") && it.length > 2 }
        val systemProperties = properties.associate { arg ->
            val definition = arg.substring(2)
            definition.substringBefore('=') to definition.substringAfter('=', "")
        }
        val invocation = resolve(rest, systemProperties)
        return invocation.copy(systemProperties = invocation.systemProperties + systemProperties)
    }

    private fun defaultDecksDir(command: DeckCliCommand, override: String?): String? {
        val repositoryDir = System.getProperty(DEFAULT_DECKS_DIR_PROPERTY)
            ?: System.getProperty(DECKS_DIR_SYSTEM_PROPERTY)
        // Like :deck:formatDecks and :deck:verifyDecksCanonical, format and verify always use the
        // repository decks folder unless --dir is given.
        return if (command.tool == DeckCliTool.Canonicalizer) repositoryDir else override ?: repositoryDir
    }

    /** `lint --deck=x --json`: the tool's own flags, plus the mode flag and the default --dir. */
    private fun resolveNative(command: DeckCliCommand, rest: List<String>, decksOverride: String?): Invocation {
        val args = mutableListOf<String>()
        when (command.name) {
            "capture-request" -> {
                // Help needs no request file.
                if ("--help" in rest || "-h" in rest) {
                    return Invocation(DeckCliTool.Agent, listOf(DeckAgentCliCapture.REQUEST_PREFIX, "--help"))
                }
                val file = rest.firstOrNull { !it.startsWith("--") }
                args += rest.filter { it != file }
                if (file != null) args += "${DeckAgentCliCapture.REQUEST_PREFIX}$file"
                require(args.any { it.startsWith(DeckAgentCliCapture.REQUEST_PREFIX) }) {
                    "capture-request needs a request file: capture-request <file.json>"
                }
                return Invocation(DeckCliTool.Agent, args)
            }
            "review-resolve" -> {
                // Without this, `-h` would be the id of the comment.
                if ("--help" in rest || "-h" in rest) return Invocation(DeckCliTool.Agent, listOf("--help"))
                val id = rest.firstOrNull { !it.startsWith("--") }
                args += "--review-resolve=" + (id ?: "")
                args += rest.filter { it != id }
                return Invocation(DeckCliTool.Agent, args)
            }
        }
        args += command.modeArgs
        if (command.addsDir && rest.none { it.startsWith("--dir=") }) {
            defaultDecksDir(command, decksOverride)?.let { args += "--dir=$it" }
        }
        args += rest
        return Invocation(command.tool, args)
    }

    /** `lintDeck -Pciacola.deck=x`: the same arguments and system properties as the Gradle task. */
    private fun resolveGradleStyle(command: DeckCliCommand, rest: List<String>): Invocation {
        val properties = LinkedHashMap<String, String>()
        val passThrough = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var index = 0
        while (index < rest.size) {
            val arg = rest[index]
            val inline = when {
                arg.startsWith("-P") && arg.length > 2 -> arg.substring(2)
                arg.startsWith("-D") && arg.length > 2 -> arg.substring(2)
                (arg == "-P" || arg == "-D") && index + 1 < rest.size -> rest[++index]
                else -> null
            }
            if (inline == null) {
                passThrough += arg
            } else {
                val key = inline.substringBefore('=')
                properties[key] = if ('=' in inline) inline.substringAfter('=') else ""
            }
            index++
        }

        val decksOverride = properties["ciacola.decks.dir"]
        val systemProperties = LinkedHashMap<String, String>()
        if (command.tool == DeckCliTool.Agent) {
            properties["ciacola.deck"]?.let { systemProperties["ciacola.deck"] = it }
            DeckCliCommands.forwardedSystemProperties.forEach { key ->
                properties[key]?.let { systemProperties[key] = it }
            }
        }
        val forwarded = if (command.tool == DeckCliTool.Agent) {
            DeckCliCommands.forwardedSystemProperties + "ciacola.deck"
        } else {
            emptyList()
        }
        val known = command.properties.keys.map { "ciacola.$it" }.toSet() + forwarded + extraKnownProperties(command)
        properties.keys.filter { it !in known }.forEach { key ->
            warnings += "ciacola-cli: ${command.gradleTask} does not read -P$key; ignoring it."
        }

        val args = mutableListOf<String>()
        val requestFile = properties["ciacola.request"]
        if (command.name.startsWith("capture-") && requestFile != null) {
            args += "${DeckAgentCliCapture.REQUEST_PREFIX}$requestFile"
            command.properties.keys.map { "ciacola.$it" }.filter { it in properties }.forEach { key ->
                warnings += "ciacola-cli: a request file carries everything, so -P$key does nothing; ignoring it."
            }
            return Invocation(command.tool, args + passThrough, systemProperties, warnings)
        }
        if (command.name == "review-resolve") {
            args += "--review-resolve=" + (properties["ciacola.comment"] ?: "")
        }
        args += command.modeArgs
        if (command.addsDir && passThrough.none { it.startsWith("--dir=") }) {
            defaultDecksDir(command, decksOverride)?.let { args += "--dir=$it" }
        }
        // Same order as the task: the capture tasks add their own flags after the shared ones.
        for ((name, property) in command.properties) {
            val raw = properties["ciacola.$name"] ?: continue
            when (property) {
                is DeckCliProperty.Value -> args += "--${property.flag}=$raw"
                is DeckCliProperty.Switch -> if (raw.equals("true", ignoreCase = true)) args += "--${property.flag}"
            }
        }
        if (command.name == "export-video") {
            properties["ciacola.direction"]?.let { direction ->
                when (direction.trim().lowercase()) {
                    "forward", "" -> Unit
                    "backward" -> args += "--backward"
                    else -> throw IllegalArgumentException(
                        "Invalid -Pciacola.direction=$direction (use forward or backward)",
                    )
                }
            }
        }
        return Invocation(command.tool, args + passThrough, systemProperties, warnings)
    }

    internal fun extraKnownProperties(command: DeckCliCommand): Set<String> = when (command.name) {
        "capture-frames", "capture-video" -> setOf("ciacola.request")
        "review-resolve" -> setOf("ciacola.comment")
        "export-video" -> setOf("ciacola.direction")
        else -> emptySet()
    }

    private fun runInvocation(invocation: Invocation): Int {
        invocation.warnings.forEach(System.err::println)
        return withProperties(invocation) {
            val args = invocation.args.toTypedArray()
            try {
                when (invocation.tool) {
                    DeckCliTool.Canonicalizer -> DeckCanonicalizerCli.run(args)
                    DeckCliTool.Agent -> DeckAgentCli.runCli(args)
                }
            } catch (error: IOException) {
                // A file or folder that cannot be read or written, such as --out=<an existing file>.
                System.err.println("Error: ${error::class.simpleName}: ${error.message}")
                1
            }
        }
    }

    /** Runs [block] with the step's system properties set, then restores the previous values. */
    private fun <T> withProperties(invocation: Invocation, block: () -> T): T {
        val previous = invocation.systemProperties.keys.associateWith { System.getProperty(it) }
        invocation.systemProperties.forEach { (key, value) -> System.setProperty(key, value) }
        try {
            return block()
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) System.clearProperty(key) else System.setProperty(key, value)
            }
        }
    }

    /** The help text. An app package has no Gradle and no script, so it leaves out what only those can do. */
    internal fun usage(command: CiacolaCommand): String {
        val checkout = !command.isPackaged
        val names = DeckCliCommands.all.joinToString("\n") {
            val alias = if (it.gradleTask.isEmpty() || !checkout) "" else "  (or ${it.gradleTask} -Pciacola.*=...)"
            "  ${it.name}$alias"
        }
        val scriptOptions = if (checkout) " [--rebuild] [--no-app]" else ""
        return buildList {
            add("Usage: ${command.prefix}$scriptOptions <command> [args] [--then <command> [args]]...")
            add("")
            if (checkout) {
                add("Commands take the tool's own flags (lint --deck=foundation --json), or the Gradle task")
                add("name with the same -Pciacola.* properties (lintDeck -Pciacola.deck=foundation).")
            } else {
                add("Commands take their own flags, such as lint --deck=<file.deck.json> --json.")
            }
            add("`agent <flags>` passes flags to the deck agent tool unchanged. `agent --help` lists them.")
            add("-D<name>=<value> sets a system property, such as -Dciacola.home.dir=<dir>.")
            add("--then runs the next command in the same JVM; it stops at the first failure.")
            if (checkout) {
                add("--no-app runs lint and other light commands here even when a Ciacola app has the deck open.")
            }
            command.shellNote?.let { add("$it End each one in a pipe to see its output: ${command.line("lint --deck=<file.deck.json>")}") }
            add("")
            add(names)
        }.joinToString("\n")
    }
}
