package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ReviewNoticeBarDismissTest {

    private fun failure(id: Long) = ReviewActivityNotice(
        id = id,
        kind = ReviewNoticeKind.Failed,
        title = "Could not discard the comment",
        detail = "Nothing changed.",
        autoDismissMillis = null,
    )

    @Test
    fun dismissClosesTheNoticeOnScreenAndNotTheOneItReplaced() = runComposeUiTest {
        var notice by mutableStateOf(failure(id = 1))
        val dismissed = mutableListOf<Long>()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    val shown = notice
                    ReviewActivityNoticeBar(
                        notice = shown,
                        onDismiss = { dismissed += shown.id },
                        onOpenReviewPanel = {},
                    )
                }
            }
        }
        waitForIdle()

        // The same action fails again while the first notice is still up.
        runOnIdle { notice = failure(id = 2) }
        waitForIdle()
        onNodeWithContentDescription("Dismiss").performClick()
        waitForIdle()

        assertEquals(listOf(2L), dismissed)
    }
}
