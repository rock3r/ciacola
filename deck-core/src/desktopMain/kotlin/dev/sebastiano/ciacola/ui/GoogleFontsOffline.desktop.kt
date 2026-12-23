package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How often an offline font picker looks whether the network is back. */
private const val OFFLINE_RECHECK_MS = 2_000L

/**
 * Whether [source] has no network. It is checked when the picker opens and after each [failure] of
 * a download, off the UI thread. While offline, it is checked again every two seconds, so the
 * picker works again when the network comes back. [failedOffline] is what the failure itself found;
 * it holds until the first check after the failure.
 */
@Composable
fun rememberGoogleFontsOffline(source: GoogleFontsPickerSource?, failure: Any?, failedOffline: Boolean): Boolean {
    var offline by remember(source, failure) { mutableStateOf(failedOffline) }
    LaunchedEffect(source, failure) {
        while (true) {
            offline = withContext(Dispatchers.IO) { source?.isOffline() == true }
            if (!offline) break
            delay(OFFLINE_RECHECK_MS)
        }
    }
    return offline
}
