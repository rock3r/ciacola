package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.ParticleLook
import dev.sebastiano.ciacola.document.ParticleLookKinds
import dev.sebastiano.ciacola.sim.SimRandom
import dev.sebastiano.ciacola.sim.SimState
import dev.sebastiano.ciacola.text.v2.VariableAxisTextLayout
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Color as SkColor
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Path
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import org.jetbrains.skia.TextLine
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.VertexMode

/**
 * Sprite atlas and vertex buffers for one particles node. Every particle is a textured quad
 * (two triangles) in a single `drawVertices` call: the sprite (a dot, square, glyph or shape) is
 * drawn white into the atlas once, and per-vertex colours tint it.
 */
internal actual class ParticleDrawCache actual constructor() {
    private var atlasKey: Any? = null
    var atlas: Image? = null
        private set
    var shader: Shader? = null
        private set
    var cells: Int = 1
        private set

    var positions: FloatArray = FloatArray(0)
    var texCoords: FloatArray = FloatArray(0)
    var colors: IntArray = IntArray(0)
    val paint: Paint = Paint().apply { isAntiAlias = true }

    /** Makes sure the vertex buffers hold [particles] quads, growing in steps to limit reallocation. */
    fun ensureCapacity(particles: Int) {
        val needed = ((particles + BUFFER_STEP - 1) / BUFFER_STEP).coerceAtLeast(1) * BUFFER_STEP
        if (colors.size == needed * VERTS_PER_PARTICLE) return
        positions = FloatArray(needed * VERTS_PER_PARTICLE * 2)
        texCoords = FloatArray(needed * VERTS_PER_PARTICLE * 2)
        colors = IntArray(needed * VERTS_PER_PARTICLE)
    }

    fun ensureAtlas(key: Any, build: () -> Pair<Image, Int>) {
        if (key == atlasKey && atlas != null) return
        disposeAtlas()
        val (image, cellCount) = SharedParticleAtlases.getOrBuild(key, build)
        atlas = image
        cells = cellCount
        shader = image.makeShader(
            FilterTileMode.CLAMP,
            FilterTileMode.CLAMP,
            FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
            null,
        )
        atlasKey = key
    }

    private fun disposeAtlas() {
        shader?.close()
        // The atlas image is shared (see SharedParticleAtlases), so it is never closed here.
        shader = null
        atlas = null
        atlasKey = null
    }

    actual fun dispose() {
        disposeAtlas()
        paint.close()
    }

    companion object {
        const val VERTS_PER_PARTICLE = 6
        const val BUFFER_STEP = 512

        /** Sprite cell size in atlas pixels. */
        const val CELL = 64

        /** Radius of the drawn dot inside its cell, leaving room for anti-aliasing. */
        const val DOT_RADIUS = 30f
    }
}

/**
 * Sprite atlases shared by every particles node in the process. Building a glyph atlas shapes each
 * glyph with font fallback, which costs tens of milliseconds per glyph. Without sharing, every new
 * particles node pays that again in its first frame: for example each zoom thumbnail of a particles
 * slide, all inside the frame that shows the hub slide. An atlas depends only on its key, so a
 * shared copy draws the same pixels.
 *
 * Images here are never closed: a node that still uses an evicted atlas keeps it alive through its
 * shader, and the garbage collector frees it after that. Atlases are small (one 64-pixel cell per
 * sprite), so a few dozen of them cost little memory.
 */
internal object SharedParticleAtlases {
    private const val MAX_ENTRIES = 32
    private val lru = object : LinkedHashMap<Any, Pair<Image, Int>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Pair<Image, Int>>?): Boolean =
            size > MAX_ENTRIES
    }

    /**
     * Returns the atlas for [key], building it with [build] when there is none. The build runs
     * outside the lock, so a slow background build (see [prewarmParticleAtlas]) never makes a frame
     * wait for an atlas with another key. Two threads that build the same key at once both build
     * it, and the first one to finish wins.
     */
    fun getOrBuild(key: Any, build: () -> Pair<Image, Int>): Pair<Image, Int> {
        synchronized(this) { lru[key] }?.let { return it }
        val built = build()
        return synchronized(this) { lru.getOrPut(key) { built } }
    }
}

/** The [SharedParticleAtlases] key of [look]. The resolver handle decides the glyph typeface. */
internal fun particleAtlasKey(look: ParticleLook, fontResolverHandle: Any?): Any =
    listOf(look.kind, look.glyphs, look.path, look.font, fontResolverHandle)

internal actual fun prewarmParticleAtlas(look: ParticleLook, fontResolverHandle: Any?) {
    SharedParticleAtlases.getOrBuild(particleAtlasKey(look, fontResolverHandle)) { buildAtlas(look, fontResolverHandle) }
}

internal actual fun DrawScope.drawParticleBatch(
    state: SimState,
    look: ResolvedParticleLook,
    scale: Float,
    cache: ParticleDrawCache,
    fontResolverHandle: Any?,
) {
    val p = state.particles
    val n = p.count
    if (n == 0) return
    val spec = look.look
    cache.ensureAtlas(particleAtlasKey(spec, fontResolverHandle)) { buildAtlas(spec, fontResolverHandle) }
    val shader = cache.shader ?: return
    cache.ensureCapacity(n)
    val pos = cache.positions
    val tex = cache.texCoords
    val col = cache.colors
    val cell = ParticleDrawCache.CELL.toFloat()
    // A quad is slightly larger than the particle so the dot's drawn radius equals size / 2.
    val quadPerSize = if (spec.kind == ParticleLookKinds.DOT) cell / (2f * ParticleDrawCache.DOT_RADIUS) else 1f
    val cells = cache.cells
    val degToRad = (PI / 180.0).toFloat()
    for (i in 0 until n) {
        val progress = p.lifeProgress(i)
        val li = ResolvedParticleLook.lutIndex(progress)
        val scaleMul = look.scaleLut?.get(li) ?: 1f
        val opacity = (look.opacityLut?.get(li) ?: 1f).coerceIn(0f, 1f)
        var rotDeg = p.rotation[i] + (look.rotationLut?.get(li) ?: 0f)
        if (spec.alignToVelocity) rotDeg += (atan2(p.vy[i], p.vx[i]) / degToRad)
        val half = p.size[i] * scaleMul * quadPerSize * 0.5f * scale
        val r = rotDeg * degToRad
        val c = cos(r) * half
        val s = sin(r) * half
        val cx = p.x[i] * scale
        val cy = p.y[i] * scale
        // Corners: (-1,-1) (1,-1) (1,1) (-1,1), rotated.
        val x0 = cx - c + s
        val y0 = cy - s - c
        val x1 = cx + c + s
        val y1 = cy + s - c
        val x2 = cx + c - s
        val y2 = cy + s + c
        val x3 = cx - c - s
        val y3 = cy - s + c
        val v = i * 12
        pos[v] = x0; pos[v + 1] = y0
        pos[v + 2] = x1; pos[v + 3] = y1
        pos[v + 4] = x2; pos[v + 5] = y2
        pos[v + 6] = x0; pos[v + 7] = y0
        pos[v + 8] = x2; pos[v + 9] = y2
        pos[v + 10] = x3; pos[v + 11] = y3
        val cellIndex = if (cells <= 1) 0 else {
            (SimRandom.unit(0, p.emitter[i], p.serial[i], SimRandom.STREAM_GLYPH) * cells).toInt()
                .coerceIn(0, cells - 1)
        }
        val u0 = cellIndex * cell
        val u1 = u0 + cell
        tex[v] = u0; tex[v + 1] = 0f
        tex[v + 2] = u1; tex[v + 3] = 0f
        tex[v + 4] = u1; tex[v + 5] = cell
        tex[v + 6] = u0; tex[v + 7] = 0f
        tex[v + 8] = u1; tex[v + 9] = cell
        tex[v + 10] = u0; tex[v + 11] = cell
        val base = look.colorLut?.get(li) ?: p.color[i]
        val alpha = ((base ushr 24) * opacity + 0.5f).toInt().coerceIn(0, 255)
        val argb = (alpha shl 24) or (base and 0xFFFFFF)
        val cv = i * 6
        col[cv] = argb; col[cv + 1] = argb; col[cv + 2] = argb
        col[cv + 3] = argb; col[cv + 4] = argb; col[cv + 5] = argb
    }
    // Collapse the unused tail of the buffers to zero-area, transparent triangles.
    val used = n * 12
    if (used < pos.size) {
        pos.fill(0f, used)
        col.fill(0, n * 6)
    }
    val paint = cache.paint
    paint.shader = shader
    paint.blendMode = if (look.additive) BlendMode.PLUS else BlendMode.SRC_OVER
    drawIntoCanvas { canvas ->
        canvas.nativeCanvas.drawVertices(VertexMode.TRIANGLES, pos, col, tex, null, BlendMode.MODULATE, paint)
    }
}

/** Renders the look's sprites white into an atlas row of [ParticleDrawCache.CELL] cells. */
private fun buildAtlas(spec: ParticleLook, fontResolverHandle: Any?): Pair<Image, Int> {
    val cell = ParticleDrawCache.CELL
    val glyphs = if (spec.kind == ParticleLookKinds.GLYPH) {
        spec.glyphs.orEmpty().codePoints().toArray().map { String(Character.toChars(it)) }.ifEmpty { listOf("•") }
    } else {
        emptyList()
    }
    val cells = glyphs.size.coerceAtLeast(1)
    val surface = Surface.makeRasterN32Premul(cell * cells, cell)
    val canvas = surface.canvas
    canvas.clear(SkColor.TRANSPARENT)
    Paint().use { paint ->
        paint.isAntiAlias = true
        paint.color = SkColor.WHITE
        paint.mode = PaintMode.FILL
        when (spec.kind) {
            ParticleLookKinds.SQUARE -> canvas.drawRect(Rect.makeXYWH(0f, 0f, cell.toFloat(), cell.toFloat()), paint)
            ParticleLookKinds.SHAPE -> {
                val path = spec.path?.let { runCatching { Path.makeFromSVGString(it) }.getOrNull() }
                if (path != null) {
                    val b = path.bounds
                    val extent = maxOf(b.width, b.height).takeIf { it > 0f } ?: 1f
                    val k = (cell - 4f) / extent
                    canvas.save()
                    canvas.translate(cell / 2f, cell / 2f)
                    canvas.scale(k, k)
                    canvas.translate(-(b.left + b.right) / 2f, -(b.top + b.bottom) / 2f)
                    canvas.drawPath(path, paint)
                    canvas.restore()
                    path.close()
                } else {
                    canvas.drawCircle(cell / 2f, cell / 2f, ParticleDrawCache.DOT_RADIUS, paint)
                }
            }
            ParticleLookKinds.GLYPH -> {
                val typeface = glyphTypeface(spec.font, fontResolverHandle)
                Font(typeface, cell * 0.8f).use { font ->
                    for ((i, glyph) in glyphs.withIndex()) {
                        TextLine.make(glyph, font).use { line ->
                            val x = i * cell + (cell - line.width) / 2f
                            val y = cell / 2f - (line.ascent + line.descent) / 2f
                            canvas.drawTextLine(line, x, y, paint)
                        }
                    }
                }
            }
            else -> canvas.drawCircle(cell / 2f, cell / 2f, ParticleDrawCache.DOT_RADIUS, paint)
        }
    }
    val image = surface.makeImageSnapshot()
    surface.close()
    return image to cells
}

private fun glyphTypeface(family: String?, fontResolverHandle: Any?): Typeface {
    if (family != null) {
        (fontResolverHandle as? DeckFontResolver)?.let { resolver ->
            VariableAxisTextLayout.restTypeface(resolver, family)?.let { return it }
        }
        FontMgr.default.matchFamilyStyle(family, FontStyle.NORMAL)?.let { return it }
    }
    return FontMgr.default.matchFamilyStyle("sans-serif", FontStyle.NORMAL) ?: Typeface.makeEmpty()
}
