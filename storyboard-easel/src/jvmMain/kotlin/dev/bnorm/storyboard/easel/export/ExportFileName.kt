package dev.bnorm.storyboard.easel.export

/**
 * The most UTF-8 bytes [exportFileName] returns. Most file systems allow 255 for the whole name, so
 * this leaves room for an ending such as ` - Slide 12 - Build 3.jpeg`.
 */
private const val MAX_EXPORT_NAME_BYTES = 200

private val UnsafeFileNameChars = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

/**
 * The file name, without an extension, that a save dialog suggests for something called [title].
 * Characters that file systems reject become `-`. Spaces and dots at both ends go, because a leading
 * dot hides the file. A very long title is cut. [fallback] is the name when nothing is left.
 */
fun exportFileName(title: String, fallback: String = "Presentation"): String =
    title.replace(UnsafeFileNameChars, "-").trimNameEnds().takeUtf8Bytes(MAX_EXPORT_NAME_BYTES).trimNameEnds().ifEmpty { fallback }

private fun String.trimNameEnds(): String = trim { it.isWhitespace() || it == '.' }

/** The longest start of this text that fits in [maxBytes] of UTF-8, without cutting a character in two. */
private fun String.takeUtf8Bytes(maxBytes: Int): String {
    var bytes = 0
    var end = 0
    while (end < length) {
        val codePoint = codePointAt(end)
        bytes += when {
            codePoint < 0x80 -> 1
            codePoint < 0x800 -> 2
            codePoint < 0x10000 -> 3
            else -> 4
        }
        if (bytes > maxBytes) break
        end += Character.charCount(codePoint)
    }
    return substring(0, end)
}
