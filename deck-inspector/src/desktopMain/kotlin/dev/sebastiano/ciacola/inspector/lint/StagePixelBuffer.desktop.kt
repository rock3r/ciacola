package dev.sebastiano.ciacola.inspector.lint

import org.jetbrains.skia.Bitmap

/** A rendered picture of the stage that the contrast check reads pixels from. */
internal interface StagePixelBuffer {
    val width: Int
    val height: Int
    fun getArgb(x: Int, y: Int): Int
}

internal class SkiaBitmapPixelBuffer(
    private val bitmap: Bitmap,
) : StagePixelBuffer {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height
    override fun getArgb(x: Int, y: Int): Int = bitmap.getColor(x, y)
}
