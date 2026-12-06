package dev.sebastiano.ciacola.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnerWindowClickTrackerTest {

    @Test
    fun aClickOutsideThePopupInTheOwnerWindowCloses() {
        val tracker = OwnerWindowClickTracker()
        tracker.onPress(atMs = 1_000, outsideInOwner = true)
        assertTrue(tracker.onRelease(outsideInOwner = true))
    }

    @Test
    fun aClickInsideThePopupOrInAnotherWindowDoesNotClose() {
        val tracker = OwnerWindowClickTracker()
        tracker.onPress(atMs = 1_000, outsideInOwner = false)
        assertFalse(tracker.onRelease(outsideInOwner = false))
        // A drag that starts in the popup and ends outside it is not a click outside.
        tracker.onPress(atMs = 2_000, outsideInOwner = false)
        assertFalse(tracker.onRelease(outsideInOwner = true))
        // A release with no press before it is not a click either.
        assertFalse(tracker.onRelease(outsideInOwner = true))
    }

    @Test
    fun theClickThatBringsTheApplicationBackDoesNotClose() {
        val tracker = OwnerWindowClickTracker(activationGraceMs = 500)
        tracker.onApplicationActivated(atMs = 10_000)
        tracker.onPress(atMs = 10_020, outsideInOwner = true)
        assertFalse(tracker.onRelease(outsideInOwner = true), "press just after the activation")

        // macOS can report the activation after the press.
        tracker.onPress(atMs = 20_000, outsideInOwner = true)
        tracker.onApplicationActivated(atMs = 20_030)
        assertFalse(tracker.onRelease(outsideInOwner = true), "press just before the activation")

        // A later click, once the application is in front again, closes the popup as usual.
        tracker.onPress(atMs = 21_000, outsideInOwner = true)
        assertTrue(tracker.onRelease(outsideInOwner = true))
    }
}
