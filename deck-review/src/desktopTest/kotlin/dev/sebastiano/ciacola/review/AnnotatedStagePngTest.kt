package dev.sebastiano.ciacola.review

import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AnnotatedStagePngTest {
    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    @Test
    fun noStagePictureGivesNoPng() {
        val png = encodeAnnotatedStagePng(
            stageBitmap = null,
            stageWidth = 1920f,
            stageHeight = 1080f,
            stageX = 100f,
            stageY = 100f,
            highlightRect = StageRectDto(left = 50f, top = 50f, right = 300f, bottom = 200f),
        )
        assertNull(png, "Without the stage picture the PNG would show only the marks on a blank slide")
    }

    @Test
    fun aStagePictureGivesAnAnnotatedPng() {
        val png = encodeAnnotatedStagePng(
            stageBitmap = Bitmap().apply { allocN32Pixels(320, 180) }.asComposeImageBitmap(),
            stageWidth = 1920f,
            stageHeight = 1080f,
            stageX = 100f,
            stageY = 100f,
            highlightRect = StageRectDto(left = 50f, top = 50f, right = 300f, bottom = 200f),
        )
        assertNotNull(png)
        assertContentEquals(pngSignature, png.copyOf(pngSignature.size))
    }
}
