package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.decodeDeckBytes
import dev.sebastiano.ciacola.forExternalFile
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * CLI entry point backing Gradle tasks `:deck:formatDecks`, `:deck:verifyDecksCanonical`,
 * and `:deck:importLegacyOverrides`.
 */
object DeckCanonicalizerCli {
    private val modeFlags = setOf("--format", "--verify")

    @JvmStatic
    fun main(args: Array<String>) {
        val code = run(args)
        if (code != 0) {
            exitProcess(code)
        }
    }

    /** The command that formats the decks in [decksDir]. */
    internal fun formatCommand(decksDir: File, command: CiacolaCommand = CiacolaCommand.current()): String =
        command.line("format ${command.option("dir", decksDir.absolutePath)}")

    /** Runs one command and returns its exit code, so that [DeckCli] can run several in one JVM. */
    fun run(args: Array<String>): Int = run(args, beforeWrite = {})

    /** [run] with a test hook: [beforeWrite] gets each deck file right before the check that precedes its write. */
    internal fun run(args: Array<String>, beforeWrite: (Path) -> Unit): Int {
        if ("--import-legacy-overrides" in args) {
            return LegacyOverridesImporterCli.run(args, { resolveDecksDir(it) })
        }
        val verifyOnly = "--verify" in args
        val decksDir = runCatching { decksDir(args.toList()) }.getOrElse { error ->
            System.err.println("Error: ${error.message}")
            return 2
        }
        if (!decksDir.isDirectory) {
            System.err.println("Decks directory not found: ${decksDir.absolutePath}")
            return 1
        }

        val deckFiles = decksDir.listFiles { f ->
            f.isFile && !f.name.startsWith(".") && f.name.endsWith(".deck.json")
        }
            ?.sortedBy { it.name }
            .orEmpty()
        if (deckFiles.isEmpty()) {
            System.err.println("No *.deck.json files found in ${decksDir.absolutePath}")
            return 1
        }

        var failed = false
        for (file in deckFiles) {
            val stem = file.name.removeSuffix(".deck.json")
            val specimens = AllDocumentDecks.resolveSpecimensForDeck(stem)
            // A renamed deck file keeps its id, and its images can still be in the folder with that id.
            val assetFolders = setOf("$stem.assets", "${DeckEntry.forExternalFile(file.toPath()).id}.assets")
            val rawBytes = Files.readAllBytes(file.toPath())
            val decoded = decodeDeckBytes(
                bytes = rawBytes,
                specimens = specimens,
                effects = BuildEffectRegistry.Standard,
                assetExists = { src ->
                    val norm = src.removePrefix("/")
                    val classLoader = DeckCanonicalizerCli::class.java.classLoader
                    assetFolders.any { File(File(decksDir, it), norm).isFile || classLoader.getResource("decks/$it/$norm") != null } ||
                        File(decksDir, norm).isFile ||
                        classLoader.getResource(norm) != null
                },
            )
            val success = when (decoded) {
                is DeckDecodeResult.Success -> decoded
                is DeckDecodeResult.ReadOnlyNewerFormat -> {
                    System.err.println("${file.name}: ${decoded.message}")
                    failed = true
                    continue
                }
                is DeckDecodeResult.Failure -> {
                    System.err.println("${file.name}: decode failed with ${countOf(decoded.errors.size, "error")}:")
                    decoded.errors.forEach { System.err.println("  [${it.severity}] ${it.code} @ ${it.address}: ${it.message}") }
                    failed = true
                    continue
                }
            }

            val lintErrors = success.lintIssues.filter { it.severity == IssueSeverity.LintError }
            if (lintErrors.isNotEmpty()) {
                System.err.println("${file.name}: ${countOf(lintErrors.size, "lint error")}:")
                lintErrors.forEach { System.err.println("  [${it.severity}] ${it.code} @ ${it.address}: ${it.message}") }
                failed = true
                continue
            }

            val raw = String(rawBytes, StandardCharsets.UTF_8)
            val canonical = CanonicalJson.print(success.document)
            if (verifyOnly) {
                if (canonical != raw) {
                    System.err.println("${file.name}: NOT canonical JSON (run `${formatCommand(decksDir)}` to normalize).")
                    failed = true
                }
            } else if (canonical != raw) {
                beforeWrite(file.toPath())
                if (DeckFileWrites.fingerprintOf(file.toPath()) != DeckFileWrites.fingerprint(rawBytes)) {
                    System.err.println("${file.name}: the file changed on disk while it was formatted, so it was not written. Run the command again.")
                    failed = true
                    continue
                }
                DeckFileWrites.writeAtomically(file.toPath(), canonical)
                println("Formatted ${file.name}")
            }
        }

        return if (failed) 1 else 0
    }

    /**
     * The decks folder that [run] formats or verifies for [args]: `--dir=<folder>`, or the
     * repository decks folder. Relative paths resolve against [cwd] (the JVM's working folder when
     * null). The format preflight in the command line uses this too, so both always agree. A
     * repeated `--dir` is an error, and so is any argument the command does not know: ignoring
     * `--dir <folder>` or `--help` would format the repository decks instead.
     */
    fun decksDir(args: List<String>, cwd: File? = null): File {
        args.firstOrNull { it !in modeFlags && !it.startsWith("--dir=") }?.let { unknown ->
            throw IllegalArgumentException("Unknown argument: $unknown. The only option is --dir=<folder>.")
        }
        val dirs = args.filter { it.startsWith("--dir=") }.map { it.removePrefix("--dir=") }
        require(dirs.size <= 1) { "--dir is given more than once. Give it once." }
        fun file(path: String) = File(path).let { if (it.isAbsolute || cwd == null) it else File(cwd, path) }
        return dirs.singleOrNull()?.let(::file) ?: resolveDecksDir(null, ::file)
    }

    private fun resolveDecksDir(dirArg: String?, file: (String) -> File = ::File): File = if (dirArg != null) {
        file(dirArg)
    } else {
        file("deck/src/desktopMain/resources/decks").takeIf { it.isDirectory }
            ?: file("src/desktopMain/resources/decks")
    }
}
