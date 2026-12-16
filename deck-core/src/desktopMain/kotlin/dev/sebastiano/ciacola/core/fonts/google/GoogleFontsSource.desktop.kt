package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontLicense
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One face that a `METADATA.pb` lists: its file name, `normal` or `italic` style, and weight. */
data class GoogleFontMetadataFace(val filename: String, val style: String?, val weight: Int?) {
    /** Whether the file is a variable font, which `google/fonts` names like `Bitter[wght].ttf`. */
    val isVariable: Boolean
        get() = '[' in filename
}

/** The size and Git blob hash of one file in the repository, from the GitHub contents listing. */
data class GoogleFontRemoteFile(val size: Long, val gitSha: String?)

/**
 * The files of the `google/fonts` repository at one [revision], fetched with no API key.
 *
 * Every file comes from jsDelivr (`cdn.jsdelivr.net/gh/google/fonts@<revision>/...`) first, and from
 * `raw.githubusercontent.com/google/fonts/<revision>/...` when jsDelivr fails or sends a file that
 * does not pass the check. The URL holds only public repository paths.
 */
class GoogleFontsSource(private val transport: GoogleFontsTransport, revision: String) {
    val revision: String = GoogleFontsPathGuard.requireRevision(revision)

    fun jsDelivrUrl(repoDir: String, file: String): String = "https://cdn.jsdelivr.net/gh/google/fonts@$revision/$repoDir/${encodeSegment(file)}"

    fun rawUrl(repoDir: String, file: String): String = "https://raw.githubusercontent.com/google/fonts/$revision/$repoDir/${encodeSegment(file)}"

    fun listingUrl(repoDir: String): String = "https://api.github.com/repos/google/fonts/contents/$repoDir?ref=$revision"

    /**
     * The bytes of [file] in [repoDir]. [check] returns a problem with the bytes, or `null` when they
     * are good; bytes with a problem count as a failed download and the next host is tried.
     *
     * Returns `null` when every host answers 404, so a caller can try another file name. Throws
     * [GoogleFontsException] when no host sends good bytes for another reason.
     */
    fun fetch(repoDir: String, file: String, maxBytes: Long, check: (ByteArray) -> String? = { null }): ByteArray? {
        GoogleFontsPathGuard.requireRepoDir(repoDir)
        GoogleFontsPathGuard.requireFileName(file)
        val problems = mutableListOf<String>()
        var allNotFound = true
        var integrityOnly = true
        for (url in listOf(jsDelivrUrl(repoDir, file), rawUrl(repoDir, file))) {
            val bytes = try {
                transport.get(url, maxBytes)
            } catch (error: GoogleFontsHttpStatusException) {
                if (error.status != 404) allNotFound = false
                integrityOnly = false
                problems += "${hostOf(url)}: HTTP ${error.status}"
                continue
            } catch (error: IOException) {
                allNotFound = false
                integrityOnly = false
                problems += "${hostOf(url)}: ${error.message ?: error.javaClass.simpleName}"
                continue
            }
            val problem = check(bytes) ?: return bytes
            allNotFound = false
            problems += "${hostOf(url)}: $problem"
        }
        if (allNotFound) return null
        val reason = if (integrityOnly) GoogleFontsException.Reason.Integrity else GoogleFontsException.Reason.Network
        val advice = if (integrityOnly) "" else " Check the internet connection and try again."
        throw GoogleFontsException(reason, "Could not download $repoDir/$file (${problems.joinToString("; ")}).$advice")
    }

    /** Like [fetch], but a file that no host has is an error too. */
    fun require(repoDir: String, file: String, maxBytes: Long, check: (ByteArray) -> String? = { null }): ByteArray =
        fetch(repoDir, file, maxBytes, check)
            ?: throw GoogleFontsException(GoogleFontsException.Reason.Network, "$repoDir/$file is not in the Google Fonts repository at $revision.")

    /**
     * The files in [repoDir] with their sizes and Git blob hashes, from the GitHub contents API, or
     * `null` when it does not answer (it allows few requests an hour without a key). The embedder
     * then checks each file without the hash.
     */
    fun listing(repoDir: String): Map<String, GoogleFontRemoteFile>? {
        GoogleFontsPathGuard.requireRepoDir(repoDir)
        val bytes = try {
            transport.get(listingUrl(repoDir), MAX_LISTING_BYTES)
        } catch (_: IOException) {
            return null
        }
        return runCatching { parseListing(bytes.decodeToString()) }.getOrNull()
    }

    companion object {
        const val MAX_LISTING_BYTES: Long = 1L shl 20

        private val json = Json { ignoreUnknownKeys = true }

        /** [segment] with every character other than letters, digits, `-`, `.`, `_` and `~` percent-encoded, such as `[` in `Bitter[wght].ttf`. */
        fun encodeSegment(segment: String): String = buildString {
            for (byte in segment.toByteArray(Charsets.UTF_8)) {
                val c = (byte.toInt() and 0xFF).toChar()
                if (c.isLetterOrDigit() && c.code < 0x80 || c in "-._~") append(c) else append("%%%02X".format(byte.toInt() and 0xFF))
            }
        }

        private fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/')

        /** Reads a GitHub contents API answer: one entry per file, with `name`, `size` and `sha`. */
        fun parseListing(text: String): Map<String, GoogleFontRemoteFile> =
            (json.parseToJsonElement(text) as JsonArray).mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                if (obj["type"]?.jsonPrimitive?.contentOrNull != "file") return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                name to GoogleFontRemoteFile(size, obj["sha"]?.jsonPrimitive?.contentOrNull)
            }.toMap()

        /** The Git blob hash of [bytes], as GitHub lists it: SHA-1 of `blob <size>\0` and the bytes. */
        fun gitBlobSha(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update("blob ${bytes.size}\u0000".toByteArray(Charsets.US_ASCII))
            return digest.digest(bytes).joinToString("") { "%02x".format(it) }
        }

        /** The license file names to try for [license], most likely first. */
        fun licenseFileNames(license: GoogleFontLicense): List<String> = when (license) {
            GoogleFontLicense.Ofl -> listOf("OFL.txt", "LICENSE.txt")
            GoogleFontLicense.Apache -> listOf("LICENSE.txt")
            GoogleFontLicense.Ufl -> listOf("UFL.txt", "LICENSE.txt")
        }
    }
}

/**
 * Reads the faces of a `METADATA.pb` file (protobuf text format): every top-level `fonts { ... }`
 * block, with its `filename`, `style` and `weight`. Other fields are ignored.
 */
object GoogleFontsMetadata {
    private val FILENAME = Regex("(?m)^\\s*filename\\s*:\\s*\"([^\"]*)\"")
    private val STYLE = Regex("(?m)^\\s*style\\s*:\\s*\"([^\"]*)\"")
    private val WEIGHT = Regex("(?m)^\\s*weight\\s*:\\s*(\\d+)")

    fun faces(text: String): List<GoogleFontMetadataFace> = fontBlocks(text).mapNotNull { block ->
        val filename = FILENAME.find(block)?.groupValues?.get(1) ?: return@mapNotNull null
        GoogleFontMetadataFace(
            filename = filename,
            style = STYLE.find(block)?.groupValues?.get(1),
            weight = WEIGHT.find(block)?.groupValues?.get(1)?.toIntOrNull(),
        )
    }

    /** The bodies of the top-level `fonts` messages, skipping comments and quoted strings. */
    private fun fontBlocks(text: String): List<String> {
        val blocks = mutableListOf<String>()
        var depth = 0
        var blockStart = -1
        var i = 0
        while (i < text.length) {
            when (val c = text[i]) {
                '#' -> while (i < text.length && text[i] != '\n') i++
                '"', '\'' -> {
                    i++
                    while (i < text.length && text[i] != c && text[i] != '\n') {
                        if (text[i] == '\\') i++
                        i++
                    }
                }
                '{' -> {
                    if (depth == 0 && isFontsField(text, i)) blockStart = i + 1
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && blockStart >= 0) {
                        blocks += text.substring(blockStart, i)
                        blockStart = -1
                    }
                    if (depth < 0) return blocks
                }
            }
            i++
        }
        return blocks
    }

    /** Whether the `{` at [brace] opens a field named `fonts`. */
    private fun isFontsField(text: String, brace: Int): Boolean {
        var j = brace - 1
        while (j >= 0 && (text[j].isWhitespace() || text[j] == ':')) j--
        val end = j + 1
        while (j >= 0 && (text[j].isLetterOrDigit() || text[j] == '_')) j--
        return text.substring(j + 1, end) == "fonts"
    }
}
