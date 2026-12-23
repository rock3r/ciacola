package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester

/**
 * Gives the keyboard back to a popup's or dialog's search field once its search is cleared. A click
 * on the field's clear button, or on a Clear search link, moves the focus there, and that control
 * then goes away: with nothing focused, typing, the arrow keys and Enter would do nothing.
 */
@Composable
fun RefocusClearedSearch(query: String, searchFocus: FocusRequester) {
    val opening = remember { booleanArrayOf(true) }
    LaunchedEffect(query) {
        if (query.isEmpty() && !opening[0]) searchFocus.requestFocus()
        opening[0] = false
    }
}
