package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.imageSources
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.util.Locale
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.svg.SVGDOM

internal const val UNREADABLE_IMAGE = "UNREADABLE_IMAGE"

/** The renderer goes by the name of the file. */
internal fun isSvg(src: String): Boolean = src.trim().endsWith(".svg", ignoreCase = true)

/** Whether the renderer can decode [bytes]: it reads `.svg` files as SVG and detects every other format. */
internal fun isReadableImage(src: String, bytes: ByteArray): Boolean = runCatching {
    if (isSvg(src)) {
        Data.makeFromBytes(bytes).use { data -> SVGDOM(data).close() }
    } else {
        Image.makeFromEncoded(bytes).close()
    }
}.isSuccess

/**
 * Reports the images of [slide] whose file is there but is not an image that the deck can show, such as a
 * HEIC photo with a `.jpg` name. `MISSING_ASSET` does not see them, because it only looks for the file.
 * Also reports SVG files that the slide shows without their text or images.
 */
internal fun collectImageFileIssues(
    slide: SlideSpec,
    slideIndex: Int,
    out: MutableMap<String, DocumentLintIssue>,
    probe: (String) -> DocumentClipLint.ClipSource,
) {
    fun report(nodeId: String?, src: String, code: String, severity: LintSeverity, title: String, detail: String) {
        val issue = DocumentLintIssue(
            id = "${code.lowercase(Locale.US).replace('_', '-')}:${slide.id}:${nodeId ?: "background"}:$src",
            code = code,
            severity = severity,
            source = DocumentLintSource.StaticValidation,
            slideIndex = slideIndex,
            slideId = slide.id,
            nodeId = nodeId,
            title = title,
            detail = detail,
        )
        out.putIfAbsent(issue.id, issue)
    }

    fun check(nodeId: String?, src: String) {
        when (val source = probe(src)) {
            DocumentClipLint.ClipSource.Unreadable -> report(
                nodeId,
                src,
                UNREADABLE_IMAGE,
                LintSeverity.Error,
                title = "Image can\u2019t be read",
                detail = "The file '$src' is not an image that the deck can show. Save it again as PNG, JPEG, WebP, GIF or SVG.",
            )
            is DocumentClipLint.ClipSource.StillWithout -> report(
                nodeId,
                src,
                SVG_PARTS_NOT_SHOWN,
                LintSeverity.Warning,
                title = "Parts of the SVG file don\u2019t show",
                detail = source.parts.detail(src),
            )
            else -> Unit
        }
    }
    (slide.background as? Fill.Image)?.let { check(nodeId = null, src = it.image.src) }
    for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) {
        node.imageSources().forEach { check(node.id, it) }
    }
}
