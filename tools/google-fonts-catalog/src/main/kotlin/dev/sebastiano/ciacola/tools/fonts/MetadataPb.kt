package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontLicense
import java.io.ByteArrayOutputStream

/** A value in a protobuf text-format message: a scalar written as text, or a nested message. */
sealed interface PbValue {
    data class Scalar(val text: String) : PbValue

    data class Message(val fields: List<Pair<String, PbValue>>) : PbValue {
        fun all(name: String): List<PbValue> = fields.filter { it.first == name }.map { it.second }

        fun strings(name: String): List<String> = all(name).filterIsInstance<Scalar>().map { it.text }

        fun string(name: String): String? = strings(name).firstOrNull()

        fun messages(name: String): List<Message> = all(name).filterIsInstance<Message>()
    }
}

/**
 * A small reader for the protobuf text format of the `METADATA.pb` files in `google/fonts`.
 *
 * It supports comments, quoted strings with C escapes (including octal and hex bytes, decoded as
 * UTF-8), bare scalars (numbers, enums, booleans), nested messages with or without a colon, and
 * the `<` `>` message delimiters. It does not need the schema, so unknown fields are kept.
 */
class PbTextParser private constructor(private val text: String) {
    private var pos = 0

    companion object {
        /** Parses [text] or throws [IllegalArgumentException] with the position of the error. */
        fun parse(text: String): PbValue.Message = PbTextParser(text).parseFields(endChar = null)
    }

    private fun parseFields(endChar: Char?): PbValue.Message {
        val fields = ArrayList<Pair<String, PbValue>>()
        while (true) {
            skipSpace()
            if (pos >= text.length) {
                if (endChar != null) fail("Missing '$endChar'")
                return PbValue.Message(fields)
            }
            val c = text[pos]
            if (endChar != null && c == endChar) {
                pos++
                return PbValue.Message(fields)
            }
            val name = identifier()
            skipSpace()
            var colon = false
            if (peek() == ':') {
                pos++
                colon = true
                skipSpace()
            }
            val value: PbValue = when (peek()) {
                '{' -> { pos++; parseFields('}') }
                '<' -> { pos++; parseFields('>') }
                else -> {
                    if (!colon) fail("Expected ':' after '$name'")
                    PbValue.Scalar(scalar())
                }
            }
            fields += name to value
            skipSpace()
            if (peek() == ';' || peek() == ',') pos++
        }
    }

    private fun peek(): Char? = text.getOrNull(pos)

    private fun skipSpace() {
        while (pos < text.length) {
            val c = text[pos]
            when {
                c.isWhitespace() -> pos++
                c == '#' -> while (pos < text.length && text[pos] != '\n') pos++
                else -> return
            }
        }
    }

    private fun identifier(): String {
        val start = pos
        while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] == '_' || text[pos] == '.')) pos++
        if (start == pos) fail("Expected a field name")
        return text.substring(start, pos)
    }

    private fun scalar(): String {
        val c = peek() ?: fail("Expected a value")
        if (c == '"' || c == '\'') {
            // Adjacent string literals are concatenated, as in the protobuf text format.
            val builder = StringBuilder()
            while (peek() == '"' || peek() == '\'') {
                builder.append(quoted())
                skipSpace()
            }
            return builder.toString()
        }
        val start = pos
        while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] in "+-._")) pos++
        if (start == pos) fail("Expected a value")
        return text.substring(start, pos)
    }

    private fun quoted(): String {
        val quote = text[pos++]
        val bytes = ByteArrayOutputStream()
        fun appendChar(ch: Char) = bytes.write(ch.toString().toByteArray(Charsets.UTF_8))
        while (true) {
            if (pos >= text.length) fail("Unterminated string")
            val c = text[pos++]
            when {
                c == quote -> return bytes.toByteArray().toString(Charsets.UTF_8)
                c == '\n' -> fail("Line break inside a string")
                c != '\\' -> {
                    if (Character.isHighSurrogate(c) && pos < text.length) {
                        bytes.write("$c${text[pos++]}".toByteArray(Charsets.UTF_8))
                    } else {
                        appendChar(c)
                    }
                }
                else -> {
                    if (pos >= text.length) fail("Unterminated escape")
                    when (val e = text[pos++]) {
                        'n' -> bytes.write('\n'.code)
                        't' -> bytes.write('\t'.code)
                        'r' -> bytes.write('\r'.code)
                        'a' -> bytes.write(7)
                        'b' -> bytes.write(8)
                        'f' -> bytes.write(12)
                        'v' -> bytes.write(11)
                        '\\', '\'', '"', '?' -> bytes.write(e.code)
                        'x', 'X' -> {
                            val start = pos
                            while (pos < text.length && pos - start < 2 && text[pos].isHexDigit()) pos++
                            if (start == pos) fail("Empty hex escape")
                            bytes.write(text.substring(start, pos).toInt(16))
                        }
                        in '0'..'7' -> {
                            val start = pos - 1
                            while (pos < text.length && pos - start < 3 && text[pos] in '0'..'7') pos++
                            bytes.write(text.substring(start, pos).toInt(8) and 0xFF)
                        }
                        else -> fail("Unknown escape '\\$e'")
                    }
                }
            }
        }
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun fail(message: String): Nothing {
        val line = text.substring(0, pos.coerceAtMost(text.length)).count { it == '\n' } + 1
        throw IllegalArgumentException("$message at line $line")
    }
}

/** One `fonts` entry of a `METADATA.pb` file. */
data class FontFileMetadata(
    val style: String,
    val weight: Int,
    val filename: String,
) {
    val isItalic: Boolean
        get() = style.equals("italic", ignoreCase = true)
}

/** The fields of a `METADATA.pb` file that the catalog uses. */
data class FamilyMetadata(
    val name: String,
    val repoDir: String,
    val license: GoogleFontLicense,
    val categories: List<GoogleFontCategory>,
    val fonts: List<FontFileMetadata>,
    val subsets: List<String>,
    /** The `axes` entries as `tag` to `min..max`. The catalog prefers the `fvar` values of the font. */
    val axes: List<Triple<String, Float, Float>>,
) {
    /**
     * The face that represents the family for metrics and `fvar` axes: an upright face before an
     * italic one, then the weight closest to 400, then the file name.
     */
    val representative: FontFileMetadata?
        get() = fonts.minWithOrNull(
            compareBy<FontFileMetadata> { if (it.isItalic) 1 else 0 }
                .thenBy { kotlin.math.abs(it.weight - 400) }
                .thenBy { it.filename },
        )

    companion object {
        /** Subsets that Google Fonts uses internally and that say nothing about coverage. */
        private val IGNORED_SUBSETS = setOf("menu")

        /**
         * Reads a `METADATA.pb` file from the folder [repoDir] (for example `ofl/bitter`).
         * Throws [IllegalArgumentException] when the text is not valid or a required field is missing.
         */
        fun parse(repoDir: String, text: String): FamilyMetadata {
            val message = PbTextParser.parse(text)
            val name = message.string("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("$repoDir: METADATA.pb has no name")
            val license = message.string("license")?.let(GoogleFontLicense::fromMetadata)
                ?: GoogleFontLicense.entries.firstOrNull { repoDir.startsWith(it.repoFolder + "/") }
                ?: throw IllegalArgumentException("$repoDir: unknown license '${message.string("license")}'")
            val fonts = message.messages("fonts").mapNotNull { font ->
                val filename = font.string("filename") ?: return@mapNotNull null
                FontFileMetadata(
                    style = font.string("style") ?: "normal",
                    weight = font.string("weight")?.toIntOrNull() ?: 400,
                    filename = filename,
                )
            }
            val axes = message.messages("axes").mapNotNull { axis ->
                val tag = axis.string("tag") ?: return@mapNotNull null
                val min = axis.string("min_value")?.toFloatOrNull() ?: return@mapNotNull null
                val max = axis.string("max_value")?.toFloatOrNull() ?: return@mapNotNull null
                Triple(tag, min, max)
            }
            return FamilyMetadata(
                name = name,
                repoDir = repoDir,
                license = license,
                categories = message.strings("category").mapNotNull(GoogleFontCategory::fromMetadata).distinct(),
                fonts = fonts,
                subsets = message.strings("subsets").map { it.trim() }.filter { it.isNotEmpty() && it !in IGNORED_SUBSETS },
                axes = axes,
            )
        }
    }
}
