package dev.sebastiano.ciacola.effects

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The names a connector's sides and style take in a deck file (#321). */
class ConnectorNamesTest {

    @Test
    fun sidesReadTheirCanonicalNamesAndDeckSchemaAliases() {
        assertEquals(ConnectorAnchor.Auto, connectorAnchorOf(null))
        assertEquals(ConnectorAnchor.Auto, connectorAnchorOf("auto"))
        assertEquals(ConnectorAnchor.Top, connectorAnchorOf("top"))
        assertEquals(ConnectorAnchor.Top, connectorAnchorOf("topCenter"))
        assertEquals(ConnectorAnchor.Bottom, connectorAnchorOf("bottomCenter"))
        assertEquals(ConnectorAnchor.Start, connectorAnchorOf("left"))
        assertEquals(ConnectorAnchor.Start, connectorAnchorOf("leftCenter"))
        assertEquals(ConnectorAnchor.End, connectorAnchorOf("RIGHT"))
        assertEquals(ConnectorAnchor.Center, connectorAnchorOf("center"))
        assertNull(connectorAnchorOf("diagonal"), "an unknown side is reported, not silently Auto")
    }

    @Test
    fun stylesReadTheirCanonicalNamesAndDeckSchemaAliases() {
        assertEquals(ConnectorStyle.Arrow, connectorStyleOf(null))
        assertEquals(ConnectorStyle.Arrow, connectorStyleOf("arrow"))
        assertEquals(ConnectorStyle.Line, connectorStyleOf("line"))
        assertEquals(ConnectorStyle.Line, connectorStyleOf("straight"))
        assertEquals(ConnectorStyle.Orthogonal, connectorStyleOf("elbow"))
        assertEquals(ConnectorStyle.CurvedArrow, connectorStyleOf("curved"))
        assertEquals(ConnectorStyle.CurvedArrow, connectorStyleOf("curvedArrow"))
        assertEquals(ConnectorStyle.TreeEdge, connectorStyleOf("treeEdge"))
        assertNull(connectorStyleOf("zigzag"), "an unknown style is reported, not silently Arrow")
    }
}
