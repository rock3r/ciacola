package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.imageSources
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.svg.SVGDOM

internal const val UNREADABLE_IMAGE = "UNREADABLE_IMAGE"

/** Whether the renderer can decode [bytes]: it reads `.svg` files as SVG and detects every other format. */
internal fun isReadableImage(src: String, bytes: ByteArray): Boolean = runCatching {
    if (src.trim().endsWith(".svg", ignoreCase = true)) {
        Data.makeFromBytes(bytes).use { data -> SVGDOM(data).close() }
    } else {
        Image.makeFromEncoded(bytes).close()
    }
}.isSuccess

/**
 * Reports the images of [slide] whose file is there but is not an image that the deck can show, such as a
 * HEIC photo with a `.jpg` name. `MISSING_ASSET` does not see them, because it only looks for the file.
 */
internal fun collectUnreadableImages(
    slide: SlideSpec,
    slideIndex: Int,
    out: MutableMap<String, DocumentLintIssue>,
    probe: (String) -> DocumentClipLint.ClipSource,
) {
    fun check(nodeId: String?, src: String) {
        if (probe(src) != DocumentClipLint.ClipSource.Unreadable) return
        val issue = DocumentLintIssue(
            id = "unreadable-image:${slide.id}:${nodeId ?: "background"}:$src",
            code = UNREADABLE_IMAGE,
            severity = LintSeverity.Error,
            source = DocumentLintSource.StaticValidation,
            slideIndex = slideIndex,
            slideId = slide.id,
            nodeId = nodeId,
            title = "Image can\u2019t be read",
            detail = "The file '$src' is not an image that the deck can show. Save it again as PNG, JPEG, WebP, GIF or SVG.",
        )
        out.putIfAbsent(issue.id, issue)
    }
    (slide.background as? Fill.Image)?.let { check(nodeId = null, src = it.image.src) }
    for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) {
        node.imageSources().forEach { check(node.id, it) }
    }
}
