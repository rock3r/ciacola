package dev.sebastiano.ciacola.document

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The keys that a `change` build can set inside `zoom`. */
class ZoomChangeKeysTest {

    private fun decode(zoomPatch: String): DeckDecodeResult = DeckDocumentCodec.decode(
        """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "zoom",
              "slides": [
                { "id": "hub", "beats": [{}, {}], "nodes": [
                  { "id": "thumb", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 }, "zoom": { "target": "a" },
                    "builds": [ { "kind": "change", "beat": 1, "set": { "zoom": $zoomPatch } } ] }
                ] },
                { "id": "a" },
                { "id": "b" }
              ]
            }
        """.trimIndent(),
    )

    @Test
    fun `an unknown key in a zoom change is named`() {
        val failure = assertIs<DeckDecodeResult.Failure>(decode("""{ "traget": "b" }"""))
        val unknown = failure.errors.filter { it.code == "SET_UNKNOWN_KEY" }
        assertEquals(listOf("hub/thumb#builds[0]/set/zoom/traget"), unknown.map { it.address }, failure.errors.toString())
        assertTrue("'traget'" in unknown.single().message, unknown.toString())
    }

    @Test
    fun `a zoom change can set every key`() {
        val patch = """{ "target": "b", "beat": "last", "background": "hub", "border": { "color": "accent", "width": 2 } }"""
        val result = decode(patch)
        assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `the keys are those of the model, and every kind of element has its keys`() {
        assertEquals(ZoomPayload.serializer().descriptor.elementNames.toSet(), DeckJsonScanner.PAYLOAD_KEYS_BY_KIND[NodeKind.Zoom])
        assertEquals(NodeKind.entries.toSet(), DeckJsonScanner.PAYLOAD_KEYS_BY_KIND.keys)
    }
}
