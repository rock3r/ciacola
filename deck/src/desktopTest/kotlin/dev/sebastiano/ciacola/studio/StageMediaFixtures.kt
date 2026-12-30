package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.StudioClipboard
import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/** A clipboard for tests, so that none of them touches the one of the operating system. */
internal class FakeClipboard(var held: Transferable? = null) : StudioClipboard {
    /** Whether another app holds the clipboard, so that it takes nothing. */
    var isBusy = false

    override fun flavors(): List<DataFlavor> = held?.transferDataFlavors?.toList().orEmpty()

    override fun contents(): Transferable? = held

    override fun write(transferable: Transferable): Boolean {
        if (!isBusy) held = transferable
        return !isBusy
    }
}

/** What another app puts on the clipboard or drags: [data] by its kind. */
internal class FakeTransferable(private val data: Map<DataFlavor, Any>) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = data.keys.toTypedArray()

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in data

    override fun getTransferData(flavor: DataFlavor): Any = data[flavor] ?: throw UnsupportedFlavorException(flavor)
}

internal fun filesOf(vararg files: Path): Transferable =
    FakeTransferable(mapOf(DataFlavor.javaFileListFlavor to files.map { it.toFile() }))

internal fun pictureOf(image: Image): Transferable = FakeTransferable(mapOf(DataFlavor.imageFlavor to image))

/** A square picture in one colour. The top byte of [argb] is how solid it is. */
internal fun picture(argb: Int, size: Int = 4): BufferedImage = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB).also { image ->
    for (x in 0 until size) for (y in 0 until size) image.setRGB(x, y, argb)
}

/** Writes a square PNG. A different [size] gives a different file. */
internal fun writePng(file: Path, size: Int = 8): Path {
    Files.createDirectories(file.parent)
    ImageIO.write(picture(0xFF336699.toInt(), size), "png", file.toFile())
    return file
}
