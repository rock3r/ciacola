package dev.sebastiano.ciacola.text.v2

import org.jetbrains.skia.DirectContext
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.graphicapi.DirectXOffscreenContext
import org.jetbrains.skiko.graphicapi.MetalOffscreenContext
import org.jetbrains.skiko.graphicapi.OpenGLOffscreenContext

// Offscreen GPU backends shared by the frame-time benchmarks.

/**
 * Offscreen GPU backend Skiko offers on the current OS. Each run gets a fresh context, and
 * [withDirectContext] keeps it current on the calling thread for the whole [block].
 */
@OptIn(ExperimentalSkikoApi::class)
internal enum class GpuBackend(val label: String) {
    Metal("Metal") {
        override fun <T> withDirectContext(block: (DirectContext) -> T): T =
            MetalOffscreenContext().use { ctx -> block(ctx.directContext) }
    },
    DirectX("Direct3D") {
        override fun <T> withDirectContext(block: (DirectContext) -> T): T =
            DirectXOffscreenContext().use { ctx -> block(ctx.directContext) }
    },
    OpenGL("OpenGL") {
        // The GL context is only current (and its DirectContext only exists) inside withTexture.
        override fun <T> withDirectContext(block: (DirectContext) -> T): T =
            OpenGLOffscreenContext().use { ctx -> ctx.withTexture(1, 1) { block(ctx.directContext) } }
    },
    ;

    abstract fun <T> withDirectContext(block: (DirectContext) -> T): T

    companion object {
        fun forHost(osName: String): GpuBackend {
            val os = osName.lowercase()
            return when {
                os.contains("mac") -> Metal
                os.contains("windows") -> DirectX
                else -> OpenGL
            }
        }
    }
}

/** Hardware GPU [description] when usable, otherwise null with the [skipReason] for the report. */
internal data class GpuProbe(val description: String?, val skipReason: String?)

internal fun probeHardwareGpu(backend: GpuBackend): GpuProbe = try {
    val description = backend.withDirectContext {
        if (backend == GpuBackend.OpenGL) currentGlRenderer() ?: backend.label else backend.label
    }
    if (SOFTWARE_GL_RENDERERS.any { description.contains(it, ignoreCase = true) }) {
        // Mesa's software rasterizers are CPU rendering behind a GL API: not a GPU measurement.
        GpuProbe(null, "software renderer ($description)")
    } else {
        GpuProbe(description, null)
    }
} catch (t: Throwable) {
    GpuProbe(null, "${backend.label} offscreen context unavailable: ${t.javaClass.simpleName}: ${t.message}")
}

/**
 * Reads `GL_VENDOR` / `GL_RENDERER` from the current GL context through Skiko's OpenGLApi, which
 * is Kotlin-internal, so it is reached reflectively. Returns null if that API is not available.
 */
private fun currentGlRenderer(): String? = try {
    val api = Class.forName("org.jetbrains.skiko.OpenGLApi")
    val companion = api.getField("Companion").get(null)
    val gl = companion.javaClass.getMethod("getInstance").apply { isAccessible = true }.invoke(companion)
    val glGetString = api.getMethod("glGetString", Int::class.javaPrimitiveType)
    val vendor = glGetString.invoke(gl, api.getMethod("getGL_VENDOR").invoke(gl))
    val renderer = glGetString.invoke(gl, api.getMethod("getGL_RENDERER").invoke(gl))
    "OpenGL: $vendor $renderer"
} catch (_: ReflectiveOperationException) {
    null
}

/** Mesa / ANGLE software GL renderers: CPU rasterization behind a GL API, not a GPU measurement. */
private val SOFTWARE_GL_RENDERERS = listOf("llvmpipe", "softpipe", "swrast", "SwiftShader", "Software Rasterizer")
