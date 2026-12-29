package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Color
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.graphicapi.MetalOffscreenContext

/** The deck check code for a shader that compiles as SkSL but draws nothing on the GPU. */
internal const val SKSL_GPU_DRAW_FAILED: String = "SKSL_GPU_DRAW_FAILED"

/** The document checks that need no render: codec validation, fonts, specimen shader draws and unknown names. */
internal fun DocumentDeckLintEngine.staticDeckIssues(
    document: DeckDocument,
    assetExists: ((String) -> Boolean)?,
    deckDir: Path?,
    assetsDir: Path?,
    onlySlideId: String? = null,
): List<DocumentIssue> =
    DeckDocumentCodec.validate(document, specimens, effects, assetExists) + deckFontIssues(document, deckDir, assetsDir) +
        shaderDrawIssues(document, specimens, shaderDrawProbe, onlySlideId) + unknownNameIssues(document, effects)

/** Tells whether an SkSL shader that compiles as SkSL draws on the GPU backend that Studio uses. */
fun interface SkslDrawProbe {
    /**
     * True when the GPU drops every draw of [sksl], false when the shader draws, and null when the
     * probe cannot tell (no GPU backend to test, the shader does not compile as SkSL, or a GPU error).
     */
    fun dropsDraw(sksl: String): Boolean?

    companion object {
        /** A probe that never knows. The deck check then adds no GPU findings. */
        val None: SkslDrawProbe = SkslDrawProbe { null }
    }
}

/**
 * An error for each SkSL shader that a specimen declares (see `SpecimenBuilder.sksl`) when [probe]
 * finds that the GPU drops its draw. The message names the specimen, never the shader source.
 *
 * A specimen whose shaders declare a Metal reserved word already has a warning for that cause
 * (`SKSL_METAL_RESERVED_NAME`), so it gets no second finding here. With [onlySlideId], only that
 * slide is checked, so a single-slide check probes only the shaders it shows.
 */
internal fun shaderDrawIssues(
    document: DeckDocument,
    specimens: DeckSpecimenRegistry,
    probe: SkslDrawProbe,
    onlySlideId: String? = null,
): List<DocumentIssue> {
    if (probe === SkslDrawProbe.None) return emptyList()
    val issues = ArrayList<DocumentIssue>()
    fun visit(slideId: String, nodes: List<NodeSpec>) {
        for (node in nodes) {
            val decl = node.specimen?.let { specimens.find(it.ref) }
            if (decl != null && decl.metalReservedNames.isEmpty()) {
                decl.skslSources.forEachIndexed { index, sksl ->
                    if (probe.dropsDraw(sksl) == true) {
                        val which = if (decl.skslSources.size == 1) "The shader" else "Shader ${index + 1}"
                        issues += DocumentIssue(
                            severity = IssueSeverity.LintError,
                            code = SKSL_GPU_DRAW_FAILED,
                            address = "$slideId/${node.id}",
                            message = "$which of '${decl.label}' draws nothing on ${MetalSkslDrawProbe.API_LABEL}. " +
                                "It compiles as SkSL, but the GPU compile of it failed. " +
                                "Look for a name or a construct that Metal does not accept.",
                        )
                    }
                }
            }
            visit(slideId, node.children)
        }
    }
    for (slide in document.slides) {
        if (onlySlideId == null || slide.id == onlySlideId) visit(slide.id, slide.nodes)
    }
    return issues
}

/**
 * Draws a shader on an offscreen Metal surface and reads the pixels back, to find a shader that
 * Skia's Metal backend cannot compile.
 *
 * Why pixels: when the Metal compile of a shader fails at draw time, Skia (through Skiko) reports
 * nothing to the app. `DirectContext.flushAndSubmit` returns no result, and Skiko lets the app set
 * no shader error handler (`DirectContext.makeMetal` takes only a device and a queue). Skia prints
 * its error, with the shader source, to the process's standard error, and drops the draw. So the
 * probe clears the surface to a known color, draws the shader over it with [BlendMode.SRC], and
 * checks whether any pixel changed. A shader can by chance output that color, so when nothing
 * changed the probe draws again over a second color. A shader that draws gives the same output
 * both times, so it cannot match both colors: when both stay, the draw was dropped.
 *
 * Uniforms keep Skia's default of zero, except `iResolution`, and every child shader samples one
 * solid color. Results are kept for each distinct source, so a shader is drawn once per app run.
 * The probe runs only on macOS. It uses its own Metal context for each draw, under a lock, so it
 * can run on any thread and shares no GPU state with the app's windows.
 */
object MetalSkslDrawProbe : SkslDrawProbe {

    const val API_LABEL: String = "Metal"

    /** Small: the compile is the cost, not the pixel count. */
    private const val SIZE = 8

    /** Two opaque colors that a premultiplied 8-bit surface stores exactly. */
    const val FIRST_BACKGROUND: Int = 0xFF13579B.toInt()
    const val SECOND_BACKGROUND: Int = 0xFF9B5713.toInt()

    /** Past this many distinct sources the memory starts again, so it never grows without limit. */
    private const val MAX_REMEMBERED = 256

    private val CHILD_SHADER = Regex("""\buniform\s+shader\s+([A-Za-z_]\w*)\s*;""")

    private val isMac = System.getProperty("os.name").orEmpty().lowercase().contains("mac")
    private val verdicts = ConcurrentHashMap<String, Boolean>()
    private val lock = Any()

    @Volatile
    private var loggedUnavailable = false

    override fun dropsDraw(sksl: String): Boolean? {
        if (!isMac) return null
        val key = sourceKey(sksl)
        verdicts[key]?.let { return it }
        val effect = compileOrGetSkslEffect(sksl).getOrNull() ?: return null
        val verdict = synchronized(lock) {
            verdicts[key] ?: runCatching { probe(effect, sksl) }
                .onFailure(::logUnavailableOnce)
                .getOrNull()
        } ?: return null
        if (verdicts.size >= MAX_REMEMBERED) verdicts.clear()
        verdicts[key] = verdict
        return verdict
    }

    fun clearForTesting() = verdicts.clear()

    @OptIn(ExperimentalSkikoApi::class)
    private fun probe(effect: RuntimeEffect, sksl: String): Boolean? {
        val metal = MetalOffscreenContext()
        try {
            val info = ImageInfo.makeN32Premul(SIZE, SIZE)
            val surface = Surface.makeRenderTarget(metal.directContext, false, info) ?: return null
            val builder = RuntimeShaderBuilder(effect)
            val children = CHILD_SHADER.findAll(sksl).map { it.groupValues[1] }.distinct().toList()
            val childShader = Shader.makeColor(Color.WHITE)
            try {
                runCatching { builder.uniform("iResolution", SIZE.toFloat(), SIZE.toFloat()) }
                for (name in children) builder.child(name, childShader)
                val shader = builder.makeShader()
                try {
                    val firstKept = keepsBackground(surface, metal.directContext, shader, FIRST_BACKGROUND) ?: return null
                    if (!firstKept) return false
                    return keepsBackground(surface, metal.directContext, shader, SECOND_BACKGROUND)
                } finally {
                    shader.close()
                }
            } finally {
                childShader.close()
                builder.close()
                surface.close()
            }
        } finally {
            metal.close()
        }
    }

    /** True when drawing [shader] over [background] left every pixel at [background]; null when unread. */
    private fun keepsBackground(surface: Surface, context: DirectContext, shader: Shader, background: Int): Boolean? {
        surface.canvas.clear(background)
        Paint().use { paint ->
            paint.shader = shader
            paint.blendMode = BlendMode.SRC
            surface.canvas.drawRect(Rect.makeWH(SIZE.toFloat(), SIZE.toFloat()), paint)
        }
        context.flushAndSubmit(surface, syncCpu = true)
        Bitmap().use { bitmap ->
            if (!bitmap.allocPixels(ImageInfo.makeN32Premul(SIZE, SIZE))) return null
            if (!surface.readPixels(bitmap, 0, 0)) return null
            for (y in 0 until SIZE) for (x in 0 until SIZE) {
                if (bitmap.getColor(x, y) != background) return false
            }
            return true
        }
    }

    private fun logUnavailableOnce(failure: Throwable) {
        if (loggedUnavailable) return
        loggedUnavailable = true
        CiacolaLoggers.Effects.warn("The {} shader draw check is unavailable: {}", API_LABEL, failure::class.simpleName)
    }

    private fun sourceKey(sksl: String): String =
        MessageDigest.getInstance("SHA-256").digest(sksl.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
