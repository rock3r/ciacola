package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Fetches a tiny TrueType subset of one Google Fonts family, with only the glyphs of a preview text.
 *
 * It asks the keyless CSS2 endpoint (`fonts.googleapis.com/css2?family=<family>&text=<text>`) for
 * the stylesheet, then downloads the font file that the stylesheet names on `fonts.gstatic.com`.
 * [transport] sends a generic user agent, so Google answers with a `.ttf` file, not WOFF2, which
 * Skia reads directly. A subset of a family name is usually 2 to 10 KB.
 *
 * The bytes are returned in memory only. A caller must not keep them on disk.
 */
class GoogleFontPreviewSubsetSource(private val transport: GoogleFontsTransport) {

    /**
     * The CSS2 address for [family] limited to the characters of [text]. CSS2 answers 400 for a style
     * that a family lacks, and an address with no style means upright at weight 400. So a family with no
     * upright style asks for its italic instead, and one without weight 400 for the weight closest to it.
     */
    fun cssUrl(family: GoogleFontFamily, text: String): String {
        val name = URLEncoder.encode(family.family.trim(), Charsets.UTF_8)
        val style = if (family.hasUpright) weightAxis(family) else ":ital@1"
        val sample = URLEncoder.encode(text, Charsets.UTF_8).replace("+", "%20")
        return "$CSS_ENDPOINT?family=$name$style&text=$sample"
    }

    private fun weightAxis(family: GoogleFontFamily): String {
        val inAxis = family.axis("wght")?.let { DEFAULT_WEIGHT.toFloat() in it.minValue..it.maxValue } ?: false
        if (inAxis || DEFAULT_WEIGHT in family.weights) return ""
        val closest = family.weights.minByOrNull { abs(it - DEFAULT_WEIGHT) } ?: return ""
        return ":wght@$closest"
    }

    /**
     * The subset font bytes of [family] for [text], or `null` when Google Fonts does not serve the
     * family (an HTTP 400 or 404, or a stylesheet with no TrueType file).
     *
     * Throws [IOException] for a network error, so the caller can try again later. A web page in place
     * of an answer, such as the login page of a network, is a network error too.
     */
    fun fetch(family: GoogleFontFamily, text: String): ByteArray? {
        // The subset comes from a second host. Its connection opens while the stylesheet loads,
        // so the two TLS handshakes of a first preview overlap instead of running one after the other.
        transport.preconnect(FONT_HOST_URL)
        val css = try {
            transport.get(cssUrl(family, text), MAX_CSS_BYTES).orThrowIfWebPage().decodeToString()
        } catch (error: GoogleFontsHttpStatusException) {
            if (error.status == 400 || error.status == 404) return null
            throw error
        }
        val fontUrl = fontUrlIn(css) ?: return null
        return try {
            transport.get(fontUrl, MAX_SUBSET_BYTES).orThrowIfWebPage()
        } catch (error: GoogleFontsHttpStatusException) {
            if (error.status == 404) return null
            throw error
        }
    }

    /** These bytes, unless they start like an HTML page. Neither a stylesheet nor a font starts with `<`. */
    private fun ByteArray.orThrowIfWebPage(): ByteArray {
        val start = decodeToString(endIndex = minOf(size, PAGE_START_BYTES)).trimStart { it.isWhitespace() || it == '\uFEFF' }
        if (start.startsWith('<')) throw IOException("A web page came in place of a font")
        return this
    }

    /** Prepares [transport] for the first fetch, without a request. Blocks: call it off the UI thread. */
    fun warmUp() = transport.warmUp()

    companion object {
        const val CSS_ENDPOINT: String = "https://fonts.googleapis.com/css2"
        const val FONT_HOST: String = "fonts.gstatic.com"

        /** The address [fetch] opens a connection to early: the root of [FONT_HOST], with no user data. */
        internal const val FONT_HOST_URL: String = "https://$FONT_HOST/"
        const val MAX_CSS_BYTES: Long = 64L shl 10

        /** A subset of a short text stays small even for a CJK family; this only stops a runaway answer. */
        const val MAX_SUBSET_BYTES: Long = 2L shl 20

        /** The weight that CSS2 serves when an address names none. */
        private const val DEFAULT_WEIGHT = 400

        /** How much of an answer to look at for the start of a web page. */
        private const val PAGE_START_BYTES = 256

        private val TRUETYPE_SRC = Regex("""src:\s*url\(\s*['"]?([^'")\s]+)['"]?\s*\)\s*format\(\s*['"]truetype['"]\s*\)""")

        /**
         * The first TrueType file in a CSS2 stylesheet, or `null` when there is none. Only an
         * HTTPS address on [FONT_HOST] is accepted, so a stylesheet cannot send the download
         * anywhere else.
         */
        fun fontUrlIn(css: String): String? = TRUETYPE_SRC.findAll(css)
            .map { it.groupValues[1] }
            .firstOrNull { url ->
                val uri = runCatching { URI(url) }.getOrNull()
                uri != null && uri.scheme == "https" && uri.host == FONT_HOST && uri.userInfo == null && uri.port == -1
            }
    }
}
