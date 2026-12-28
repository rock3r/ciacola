package dev.sebastiano.ciacola.replications.jewel

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test

/** Clicks in the "Add Device" specimen of a slide, at a time when its script changes nothing. */
@OptIn(ExperimentalTestApi::class)
class AddDeviceDialogClicksTest {

    @Test
    fun nextShowsTheDeviceThatWasSelected() = runDesktopComposeUiTest(width = 1000, height = 700) {
        showDialog()
        onNodeWithText("Tablet").performClick()
        // The row and the preview.
        onAllNodesWithText("Pixel Tablet").assertCountEquals(2)

        onNodeWithText("Next").performClick()

        onNodeWithText("Configure virtual device").assertExists()
        onAllNodesWithText("Pixel Tablet").assertCountEquals(1)
        onAllNodesWithText("Pixel 8 Pro").assertCountEquals(0)
    }

    @Test
    fun anotherFormFactorDropsTheDeviceOfTheOldOne() = runDesktopComposeUiTest(width = 1000, height = 700) {
        showDialog()
        onNodeWithText("Tablet").performClick()
        onNodeWithText("Medium Tablet").performClick()
        onAllNodesWithText("Medium Tablet").assertCountEquals(2)

        onNodeWithText("Phone").performClick()

        onAllNodesWithText("Medium Tablet").assertCountEquals(0)
        onAllNodesWithText("Pixel 9 Pro").assertCountEquals(2)
    }

    @Test
    fun aFormFactorWithNoDevicesListsNone() = runDesktopComposeUiTest(width = 1000, height = 700) {
        showDialog()
        onNodeWithText("TV").performClick()

        onAllNodesWithText("Small Phone").assertCountEquals(0)
        onNodeWithText("Select a device").assertExists()
        onNodeWithText("Next").assertIsNotEnabled()
    }

    private fun ComposeUiTest.showDialog() {
        setContent {
            // After the tablet part of the script, and before it types in the search field.
            AddDeviceDialogSpecimen(loopMillis = 2_500L, modifier = Modifier.size(980.dp, 680.dp))
        }
    }
}
