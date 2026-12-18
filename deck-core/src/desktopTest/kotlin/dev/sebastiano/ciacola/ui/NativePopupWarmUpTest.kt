package dev.sebastiano.ciacola.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.JewelFlags

/**
 * [prewarmNativePopups] reaches the runtime API through reflection. If a Jewel or runtime API
 * update renames the class or its methods, the warm-up would silently do nothing and the first
 * popup would start the API inside its frame again. These tests fail first.
 */
class NativePopupWarmUpTest {

    @Test
    fun theWarmUpMakesTheSameCallsAsJewelsPopupRenderer() {
        // Throws if the class or one of the two methods is missing from the run-time class path.
        val supported = startJbrApi()
        val jbr = Class.forName(JBR_API_CLASS)
        val expected = jbr.getMethod("isAvailable").invoke(null) as Boolean &&
            jbr.getMethod("isRoundedCornersManagerSupported").invoke(null) as Boolean
        assertEquals(expected, supported)
    }

    @Test
    fun theWarmUpIsSafeWithAndWithoutNativePopups() {
        val previous = JewelFlags.useCustomPopupRenderer
        try {
            JewelFlags.useCustomPopupRenderer = false
            prewarmNativePopups()
            JewelFlags.useCustomPopupRenderer = true
            prewarmNativePopups()
            prewarmNativePopups()
        } finally {
            JewelFlags.useCustomPopupRenderer = previous
        }
    }
}
