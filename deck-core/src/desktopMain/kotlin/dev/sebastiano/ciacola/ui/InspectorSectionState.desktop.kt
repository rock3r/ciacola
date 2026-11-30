package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Which collapsible inspector sections are expanded, by section id, shared by the Design and
 * Animate tabs so a section stays as the author left it across tab switches (and, through
 * [onChange], across sessions). Sections nobody touched use their own default.
 */
@Stable
class InspectorSectionState(collapsed: Collection<String> = emptyList()) {
    private val expanded = mutableStateMapOf<String, Boolean>().apply { collapsed.forEach { put(it, false) } }

    /** Called with the collapsed section ids whenever a section is expanded or collapsed. */
    var onChange: ((collapsed: Set<String>) -> Unit)? = null

    fun isExpanded(id: String, default: Boolean = true): Boolean = expanded[id] ?: default

    fun setExpanded(id: String, value: Boolean) {
        if (expanded[id] == value) return
        expanded[id] = value
        onChange?.invoke(collapsedIds())
    }

    /** The sections collapsed so far, the state worth keeping. */
    fun collapsedIds(): Set<String> = expanded.filterValues { !it }.keys.toSet()

    /** Collapses [collapsed] (a restored session), without reporting it as a change. */
    fun restore(collapsed: Collection<String>) {
        collapsed.forEach { expanded[it] = false }
    }
}

/** The host's shared section state; without one, each section keeps its own. */
val LocalInspectorSectionState = staticCompositionLocalOf<InspectorSectionState?> { null }

/** Whether inspector section [id] is expanded: in [LocalInspectorSectionState] when provided, else locally. */
@Composable
fun rememberInspectorSectionExpanded(id: String, initiallyExpanded: Boolean = true): MutableState<Boolean> {
    val shared = LocalInspectorSectionState.current
    val local = rememberSaveable(id) { mutableStateOf(initiallyExpanded) }
    if (shared == null) return local
    return remember(shared, id, initiallyExpanded) {
        object : MutableState<Boolean> {
            override var value: Boolean
                get() = shared.isExpanded(id, initiallyExpanded)
                set(value) = shared.setExpanded(id, value)

            override fun component1(): Boolean = value

            override fun component2(): (Boolean) -> Unit = { value = it }
        }
    }
}
