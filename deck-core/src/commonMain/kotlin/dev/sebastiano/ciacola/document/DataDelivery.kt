package dev.sebastiano.ciacola.document

/**
 * Piece delivery for data nodes, charts ([ChartDelivery]) and tables ([TableDelivery]): which units
 * split them, their pieces in order and the schedule that plays them. The planner, the renderers and
 * lint share it so all of them agree.
 */
object DataDelivery {

    fun isDataUnit(by: DeliveryBy): Boolean = ChartDelivery.isChartUnit(by) || TableDelivery.isTableUnit(by)

    /**
     * The piece that comes first on entry and leaves last: a chart's axes. `null` for a pie, which has
     * no axes, and for a table, whose pieces bring their own grid.
     */
    fun leadPiece(node: NodeSpec, by: DeliveryBy): String? =
        if (node.chart != null && node.chart.type != ChartType.Pie && ChartDelivery.isChartUnit(by)) ChartDelivery.AXES else null

    /** The data pieces of [node] for [by], in delivery order (before `reverse`), without the lead piece. */
    fun dataPieces(node: NodeSpec, by: DeliveryBy): List<String> = when {
        node.chart != null && ChartDelivery.isChartUnit(by) -> ChartDelivery.dataPieces(node.chart, by)
        node.table != null && TableDelivery.isTableUnit(by) -> TableDelivery.dataPieces(node.table, by)
        else -> emptyList()
    }

    /**
     * The schedule of a data build on [node]: the lead piece (if any), then the data pieces, each
     * after the one before it unless [stagger] spreads them (`ms` or `totalMs`). An exit takes the
     * data pieces last to first and the lead piece last; `reverse` flips the data order. [step]
     * limits a `perBeat` build to the pieces of this beat, with the lead piece on its first beat.
     */
    fun schedule(
        node: NodeSpec,
        by: DeliveryBy,
        stagger: Stagger?,
        durationMs: Int,
        curve: Curve,
        phase: SlotPhase,
        isExit: Boolean,
        step: IntRange?,
    ): PieceSchedule {
        val data = dataPieces(node, by).let { if (stagger?.reverse == true) it.reversed() else it }
        if (data.isEmpty()) return PieceSchedule(emptyList())
        val lead = listOfNotNull(leadPiece(node, by))
        val ordered = when {
            step != null -> (if (step.first == 0) lead else emptyList()) + data.slice(step)
            isExit -> data.reversed() + lead
            else -> lead + data
        }
        val spreads = stagger != null && (stagger.ms > 0 || stagger.totalMs != null)
        return PieceSchedule(
            ordered.mapIndexed { rank, address ->
                val startMs = when {
                    stagger != null && address in stagger.manual -> stagger.manual.getValue(address)
                    spreads -> StaggerShaping.delayMs(stagger!!, rank, ordered.size)
                    else -> rank * durationMs
                }
                Slot(address = address, startMs = startMs, durationMs = durationMs, curve = curve, phase = phase)
            },
        )
    }
}
