package dev.sebastiano.ciacola.animation

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/**
 * Decodes a still image, or the first frame of an animation, to sRGB pixels. Throws when [bytes] are not an image.
 *
 * Compose's own `Image.toComposeImageBitmap()` copies the pixels to a bitmap without a color space, and Skia
 * then converts nothing: a screenshot or a photo with a wider color profile, such as Display P3, looks pale.
 */
internal fun decodeStillImage(bytes: ByteArray): ImageBitmap = Image.makeFromEncoded(bytes).use { image ->
    val bitmap = Bitmap()
    bitmap.allocPixels(ImageInfo.makeN32(image.width, image.height, ColorAlphaType.PREMUL, ColorSpace.sRGB))
    Canvas(bitmap).use { it.drawImage(image, 0f, 0f) }
    bitmap.setImmutable()
    bitmap.asComposeImageBitmap()
}
