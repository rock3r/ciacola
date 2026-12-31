package dev.sebastiano.ciacola.inspector.insights

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists

/**
 * Resolved authentication material for `/v1/systemone` calls.
 */
sealed interface CredentialResolution {
    data object Keyless : CredentialResolution

    data class BearerToken(
        val token: String,
        val sourceDescription: String,
    ) : CredentialResolution {
        override fun toString(): String =
            "BearerToken(sourceDescription=$sourceDescription, token=<redacted>)"
    }

    data class MissingOrInvalid(
        val message: String,
    ) : CredentialResolution

    /**
     * A helper that can show an authorization prompt was not run, because the deck is being
     * presented or no Insights action asked for it yet. Callers skip the work silently and retry
     * later; this is not an error to show.
     */
    data class Deferred(
        val message: String,
    ) : CredentialResolution
}

/**
 * Output of executing an external credential helper (`op read`, `!command`).
 */
data class InsightsCommandOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

/**
 * Process execution abstraction for credential resolution (`op://` and `!command`).
 */
fun interface InsightsCommandRunner {
    fun run(command: List<String>, timeoutMs: Long): InsightsCommandOutput

    /**
     * Runs [command] like [run], but may stop it early once [shouldAbort] returns `true`. The
     * default ignores [shouldAbort], which suits fakes that return at once.
     */
    fun run(command: List<String>, timeoutMs: Long, shouldAbort: () -> Boolean): InsightsCommandOutput =
        run(command, timeoutMs)
}

/**
 * Default [InsightsCommandRunner] using [ProcessBuilder] with bounded timeout and deadlock-free
 * stderr capture via a temporary file (no extra unmanaged threads).
 *
 * An app opened from Finder does not get the shell's `PATH`, so Homebrew's folders are not on it. The
 * runner looks for helpers such as `op` there too, after the folders on the `PATH`.
 */
object DefaultInsightsCommandRunner : InsightsCommandRunner {
    private const val ABORT_POLL_MS: Long = 100L
    private const val TREE_KILL_PASSES: Int = 3

    /** Where Homebrew links its programs: on Apple silicon, then on Intel. */
    private val HOMEBREW_BIN_DIRS = listOf("/opt/homebrew/bin", "/usr/local/bin")

    override fun run(command: List<String>, timeoutMs: Long): InsightsCommandOutput =
        run(command, timeoutMs) { false }

    override fun run(command: List<String>, timeoutMs: Long, shouldAbort: () -> Boolean): InsightsCommandOutput =
        run(command, timeoutMs, System.getenv("PATH"), HOMEBREW_BIN_DIRS, shouldAbort)

    /** Runs [command] with the folders of [searchPath], then those of [fallbackDirs], as its `PATH`. */
    internal fun run(
        command: List<String>,
        timeoutMs: Long,
        searchPath: String?,
        fallbackDirs: List<String>,
        shouldAbort: () -> Boolean,
    ): InsightsCommandOutput {
        val stdoutTmp = Files.createTempFile("ciacola-insights-cmd-", ".out")
        val stderrTmp = Files.createTempFile("ciacola-insights-cmd-", ".err")
        return try {
            val process = processBuilder(command, searchPath, fallbackDirs)
                .redirectOutput(stdoutTmp.toFile())
                .redirectError(stderrTmp.toFile())
                .start()
            // Nobody can answer a helper here. One that reads its input ends at once instead of waiting for the timeout.
            runCatching { process.outputStream.close() }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(100L))
            var finished = false
            var aborted = false
            while (!finished) {
                val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remainingMs <= 0L) break
                finished = process.waitFor(minOf(remainingMs, ABORT_POLL_MS), TimeUnit.MILLISECONDS)
                if (!finished && shouldAbort()) {
                    aborted = true
                    break
                }
            }
            if (aborted) {
                destroyProcessTree(process)
                InsightsCommandOutput(exitCode = -1, stdout = "", stderr = "Command stopped before it finished.")
            } else if (!finished) {
                destroyProcessTree(process)
                val stdout = runCatching { Files.readString(stdoutTmp, StandardCharsets.UTF_8) }.getOrDefault("")
                val stderr = runCatching { Files.readString(stderrTmp, StandardCharsets.UTF_8) }.getOrDefault("")
                InsightsCommandOutput(
                    exitCode = -1,
                    stdout = stdout,
                    stderr = if (stderr.isBlank()) "Command timed out after ${timeoutMs}ms" else stderr,
                )
            } else {
                val stdout = runCatching { Files.readString(stdoutTmp, StandardCharsets.UTF_8) }.getOrDefault("")
                val stderr = runCatching { Files.readString(stderrTmp, StandardCharsets.UTF_8) }.getOrDefault("")
                InsightsCommandOutput(
                    exitCode = process.exitValue(),
                    stdout = stdout,
                    stderr = stderr,
                )
            }
        } finally {
            runCatching { Files.deleteIfExists(stdoutTmp) }
            runCatching { Files.deleteIfExists(stderrTmp) }
        }
    }

    private fun processBuilder(command: List<String>, searchPath: String?, fallbackDirs: List<String>): ProcessBuilder {
        val onPath = searchPath.orEmpty().split(File.pathSeparatorChar).filter { it.isNotEmpty() }
        val added = fallbackDirs.filter { it !in onPath && File(it).isDirectory }
        // Without a PATH, the system uses its own default folders.
        if (onPath.isEmpty() || added.isEmpty()) return ProcessBuilder(command)
        // Java looks for the program on its own PATH, not on the one of the new process.
        val program = command.first()
        fun programIn(dir: String): File? = File(dir, program).takeIf { it.isFile && it.canExecute() }
        val found = if (onPath.any { programIn(it) != null }) null else added.firstNotNullOfOrNull(::programIn)
        val builder = ProcessBuilder(listOf(found?.path ?: program) + command.drop(1))
        builder.environment()["PATH"] = (listOf(searchPath) + added).joinToString(File.pathSeparator)
        return builder
    }

    /**
     * Stops [process] and every process it started. A `!command` runs through a shell, and the
     * real helper (which may show an authorization prompt) is a child of that shell: stopping
     * only the shell would leave the helper running.
     *
     * The tree is read before anything is stopped, because a stopped parent's children are moved
     * to another parent and no longer show up as its descendants. Parents are stopped before their
     * children: a shell that sees its child stopped writes a report such as `Killed` to stderr,
     * which would replace the timeout message.
     */
    internal fun destroyProcessTree(process: Process) {
        val stopped = LinkedHashSet<ProcessHandle>()
        var pending = descendantsOf(process.toHandle())
        process.destroyForcibly()
        repeat(TREE_KILL_PASSES) {
            if (pending.isEmpty()) return@repeat
            // Read the next level before stopping this one, for processes started in the meantime.
            val next = pending.flatMap(::descendantsOf).distinct().filter { it !in stopped && it !in pending }
            // descendants() lists parents before their children.
            pending.forEach { it.destroyForcibly() }
            stopped += pending
            pending = next
        }
        process.waitFor(500L, TimeUnit.MILLISECONDS)
        stopped.forEach { runCatching { it.onExit().get(500L, TimeUnit.MILLISECONDS) } }
    }

    private fun descendantsOf(handle: ProcessHandle): List<ProcessHandle> =
        runCatching { handle.descendants().toList() }.getOrDefault(emptyList())
}

/**
 * Resolves `/v1/systemone` credentials without ever storing plaintext secrets in `.deck.json` or logs.
 *
 * Resolution precedence:
 * 1. Explicit `config.apiKey` reference (`op://...`, `!command`, `$ENV` / `env:VAR`, key file path,
 *    or literal token). A key file path can start with a variable, such as `$HOME/key`. The Windows
 *    forms `%NAME%`, `%NAME%\key` and `\\server\share\key` work too.
 * 2. When `config.apiKey` is blank/null and the normalized endpoint is loopback (`127.0.0.1`,
 *    `localhost`, `::1`), returns [CredentialResolution.Keyless].
 * 3. When `config.apiKey` is blank/null on a non-loopback endpoint, checks provider-appropriate
 *    environment variables before reporting [CredentialResolution.MissingOrInvalid].
 *
 * `op://` and `!command` references can show an authorization prompt, so they go through [gate]:
 * never while presenting, at most once per launch, and a failure is kept until a manual retry.
 */
class InsightsCredentialResolver(
    private val env: (String) -> String? = System::getenv,
    private val userHome: Path = Path.of(System.getProperty("user.home", ".")),
    private val commandRunner: InsightsCommandRunner = DefaultInsightsCommandRunner,
    private val readFile: (Path) -> String = { Files.readString(it, StandardCharsets.UTF_8) },
    private val isRegularFile: (Path) -> Boolean = Files::isRegularFile,
    private val osName: String = System.getProperty("os.name", ""),
    private val commandTimeoutMs: Long = DEFAULT_CREDENTIAL_COMMAND_TIMEOUT_MS,
    /** Decides when prompting helpers may run and remembers their results for this session. */
    val gate: InsightsCredentialGate = InsightsCredentialGate(),
) {
    /**
     * Resolves the credential for [config].
     *
     * With [allowPrompt] `false`, an `op://` or `!command` reference is only answered from the
     * session's remembered result; otherwise it gives [CredentialResolution.Deferred]. Use that for
     * background status checks, so only Insights actions can show a prompt.
     */
    fun resolve(config: InsightsConfig, allowPrompt: Boolean = true): CredentialResolution {
        val endpoint = try {
            config.resolvedEndpointUrl()
        } catch (err: IllegalArgumentException) {
            return CredentialResolution.MissingOrInvalid(err.message ?: "Invalid endpoint URL.")
        }
        val rawSpec = config.apiKey?.let(::normalizeInsightsFieldInput)?.takeIf { it.isNotEmpty() }
        if (rawSpec == null) {
            if (InsightsConfig.isLoopbackEndpoint(endpoint)) {
                return CredentialResolution.Keyless
            }
            return resolveEnvFallback(config.provider)
        }
        return resolveExplicitSpec(rawSpec, allowPrompt)
    }

    /**
     * Forgets the remembered helper result for [config]'s API key reference, success or failure,
     * so the next lookup runs the helper again. Used when the user sets or edits the reference.
     */
    fun forgetRemembered(config: InsightsConfig) {
        val rawSpec = config.apiKey?.let(::normalizeInsightsFieldInput)?.takeIf { it.isNotEmpty() } ?: return
        if (isPromptingCredentialSpec(rawSpec)) gate.forget(rawSpec)
    }

    /**
     * Forgets a remembered helper failure for [config]'s API key reference, so an explicit action
     * (for example **Test Connection**) runs the helper again. A remembered success is kept, so the
     * user is not prompted again this launch.
     */
    fun forgetRememberedFailure(config: InsightsConfig) {
        val rawSpec = config.apiKey?.let(::normalizeInsightsFieldInput)?.takeIf { it.isNotEmpty() } ?: return
        if (!isPromptingCredentialSpec(rawSpec)) return
        if (gate.remembered(rawSpec) is CredentialResolution.MissingOrInvalid) gate.forget(rawSpec)
    }

    private fun resolveEnvFallback(provider: InsightsProviderKind): CredentialResolution {
        val candidates = envFallbackVarsFor(provider)
        for (varName in candidates) {
            val value = env(varName)?.trim()?.takeIf { it.isNotEmpty() }
            if (value != null) {
                return bearerToken(
                    token = value,
                    sourceDescription = "env:$varName",
                )
            }
        }
        return CredentialResolution.MissingOrInvalid(
            "No API key configured for ${provider.displayName}. Set an API key reference or one of: ${candidates.joinToString(", ")}.",
        )
    }

    private fun resolveExplicitSpec(spec: String, allowPrompt: Boolean): CredentialResolution = when {
        spec.startsWith("op://") -> gate.resolve(spec, allowPrompt) { resolveOnePassword(spec) }
        spec.startsWith("!") -> gate.resolve(spec, allowPrompt) { resolveShellCommand(spec.removePrefix("!").trim()) }
        spec.startsWith("env:", ignoreCase = true) -> resolveExplicitEnvVar(spec.substring(4).trim())
        spec.startsWith("\${") && spec.endsWith("}") && spec.length > 3 ->
            resolveExplicitEnvVar(spec.substring(2, spec.length - 1).trim())
        spec.startsWith("$") && spec.length > 1 && ENV_VAR_NAME_REGEX.matches(spec.substring(1)) ->
            resolveExplicitEnvVar(spec.substring(1))
        VARIABLE_PATH_REGEX.matches(spec) -> resolveVariablePath(spec)
        PERCENT_VARIABLE_REGEX.matches(spec) -> resolvePercentVariable(spec)
        looksLikeFilePath(spec) -> resolveKeyFile(spec)
        else -> bearerToken(
            token = spec,
            sourceDescription = "configured key",
        )
    }

    /**
     * A key with a line break or another control character cannot go in the request header. The HTTP
     * client would refuse it with an error that quotes the whole key, and that error is logged.
     */
    private fun bearerToken(token: String, sourceDescription: String): CredentialResolution =
        if (token.any { it.isISOControl() }) {
            CredentialResolution.MissingOrInvalid(
                "The API key from $sourceDescription must be one line of text, with no line breaks or tabs.",
            )
        } else {
            CredentialResolution.BearerToken(token, sourceDescription)
        }

    private fun resolveOnePassword(reference: String): CredentialResolution {
        if (reference.length <= "op://".length) {
            return CredentialResolution.MissingOrInvalid("1Password reference 'op://' is incomplete.")
        }
        val output = try {
            commandRunner.run(listOf("op", "read", reference), commandTimeoutMs) { gate.isPresenting }
        } catch (err: Exception) {
            return CredentialResolution.MissingOrInvalid(
                "Failed to execute 1Password CLI ('op'): ${err.message ?: err::class.simpleName}",
            )
        }
        if (output.exitCode != 0) {
            val reason = output.stderr.trim().ifEmpty { "exit code ${output.exitCode}" }
            return CredentialResolution.MissingOrInvalid("1Password CLI failed ($reason).")
        }
        val secret = output.stdout.trim()
        if (secret.isEmpty()) {
            return CredentialResolution.MissingOrInvalid("1Password CLI returned an empty credential.")
        }
        return bearerToken(
            token = secret,
            sourceDescription = "1Password (op://)",
        )
    }

    private fun resolveShellCommand(command: String): CredentialResolution {
        if (command.isEmpty()) {
            return CredentialResolution.MissingOrInvalid("Credential shell command after '!' is empty.")
        }
        val shellCmd = if ("win" in osName.lowercase()) {
            listOf("cmd.exe", "/c", command)
        } else {
            listOf("sh", "-c", command)
        }
        val output = try {
            commandRunner.run(shellCmd, commandTimeoutMs) { gate.isPresenting }
        } catch (err: Exception) {
            return CredentialResolution.MissingOrInvalid(
                "Credential command failed to start: ${err.message ?: err::class.simpleName}",
            )
        }
        if (output.exitCode != 0) {
            val reason = output.stderr.trim().ifEmpty { "exit code ${output.exitCode}" }
            return CredentialResolution.MissingOrInvalid("Credential command failed ($reason).")
        }
        val secret = output.stdout.trim()
        if (secret.isEmpty()) {
            return CredentialResolution.MissingOrInvalid("Credential command returned empty output.")
        }
        return bearerToken(
            token = secret,
            sourceDescription = "command",
        )
    }

    private fun resolveExplicitEnvVar(varName: String): CredentialResolution {
        if (varName.isEmpty() || !ENV_VAR_NAME_REGEX.matches(varName)) {
            return CredentialResolution.MissingOrInvalid("Invalid environment variable name '$varName'.")
        }
        val value = env(varName)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return CredentialResolution.MissingOrInvalid(
                "Environment variable '$varName' is unset or blank.",
            )
        return bearerToken(
            token = value,
            sourceDescription = "env:$varName",
        )
    }

    /** The key file at a path such as `$HOME/key` or `${HOME}/key`, as a shell reads it. */
    private fun resolveVariablePath(spec: String): CredentialResolution {
        val (braced, plain, rest) = checkNotNull(VARIABLE_PATH_REGEX.matchEntire(spec)).destructured
        return resolveKeyFileIn(varName = braced.ifEmpty { plain }, rest = rest)
    }

    /** `%NAME%` or a key file path such as `%USERPROFILE%\key`, as the Windows command line reads it. */
    private fun resolvePercentVariable(spec: String): CredentialResolution {
        val (varName, rest) = checkNotNull(PERCENT_VARIABLE_REGEX.matchEntire(spec)).destructured
        return if (rest.isEmpty()) resolveExplicitEnvVar(varName) else resolveKeyFileIn(varName, rest)
    }

    private fun resolveKeyFileIn(varName: String, rest: String): CredentialResolution {
        val folder = env(varName)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return CredentialResolution.MissingOrInvalid(
                "Environment variable '$varName' is unset or blank.",
            )
        return resolveKeyFile(folder + rest)
    }

    private fun resolveKeyFile(rawPath: String): CredentialResolution {
        val resolved = try {
            expandFilePath(rawPath)
        } catch (err: Exception) {
            return CredentialResolution.MissingOrInvalid(
                "Invalid key file path '$rawPath': ${err.message ?: err::class.simpleName}",
            )
        }
        if (!isRegularFile(resolved)) {
            return CredentialResolution.MissingOrInvalid("Key file does not exist or is not a regular file: $resolved")
        }
        val content = try {
            readFile(resolved).trim()
        } catch (err: Exception) {
            return CredentialResolution.MissingOrInvalid(
                "Failed to read key file $resolved: ${err.message ?: err::class.simpleName}",
            )
        }
        if (content.isEmpty()) {
            return CredentialResolution.MissingOrInvalid("Key file is empty: $resolved")
        }
        return bearerToken(
            token = content,
            sourceDescription = "file:${resolved.fileName}",
        )
    }

    private fun looksLikeFilePath(spec: String): Boolean {
        if (spec.startsWith("~/") || spec.startsWith("~\\")) return true
        if (spec == "~") return true
        if (spec.startsWith("file://", ignoreCase = true)) return true
        if (spec.startsWith("/") || spec.startsWith("./") || spec.startsWith("../")) return true
        if (spec.startsWith(".\\") || spec.startsWith("..\\")) return true
        // A file on a Windows server. It counts also when the server does not answer.
        if (spec.startsWith("\\\\")) return true
        if (WINDOWS_DRIVE_PREFIX_REGEX.containsMatchIn(spec)) return true
        return runCatching {
            val candidate = Path.of(spec)
            candidate.exists() && isRegularFile(candidate)
        }.getOrDefault(false)
    }

    private fun expandFilePath(rawPath: String): Path {
        val normalizedHome = userHome.toAbsolutePath().normalize()
        return when {
            rawPath == "~" -> normalizedHome
            rawPath.startsWith("~/") || rawPath.startsWith("~\\") -> {
                val rel = rawPath.substring(2)
                normalizedHome.resolve(rel).normalize()
            }
            rawPath.startsWith("file://", ignoreCase = true) -> {
                Path.of(java.net.URI(rawPath)).toAbsolutePath().normalize()
            }
            else -> Path.of(rawPath).toAbsolutePath().normalize()
        }
    }

    companion object {
        const val DEFAULT_CREDENTIAL_COMMAND_TIMEOUT_MS: Long = 10_000L

        private val ENV_VAR_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

        /** A path that starts with a variable: `${NAME}/rest` (group 1) or `$NAME/rest` (group 2). */
        private val VARIABLE_PATH_REGEX =
            Regex("^\\$(?:\\{([A-Za-z_][A-Za-z0-9_]*)\\}|([A-Za-z_][A-Za-z0-9_]*))([/\\\\].+)$")

        /** `%NAME%` (group 1), alone or at the start of a path (group 2). */
        private val PERCENT_VARIABLE_REGEX = Regex("^%([A-Za-z_][A-Za-z0-9_]*)%([/\\\\].+)?$")
        private val WINDOWS_DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:[/\\\\]")

        /** `true` for references whose helper can show an authorization prompt (`op://`, `!command`). */
        fun isPromptingCredentialSpec(spec: String): Boolean = spec.startsWith("op://") || spec.startsWith("!")

        fun envFallbackVarsFor(provider: InsightsProviderKind): List<String> = when (provider) {
            InsightsProviderKind.Local -> listOf("OLLAMA_API_KEY", "SYSTEMONE_API_KEY", "CIACOLA_INSIGHTS_API_KEY")
            InsightsProviderKind.TypeSafeJev -> listOf("TYPESAFE_API_KEY", "SYSTEMONE_API_KEY", "CIACOLA_INSIGHTS_API_KEY")
            InsightsProviderKind.CloudflareWorkersAi -> listOf(
                "CLOUDFLARE_API_TOKEN",
                "CLOUDFLARE_AUTH_TOKEN",
                "CF_API_TOKEN",
                "CIACOLA_INSIGHTS_API_KEY",
            )
            InsightsProviderKind.Custom -> listOf("SYSTEMONE_API_KEY", "CIACOLA_INSIGHTS_API_KEY")
        }
    }
}
