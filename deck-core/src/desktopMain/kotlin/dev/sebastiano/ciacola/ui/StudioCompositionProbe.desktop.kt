package dev.sebastiano.ciacola.ui

/**
 * Counts how often named Studio panel scopes compose, so tests can prove that an edit does not
 * recompose panels that do not show it.
 *
 * A panel calls [composed] with its scope name from its composable body. Nothing listens in the
 * app: the call is one read of a volatile field. A test sets [listener] and puts it back to `null`
 * when it ends.
 */
object StudioCompositionProbe {
    /** Receives the scope name each time a probed scope composes or recomposes; `null` outside tests. */
    @Volatile
    var listener: ((String) -> Unit)? = null

    fun composed(scope: String) {
        listener?.invoke(scope)
    }

    /**
     * Like [composed], for one [item] of a repeated scope (a row, a field). The listener gets
     * `scope:item`. The name is built only while a test listens.
     */
    fun composed(scope: String, item: String) {
        val listener = listener ?: return
        listener("$scope:$item")
    }

    const val ElementInspectorRoot: String = "element-inspector-root"
    const val ThemeInspectorRoot: String = "theme-inspector-root"
    const val TimelinePanelRoot: String = "timeline-panel-root"
    const val TimelineCollapsedBarRoot: String = "timeline-collapsed-bar-root"
    const val MotionInspectorRoot: String = "motion-inspector-root"
    const val IssuesPanelRoot: String = "issues-panel-root"
    const val LayersTreeRoot: String = "layers-tree-root"

    /** One row of the Layers tree, each time it composes or recomposes. */
    const val LayersTreeRow: String = "layers-tree-row"

    /** The content of one Layers row (its highlight, name and dimming), each time it composes or recomposes. */
    const val LayersTreeRowContent: String = "layers-tree-row-content"

    /** The Timeline transport bar (Play, the readout's neighbours, zoom), each time it composes or recomposes. */
    const val TimelineTransportBar: String = "timeline-transport-bar"

    /** The Timeline transport bar's playhead readout (time and place), each time it composes or recomposes. */
    const val TimelinePlayheadReadout: String = "timeline-playhead-readout"

    /** One item of the Timeline track list, each time it composes or recomposes. */
    const val TimelineTrackListItem: String = "timeline-track-list-item"

    /** The content of one Timeline track row (its header cell and its lane of bars), each time it composes or recomposes. */
    const val TimelineTrackRowContent: String = "timeline-track-row-content"

    /** The Timeline header band (slides, build step ticks and transition seams), each time it composes or recomposes. */
    const val TimelineHeaderBand: String = "timeline-header-band"

    /** The Studio app root in `Main.kt`, each time it composes or recomposes. */
    const val StudioAppRoot: String = "studio-app-root"

    /** One App Bar mode segment, by its mode, each time its content composes or recomposes. */
    const val AppBarModeSegment: String = "app-bar-mode-segment"

    /** One inspector choice control, by its control tag, each time its body composes or recomposes. */
    const val InspectorChoiceControl: String = "inspector-choice-control"

    /** One inspector number field, by its tag, each time it composes or recomposes. */
    const val InspectorNumberField: String = "inspector-number-field"

    /** One inspector section (`InspectorSection`), by its test tag, each time it composes or recomposes. */
    const val InspectorSection: String = "inspector-section"

    /** One inspector row (`InspectorRow`), by its label, each time it composes or recomposes. */
    const val InspectorRow: String = "inspector-row"

    /** One inspector field grid (`InspectorFieldGrid`), by its tag, each time it composes or recomposes. */
    const val InspectorFieldGrid: String = "inspector-field-grid"

    /** One inspector slider row (`CompactSliderRow`), each time it composes or recomposes. */
    const val CompactSliderRow: String = "compact-slider-row"

    /** Not a composition: reported each time the Layers tree resolves one node at the current build step. */
    const val LayersNodeResolved: String = "layers-node-resolved"
}
