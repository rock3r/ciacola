package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.paths.deckSideFileStem
import dev.sebastiano.ciacola.document.CiacolaDocumentException
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.packDeck
import dev.sebastiano.ciacola.document.unpackDeck
import java.io.IOException
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/**
 * `--pack` puts a `.deck.json` deck with its images, fonts and side files into one `.ciacola` document.
 * `--unpack` writes them back as separate files.
 */
internal object DeckDocumentFileCli {

    const val PACK_FLAG: String = "--pack"
    const val UNPACK_FLAG: String = "--unpack"

    fun handles(args: Array<String>): Boolean = PACK_FLAG in args || UNPACK_FLAG in args

    private fun value(args: Array<String>, flag: String): String? =
        args.firstOrNull { it.startsWith("$flag=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }

    private fun asksForHelp(args: Array<String>): Boolean = "--help" in args || "-h" in args

    /** The error [run] reports for [args] before it does any work, or null. */
    internal fun argumentError(args: Array<String>): String? {
        if (asksForHelp(args)) return null
        val packs = PACK_FLAG in args
        if (packs && UNPACK_FLAG in args) return "Use $PACK_FLAG or $UNPACK_FLAG, not both"
        val mode = if (packs) PACK_FLAG else UNPACK_FLAG
        val switches = if (packs) setOf(mode, "--overwrite", "--allow-missing") else setOf(mode, "--overwrite")
        val values = if (packs) listOf("--deck", "--dir", "--out") else listOf("--deck", "--out")
        val unknown = args.firstOrNull { arg -> arg !in switches && values.none { arg.startsWith("$it=") } }
        val out = value(args, "--out")
        return when {
            unknown != null -> "Unknown flag: $unknown. ${usage(mode)}"
            value(args, "--deck") == null -> "$mode needs --deck. ${usage(mode)}"
            packs && value(args, "--deck").orEmpty().endsWith(CiacolaDocumentFormat.EXTENSION, ignoreCase = true) ->
                "${value(args, "--deck")} is already a ${CiacolaDocumentFormat.EXTENSION} document"
            packs && out != null && !out.endsWith(CiacolaDocumentFormat.EXTENSION, ignoreCase = true) ->
                "--out must be a file that ends in ${CiacolaDocumentFormat.EXTENSION}: $out"
            else -> null
        }
    }

    private fun usage(mode: String): String = if (mode == PACK_FLAG) {
        "Usage: ${CiacolaCommand.current().prefix} pack --deck=<id|path> [--dir=<decks folder>] [--out=<file.ciacola>] " +
            "[--overwrite] [--allow-missing]"
    } else {
        "Usage: ${CiacolaCommand.current().prefix} unpack --deck=<file.ciacola> [--out=<dir>] [--overwrite]"
    }

    fun run(args: Array<String>, out: PrintStream = System.out, err: PrintStream = System.err): Int {
        if (asksForHelp(args)) {
            printHelp(args, out)
            return 0
        }
        argumentError(args)?.let { problem ->
            err.println("Error: $problem")
            return 1
        }
        return try {
            if (PACK_FLAG in args) pack(args, out, err) else unpack(args, out)
        } catch (e: CiacolaDocumentException) {
            val hint = when (e.reason) {
                CiacolaDocumentException.Reason.AlreadyExists -> "\nUse --overwrite to replace files."
                CiacolaDocumentException.Reason.MissingFiles -> "\nAdd the files, or use --allow-missing to pack without them."
                else -> ""
            }
            err.println("Error: ${e.message}$hint")
            1
        } catch (e: NoSuchFileException) {
            err.println("Error: File not found: ${e.message}")
            1
        } catch (e: IOException) {
            err.println("Error: ${e::class.simpleName}: ${e.message}")
            1
        }
    }

    private fun printHelp(args: Array<String>, out: PrintStream) {
        if (PACK_FLAG in args) {
            out.println(usage(PACK_FLAG))
            out.println("Puts a deck with its images, fonts and side files into one .ciacola document.")
            out.println("Without --out, the document is written next to the deck file.")
            out.println("--overwrite replaces an existing document. --allow-missing packs a deck even when files are missing.")
        }
        if (UNPACK_FLAG in args) {
            out.println(usage(UNPACK_FLAG))
            out.println("Writes the deck in a .ciacola document as <deckId>.deck.json, with its images, fonts and side files.")
            out.println("Without --out, they go into a new folder next to the document, with the name of the document.")
            out.println("--overwrite replaces files with the same name. Other files stay.")
        }
    }

    private fun pack(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        val resolved = try {
            DeckAgentCli.resolveAndDecodeDeck(value(args, "--deck").orEmpty(), value(args, "--dir"))
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            err.println("Error: ${e.message ?: "Failed to open deck"}")
            return 1
        }
        val source = resolved.source
        if (source !is DeckSource.File) {
            err.println("Error: ${resolved.entry.id} is built into Ciacola. Only a deck in a .deck.json file can be packed.")
            return 1
        }
        val deck = when (val decoded = resolved.decodeResult) {
            is DeckDecodeResult.Success -> decoded.document
            is DeckDecodeResult.ReadOnlyNewerFormat -> {
                err.println("Error: ${decoded.message}")
                return 1
            }
            is DeckDecodeResult.Failure -> {
                printDeckErrors(source, decoded.errors, err)
                return 1
            }
        }
        val bytes = Files.readAllBytes(source.file)
        if (DeckFileSync.sha256Hex(bytes) != resolved.fingerprint) {
            err.println("Error: ${source.file} changed while it was read. Try again.")
            return 1
        }

        val stem = deckSideFileStem(source.file.fileName.toString())
        val target = value(args, "--out")?.let { Path.of(it).toAbsolutePath().normalize() }
            ?: source.file.resolveSibling(stem + CiacolaDocumentFormat.EXTENSION)
        val packed = packDeck(
            deckFile = source.file,
            deckBytes = bytes,
            deck = deck,
            target = target,
            overwrite = "--overwrite" in args,
            allowMissing = "--allow-missing" in args,
            isBuiltIn = { src, isFont -> isBuiltIn(deck.id, src, isFont) },
        )
        packed.missing.forEach { err.println("Warning: missing $it") }
        out.println("Packed ${countOf(packed.fileCount, "file")} into ${packed.document}")
        return 0
    }

    /** Whether an image or font [src] is part of the app, so the deck finds it on every computer. */
    private fun isBuiltIn(deckId: String, src: String, isFont: Boolean): Boolean =
        if (isFont) {
            ClasspathFontResourceLoader().exists(src)
        } else {
            DeckAgentCli.assetExistsOnDiskOrClasspath(deckId, src, deckDir = null, assetsDir = null)
        }

    private fun unpack(args: Array<String>, out: PrintStream): Int {
        val document = Path.of(value(args, "--deck").orEmpty()).toAbsolutePath().normalize()
        val name = document.fileName?.toString().orEmpty()
        val hasEnding = name.endsWith(CiacolaDocumentFormat.EXTENSION, ignoreCase = true)
        val folder = value(args, "--out")?.let { Path.of(it) }
            ?: document.resolveSibling(if (hasEnding) name.dropLast(CiacolaDocumentFormat.EXTENSION.length) else "$name-deck")
        val unpacked = unpackDeck(document, folder, overwrite = "--overwrite" in args)
        out.println("Unpacked ${countOf(unpacked.fileCount, "file")}. The deck is ${unpacked.deckFile}")
        if (unpacked.unknownEntries.isNotEmpty()) {
            out.println("This version of Ciacola does not know these files. They are kept in the .extras folder:")
            unpacked.unknownEntries.forEach { out.println("  $it") }
        }
        if (unpacked.leftInPlace.isNotEmpty()) {
            out.println("These older files are not in the document. They were not changed:")
            unpacked.leftInPlace.forEach { out.println("  $it") }
        }
        return 0
    }
}
