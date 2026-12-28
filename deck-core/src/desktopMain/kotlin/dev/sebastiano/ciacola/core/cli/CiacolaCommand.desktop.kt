package dev.sebastiano.ciacola.core.cli

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.nio.file.Path

/**
 * How to run a Ciacola command from a shell, for the prompts that people copy into a coding agent and
 * for the hints that the command line tools print. It is the only place that decides this.
 *
 * An app package has one program that opens Studio, or runs a command when its first argument is one.
 * There is no repository then, so the commands start with the path of that program. A repository
 * checkout runs on a plain `java` program, and its commands start with [CHECKOUT_SCRIPT], from the
 * repository root.
 *
 * On Windows, the commands of a package are for PowerShell. The program there has no console of its own:
 * without a pipe, PowerShell neither shows its output nor waits for it. So each command ends in a pipe.
 */
class CiacolaCommand private constructor(
    /** The program of the app package, or null in a repository checkout. */
    private val program: String?,
    private val hostOs: HostOs,
) {
    /** Whether Ciacola runs from an app package. There is no repository then: no script, no Gradle and no sources. */
    val isPackaged: Boolean get() = program != null

    private val usesPowerShell: Boolean get() = isPackaged && hostOs == HostOs.Windows

    /** What every command starts with, ready for a shell. */
    val prefix: String = when {
        program == null -> CHECKOUT_SCRIPT
        usesPowerShell -> "& " + powerShellText(program)
        else -> quote(program)
    }

    /** Names the shell that the commands are for, or null when any common shell runs them. */
    val shellNote: String? = if (usesPowerShell) "The commands are for PowerShell." else null

    /**
     * The whole command line for [arguments]: a command name and its options, ready for a shell. Use
     * [option] or [quote] for a value that can have spaces.
     */
    fun line(arguments: String): String = if (usesPowerShell) "$prefix $arguments | Out-Host" else "$prefix $arguments"

    /** `--name=value`, quoted when [value] needs it. */
    fun option(name: String, value: String): String =
        // PowerShell keeps an argument in one piece for certain only when the quotes are around all of it.
        if (usesPowerShell) quote("--$name=$value") else "--$name=${quote(value)}"

    /** `--name` with a [placeholder] such as `<file.md>` in double quotes, for a reader to replace. */
    fun placeholderOption(name: String, placeholder: String): String =
        if (usesPowerShell) "\"--$name=$placeholder\"" else "--$name=\"$placeholder\""

    /** [value] as one argument, with quotes only when the shell needs them. */
    fun quote(value: String): String = when {
        usesPowerShell -> if (POWERSHELL_SAFE.matches(value)) value else powerShellText(value)
        POSIX_SAFE.matches(value) -> value
        else -> "'" + value.replace("'", "'\"'\"'") + "'"
    }

    private fun powerShellText(value: String): String = "'" + value.replace("'", "''") + "'"

    companion object {
        /** Runs the same commands in a repository checkout, from the repository root. */
        const val CHECKOUT_SCRIPT: String = "scripts/ciacola-cli"

        /** The name of the program in the app packages, without `.exe`. */
        private const val PROGRAM_NAME: String = "ciacola"

        private val POSIX_SAFE = Regex("^[A-Za-z0-9_./:@%+=,-]+$")
        private val POWERSHELL_SAFE = Regex("""^[A-Za-z0-9_./\\:+=-]+$""")

        private val running: CiacolaCommand by lazy {
            of(
                executable = ProcessHandle.current().info().command().orElse(null),
                workingDir = System.getProperty("user.dir").orEmpty(),
                hostOs = HostOs.fromOsName(System.getProperty("os.name")),
            )
        }

        /** The command for the running app. */
        fun current(): CiacolaCommand = running

        /**
         * The command for an app whose process runs [executable]. macOS can report that path as it was
         * typed, so a relative one belongs to [workingDir].
         */
        fun of(executable: String?, workingDir: String, hostOs: HostOs): CiacolaCommand {
            val path = executable?.trim().orEmpty()
            val name = path.substringAfterLast('/').substringAfterLast('\\')
            val isProgram = name.lowercase().removeSuffix(".exe") == PROGRAM_NAME
            if (!isProgram) return CiacolaCommand(program = null, hostOs)
            val isAbsolute = path.startsWith("/") || path.startsWith("\\\\") || WINDOWS_DRIVE.containsMatchIn(path)
            val absolute = if (isAbsolute) path else Path.of(workingDir).resolve(path).normalize().toString()
            return CiacolaCommand(absolute, hostOs)
        }

        private val WINDOWS_DRIVE = Regex("""^[A-Za-z]:[\\/]""")
    }
}
