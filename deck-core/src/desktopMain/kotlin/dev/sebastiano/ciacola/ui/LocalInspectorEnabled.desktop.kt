package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * `false` while the deck is read-only. The inspectors provide it at their root, and their shared
 * controls (fields, chips, sliders, dropdowns) read it, so every control shows its value but offers
 * no edit. Navigation (tabs, section headers, selecting a row) stays usable.
 */
val LocalInspectorEnabled = compositionLocalOf { true }
