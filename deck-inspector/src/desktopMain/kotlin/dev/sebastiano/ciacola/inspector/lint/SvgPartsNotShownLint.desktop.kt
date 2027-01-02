package dev.sebastiano.ciacola.inspector.lint

import java.io.ByteArrayInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants

internal const val SVG_PARTS_NOT_SHOWN = "SVG_PARTS_NOT_SHOWN"

/**
 * What an SVG file has that the deck leaves out. Skiko gives Skia's SVG reader no fonts and no way to load
 * images, so the reader draws neither. The rest of the file is drawn.
 */
internal data class SvgPartsNotShown(val text: Boolean, val images: Boolean) {
    /** What the finding says about the file [src]. */
    fun detail(src: String): String {
        val parts = listOfNotNull("text".takeIf { text }, "images".takeIf { images }).joinToString(" and ")
        val fix = if (images) "Save the picture as PNG" else "Convert the text to paths in the app that made the file, or save the picture as PNG"
        return "The file '$src' has $parts inside, and slides cannot show $parts in an SVG file. $fix."
    }
}

/** The parts of the SVG file in [bytes] that the deck leaves out, or `null` when it shows everything. */
internal fun svgPartsNotShown(bytes: ByteArray): SvgPartsNotShown? {
    var hasText = false
    var hasImages = false
    runCatching {
        val factory = XMLInputFactory.newFactory()
        // A file from anywhere must not make Studio load other files.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false)
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        val reader = factory.createXMLStreamReader(ByteArrayInputStream(bytes))
        // How many of the elements around the current place hold text that is drawn.
        var textDepth = 0
        while (reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                    "image" -> hasImages = true
                    in TEXT_ELEMENTS -> textDepth++
                }
                XMLStreamConstants.END_ELEMENT -> if (reader.localName in TEXT_ELEMENTS) textDepth--
                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> if (textDepth > 0 && !reader.isWhiteSpace) hasText = true
            }
        }
    }
    return if (hasText || hasImages) SvgPartsNotShown(hasText, hasImages) else null
}

/** `foreignObject` holds HTML: some diagram apps write their labels in it. */
private val TEXT_ELEMENTS = setOf("text", "foreignObject")
