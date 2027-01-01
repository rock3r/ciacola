package dev.sebastiano.ciacola.ui

import javax.swing.UIManager
import org.jetbrains.jewel.foundation.JewelFlags

/**
 * Does, off the UI thread, the one-time work that the first native popup otherwise does inside the
 * frame that opens it.
 *
 * With [JewelFlags.useCustomPopupRenderer] on, Jewel shows every popup in its own native window.
 * The first time, its renderer asks the JetBrains Runtime API whether the runtime supports rounded
 * popup corners. That first call starts the API, which loads and generates about 170 classes. In
 * a real Studio window it took about 25 ms of the frame that opened the first Insights popup.
 *
 * Call it once Studio has settled, on a background dispatcher. It is safe to call more than once.
 */
fun prewarmNativePopups() {
    if (!JewelFlags.useCustomPopupRenderer) return
    nativePopupsSupported
}

/**
 * Whether Jewel's popup renderer can show popups in windows of their own on this system: the same rule
 * as the renderer's. It needs a runtime that can round the corners of a window, or see-through Swing
 * windows. Without them it draws each popup inside the window that opens it.
 */
internal val nativePopupsSupported: Boolean by lazy {
    runCatching { startJbrApi() }.getOrDefault(false) ||
        System.getProperty("compose.interop.blending", "false").toBoolean() ||
        UIManager.getColor("Panel.background")?.alpha == 0
}

/**
 * Makes the same two calls as Jewel's popup renderer (`JBR.isAvailable()` and
 * `JBR.isRoundedCornersManagerSupported()`), so the API is started and its proxy exists. The API
 * jar comes with Jewel at run time only, so the calls go through reflection. Returns whether the
 * runtime supports rounded popup corners.
 */
internal fun startJbrApi(): Boolean {
    val jbr = Class.forName(JBR_API_CLASS, true, JewelFlags::class.java.classLoader)
    val available = jbr.getMethod("isAvailable").invoke(null) as Boolean
    return available && jbr.getMethod("isRoundedCornersManagerSupported").invoke(null) as Boolean
}

internal const val JBR_API_CLASS = "com.jetbrains.JBR"
