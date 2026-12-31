package dev.sebastiano.ciacola

import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * The app icon of Studio's windows, for their title bars and the taskbar. Without it, Windows and Linux show the icon
 * of the Java runtime. macOS takes the icon from the app itself.
 */
internal object WindowIcons {
    /** The system takes the size that fits best. The files are also the icons of the Linux package. */
    private val sizes = listOf(16, 32, 48, 64, 128, 256)

    val images: List<BufferedImage> by lazy {
        sizes.map { size ->
            val file = "/hicolor/${size}x$size/apps/ciacola.png"
            checkNotNull(WindowIcons::class.java.getResource(file)) { "$file is not in the app" }.let(ImageIO::read)
        }
    }

    /** Gives the icon to every window that opens from now on. A dialog takes the icon of its owner. */
    fun install(osName: String = System.getProperty("os.name").orEmpty()) {
        if (osName.startsWith("Mac")) return
        Toolkit.getDefaultToolkit().addAWTEventListener({ event ->
            val window = event.source as? Window
            if (event.id == WindowEvent.WINDOW_OPENED && window != null && window.owner == null) window.setIconImages(images)
        }, AWTEvent.WINDOW_EVENT_MASK)
    }
}
