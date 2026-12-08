package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke

class PlayheadKeyScopeTest {
    private val arrows = PlayheadKeyScope.ArrowActions
    private val space = StudioActions.PlayPause
    private val everyKey = PlayheadKeyScope.Actions

    private fun focusOn(vararg regions: StudioFocusRegion) = PlayheadKeyFocus(regions = regions.toSet())

    private fun allowed(focus: PlayheadKeyFocus) = everyKey.filter { PlayheadKeyScope.allows(it, focus) }.toSet()

    @Test
    fun everyPlayheadKeyWorksOnTheStageTheTimelineAndWithNothingFocused() {
        for (focus in listOf(focusOn(StudioFocusRegion.Stage), focusOn(StudioFocusRegion.Timeline), focusOn())) {
            assertEquals(everyKey.toSet(), allowed(focus), "playhead keys with focus on ${focus.regions}")
        }
    }

    @Test
    fun theAppBarKeepsSpaceForItsFocusedControlAndLetsTheOtherKeysThrough() {
        val appBar = focusOn(StudioFocusRegion.AppBar)
        assertFalse(PlayheadKeyScope.allows(space, appBar), "a focused App Bar button keeps Space")
        assertEquals(everyKey.toSet() - space, allowed(appBar))
    }

    @Test
    fun theInspectorAndTheSidePanelsTurnEveryPlayheadKeyOff() {
        for (region in listOf(StudioFocusRegion.Inspector, StudioFocusRegion.SidePanel)) {
            assertEquals(emptySet(), allowed(focusOn(region)), "playhead keys with focus in $region")
        }
    }

    @Test
    fun anInspectorInsideTheTimelineStillTurnsThemOff() {
        // The timeline's own motion inspector sits inside the timeline: both regions hold focus.
        assertEquals(emptySet(), allowed(focusOn(StudioFocusRegion.Timeline, StudioFocusRegion.Inspector)))
    }

    @Test
    fun aFocusedTextFieldKeepsEveryKeyWherever() {
        for (region in StudioFocusRegion.entries) {
            val focus = PlayheadKeyFocus(regions = setOf(region), textInputFocused = true)
            assertEquals(emptySet(), allowed(focus), "playhead keys while typing in $region")
        }
        assertEquals(emptySet(), allowed(PlayheadKeyFocus(textInputFocused = true)))
    }

    @Test
    fun anOpenPopupKeepsEveryKeyWherever() {
        for (region in StudioFocusRegion.entries) {
            val focus = PlayheadKeyFocus(regions = setOf(region), popupOpen = true)
            assertEquals(emptySet(), allowed(focus), "playhead keys under a popup, with focus in $region")
        }
        assertEquals(emptySet(), allowed(PlayheadKeyFocus(popupOpen = true)))
    }

    @Test
    fun aStageNudgeWinsTheArrowsButNotTheOtherKeys() {
        val nudging = PlayheadKeyFocus(regions = setOf(StudioFocusRegion.Stage), stageSelectionNudges = true)
        assertTrue(arrows.none { PlayheadKeyScope.allows(it, nudging) })
        assertEquals(everyKey.toSet() - arrows.toSet(), allowed(nudging))
    }

    @Test
    fun onlyThePlayheadKeysAreJudged() {
        assertFailsWith<IllegalArgumentException> { PlayheadKeyScope.allows(StudioActions.TimelineZoomIn, focusOn()) }
    }

    @Test
    fun theArrowStepsAreThePlainLeftAndRightArrowsInTheKeymap() {
        for (keymap in listOf(StudioKeymap(isMac = true), StudioKeymap(isMac = false))) {
            assertEquals(JewelKeyStroke(Key.DirectionLeft), keymap.strokeFor(StudioActions.PlayheadPreviousStep))
            assertEquals(JewelKeyStroke(Key.DirectionRight), keymap.strokeFor(StudioActions.PlayheadNextStep))
            assertTrue(
                StudioActions.PlayheadPreviousStep.id in
                    keymap.keymap.actionIdsFor(JewelKeySequence(JewelKeyStroke(Key.DirectionLeft))),
            )
        }
    }
}
