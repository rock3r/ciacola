package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.LegacyOverridesImporter
import dev.sebastiano.ciacola.document.decodeDeckBytes
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * CLI runner backing `:deck:importLegacyOverrides`. Isolated from runtime deck loading
 * so authored deck content never reads `.storyboard/`.
 *
 * Each deck is written atomically, and only when the file still has the bytes that were read. When
 * the file changed during the import, the deck is not written, the legacy files stay where they
 * are, and the run exits with 1. The legacy files move to the archive only after the deck is saved.
 */
internal object LegacyOverridesImporterCli {
    /**
     * Runs the import and returns the exit code. [beforeWrite] runs just before the on-disk check of
     * each deck that changes; tests use it to change the file in between.
     */
    fun run(
        args: Array<String>,
        resolveDecksDir: (String?) -> File,
        beforeWrite: (Path) -> Unit = {},
    ): Int {
        val dirArg = args.firstOrNull { it.startsWith("--dir=") }?.removePrefix("--dir=")
        val storyboardDirArg = args.firstOrNull { it.startsWith("--storyboard-dir=") }?.removePrefix("--storyboard-dir=")
        val deckFilter = args.firstOrNull { it.startsWith("--deck=") }?.removePrefix("--deck=")
        val decksDir = resolveDecksDir(dirArg)
        if (!decksDir.isDirectory) {
            System.err.println("Decks directory not found: ${decksDir.absolutePath}")
            return 1
        }
        val storyboardDir = if (storyboardDirArg != null) File(storyboardDirArg) else File(".storyboard")
        if (!storyboardDir.isDirectory) {
            println("No legacy .storyboard directory at ${storyboardDir.absolutePath}; nothing to import.")
            return 0
        }

        val deckFiles = decksDir.listFiles { f -> f.isFile && f.name.endsWith(".deck.json") }
            ?.filter { deckFilter == null || it.name.removeSuffix(".deck.json") == deckFilter }
            ?.sortedBy { it.name }
            .orEmpty()
        if (deckFiles.isEmpty() && deckFilter != null) {
            System.err.println("No deck '$deckFilter' in ${decksDir.absolutePath}; nothing was imported.")
            return 1
        }
        if (deckFiles.isEmpty()) {
            println("No matching *.deck.json files found in ${decksDir.absolutePath}.")
            return 0
        }

        var failed = false
        for (file in deckFiles) {
            val deckId = file.name.removeSuffix(".deck.json")
            val reg = AllDocumentDecks.byId(deckId)
            val specimens = reg?.specimens ?: AllDocumentDecks.allSpecimens
            val rawBytes = Files.readAllBytes(file.toPath())
            val readFingerprint = DeckFileWrites.fingerprint(rawBytes)
            val decoded = decodeDeckBytes(rawBytes, specimens = specimens, effects = BuildEffectRegistry.Standard)
            val success = when (decoded) {
                is DeckDecodeResult.Success -> decoded
                is DeckDecodeResult.ReadOnlyNewerFormat -> {
                    System.err.println("${file.name}: skipping newer format (${decoded.message})")
                    continue
                }
                is DeckDecodeResult.Failure -> {
                    System.err.println("${file.name}: cannot import into invalid deck (${countOf(decoded.errors.size, "error")})")
                    failed = true
                    continue
                }
            }

            val candidateDir = File(storyboardDir, deckId).takeIf { it.isDirectory }
                ?: storyboardDir.takeIf { deckId == "foundation" }
                ?: continue

            val elemFile = firstExisting(candidateDir, "element-overrides.json", "elements.json")
            val timelineFile = firstExisting(candidateDir, "timeline-overrides.json", "timeline.json")
            val designByTheme = LinkedHashMap<String, Path>()
            val sharedDesign = firstExisting(candidateDir, "design-system-overrides.json", "design-system.json")
            for (themeName in success.document.themes.keys.sorted()) {
                val perTheme = firstExisting(
                    candidateDir,
                    "design-system-$themeName.json",
                    "design-$themeName.json",
                )
                val resolved = perTheme ?: sharedDesign
                if (resolved != null) {
                    designByTheme[themeName] = resolved
                }
            }
            if (elemFile == null && timelineFile == null && designByTheme.isEmpty()) {
                continue
            }

            val archiveDir = storyboardDir.toPath().resolve("archived-legacy").resolve(deckId)
            // Import with no archive folder: the legacy files move only after the deck is saved, so a
            // refused or failed write leaves them in place for the next run.
            val report = try {
                LegacyOverridesImporter.importFromFiles(
                    document = success.document,
                    specimens = specimens,
                    elementOverridesFile = elemFile,
                    timelineOverridesFile = timelineFile,
                    designSystemOverridesByTheme = designByTheme,
                    archiveDir = null,
                )
            } catch (_: IllegalArgumentException) {
                // Not JSON, or not the expected shape. The parser's message quotes the file, so it is not printed.
                System.err.println(
                    "${file.name}: a legacy file in $candidateDir is damaged. The deck was not " +
                        "written and the legacy files were left in place.",
                )
                failed = true
                continue
            }

            val postLoadErrors = DeckDocumentCodec.validate(
                document = report.document,
                specimens = specimens,
                effects = BuildEffectRegistry.Standard,
            ).filter { it.severity == IssueSeverity.LoadError }
            if (postLoadErrors.isNotEmpty()) {
                System.err.println("${file.name}: imported document failed validation (${countOf(postLoadErrors.size, "load error")}); not writing:")
                postLoadErrors.forEach { System.err.println("  ${it.code} @ ${it.address}: ${it.message}") }
                failed = true
                continue
            }

            // Move the legacy files to the archive before the write, and back when the write does not
            // happen. A legacy file is then either still in place and not in the deck, or archived and
            // in the deck, so a retry never applies its overrides twice.
            val legacyFiles = listOfNotNull(elemFile, timelineFile) +
                designByTheme.entries.sortedBy { it.key }.map { it.value }
            val moved = try {
                LegacyOverridesImporter.moveToArchive(legacyFiles, archiveDir)
            } catch (error: IOException) {
                System.err.println(
                    "${file.name}: could not move the legacy files to $archiveDir (${error.message}). " +
                        "The deck was not written and the legacy files were left in place.",
                )
                failed = true
                continue
            }
            val archivedFiles = moved.map { it.archived }
            if (report.document != success.document) {
                val writeError = try {
                    beforeWrite(file.toPath())
                    if (DeckFileWrites.fingerprintOf(file.toPath()) != readFingerprint) {
                        "the file changed on disk during the import"
                    } else {
                        DeckFileWrites.writeAtomically(file.toPath(), CanonicalJson.print(report.document))
                        null
                    }
                } catch (error: IOException) {
                    "the deck could not be written (${error.message})"
                }
                if (writeError != null) {
                    val restored = runCatching { LegacyOverridesImporter.restoreFromArchive(moved) }
                    System.err.println(
                        if (restored.isSuccess) {
                            "${file.name}: $writeError. The deck was not written and the legacy files were " +
                                "left in place. Run the command again."
                        } else {
                            "${file.name}: $writeError. The deck was not written, and the legacy files could " +
                                "not be moved back from $archiveDir (${restored.exceptionOrNull()?.message}). " +
                                "Move them back by hand before you run the command again."
                        },
                    )
                    failed = true
                    continue
                }
            }
            println("Imported legacy overrides for $deckId: ${report.appliedItems.size} applied, ${report.unplacedItems.size} unplaced, ${archivedFiles.size} archived.")
            for (item in report.unplacedItems) {
                println("  [unplaced] $item")
            }
            for (archived in archivedFiles) {
                println("  [archived] $archived")
            }
        }

        return if (failed) 1 else 0
    }

    private fun firstExisting(dir: File, vararg names: String): Path? =
        names.map { File(dir, it) }.firstOrNull { it.isFile }?.toPath()
}
