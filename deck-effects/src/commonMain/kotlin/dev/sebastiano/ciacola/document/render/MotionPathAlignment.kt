package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.PathAlignment

private const val MAX_CACHED_PATHS = 64

/**
 * Parsed motion paths by path data; parsing and flattening happen once per path. Guarded by itself: the
 * stage reads it on the UI thread while the motion audit reads it on another one.
 */
private val motionPathCache = object : LinkedHashMap<String, MotionPath?>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MotionPath?>?): Boolean = size > MAX_CACHED_PATHS
}

internal fun cachedMotionPath(data: String): MotionPath? = synchronized(motionPathCache) {
    if (motionPathCache.containsKey(data)) motionPathCache[data] else MotionPath.parse(data).also { motionPathCache[data] = it }
}

/**
 * Rotation of a `change` build with `alignToPath` at eased progress [t], or `null` when the build
 * does not align (no path, reduced motion, or alignment off). Pure in [t], so scrubbing and export
 * repeat the same frames.
 */
internal fun alignedPathRotation(change: Build.Change, t: Float, fromDeg: Double, toDeg: Double, hasMotionPath: Boolean): Double? {
    if (!change.alignToPath || !hasMotionPath) return null
    val path = cachedMotionPath(change.path ?: return null) ?: return null
    return PathAlignment.rotationDeg(path, t, fromDeg, toDeg, change.alignOffset)
}
