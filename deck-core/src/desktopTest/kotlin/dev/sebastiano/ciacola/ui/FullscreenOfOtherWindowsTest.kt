package dev.sebastiano.ciacola.ui

import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.ComponentListener
import java.awt.event.WindowListener
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FullscreenOfOtherWindowsTest {

    private class FakeWindow : JPanel() {
        var opened = true
        var shown = true
        override fun isDisplayable() = opened
        override fun isShowing() = opened && shown
    }

    private class SkikoListener(private val fails: Boolean = false) : ComponentAdapter() {
        var heardShown = 0
        override fun componentShown(e: ComponentEvent) {
            heardShown++
            check(!fails)
        }
    }

    private val window = FakeWindow()
    private val skiko = SkikoListener()
    private val other = object : ComponentAdapter() {}
    private var slidesAreFullscreen = true
    private var check: (() -> Boolean)? = null

    private fun hold(listener: ComponentListener = skiko) {
        window.addComponentListener(listener)
        window.addComponentListener(other)
        holdBackFullscreenListeners(window, { slidesAreFullscreen }, { it is SkikoListener }, { check = it })
    }

    @Test
    fun aWindowOverFullscreenSlidesDoesNotApplyItsOwnState() {
        hold()
        assertEquals(listOf<ComponentListener>(other), window.componentListeners.toList())
        assertFalse(check!!(), "The slides are still full screen")
        assertEquals(0, skiko.heardShown)
    }

    @Test
    fun theWindowAppliesItsStateAfterTheSlidesLeaveFullscreen() {
        hold()
        slidesAreFullscreen = false
        assertTrue(check!!())
        assertEquals(1, skiko.heardShown)
        assertEquals(listOf(other, skiko), window.componentListeners.toList())
    }

    @Test
    fun aHiddenWindowGetsItsListenerBackForTheNextTime() {
        hold()
        window.shown = false
        assertTrue(check!!())
        assertEquals(0, skiko.heardShown)
        assertTrue(skiko in window.componentListeners)
    }

    /** Skiko adds its listener again when the window opens again, and must not be there twice. */
    @Test
    fun aClosedWindowDoesNotGetItsListenerBack() {
        hold()
        window.opened = false
        assertTrue(check!!())
        assertFalse(skiko in window.componentListeners)
    }

    @Test
    fun aListenerThatFailsDoesNotComeBack() {
        val failing = SkikoListener(fails = true)
        hold(failing)
        slidesAreFullscreen = false
        assertTrue(check!!())
        assertFalse(failing in window.componentListeners)
    }

    @Test
    fun withoutFullscreenSlidesNothingChanges() {
        slidesAreFullscreen = false
        hold()
        assertEquals(listOf(skiko, other), window.componentListeners.toList())
        assertEquals(null, check)
    }

    /** The name is not part of Skiko's public API, so an update of Skiko can change it. */
    @Test
    fun skikoStillHasTheListener() {
        val type = Class.forName(SKIKO_FULLSCREEN_LISTENER, false, javaClass.classLoader)
        assertTrue(ComponentListener::class.java.isAssignableFrom(type))
    }

    /** Only Java for Windows has this class. `windows.yml` runs this test there. */
    @Test
    fun javaForWindowsStillHasTheListenerThatMinimizes() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val type = Class.forName(JAVA_MINIMIZING_LISTENER, false, null)
        assertTrue(WindowListener::class.java.isAssignableFrom(type))
    }
}
