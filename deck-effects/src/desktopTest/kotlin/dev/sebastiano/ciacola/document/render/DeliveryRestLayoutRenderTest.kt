package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import java.io.File
import javax.imageio.ImageIO
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * "Deliver by" never moves the text at rest: once a text build has played, the stage shows the text
 * exactly as the whole paragraph lays it out, whether the build delivered it as one object, by
 * paragraph, by word or by character.
 */
class DeliveryRestLayoutRenderTest {

    private class Case(val name: String, val text: String, val align: String, val weight: Int, val width: Int, val font: String = "Inter")

    private val cases = listOf(
        Case("centred bold single line", "THANK YOU", "center", 700, 1664),
        Case("centred bold Karla", "THANK YOU", "center", 700, 1664, font = "Karla"),
        Case("left-aligned regular", "Every word stays put", "left", 400, 1664),
        Case("centred bold two lines", "THANK YOU\nfor coming", "center", 700, 1664),
        Case("centred wrapped", "a line long enough that it wraps onto a second line", "center", 700, 900),
        Case("right-to-left mixed with Latin", "שלום abc (שלום), def", "center", 400, 1664),
    )

    private fun document(case: Case, by: String?, effect: String, withSlide: Boolean = false): DeckDocument {
        val byField = by?.let { ", \"by\": \"$it\"" } ?: ""
        val json = """
            {
              "format": 1, "id": "delivery-rest-layout", "title": "Delivery rest layout",
              "stage": { "width": 1920, "height": 1080 },
              "fonts": [
                { "family": "Inter", "src": "fonts/Inter-Regular.ttf", "weight": 400 },
                { "family": "Inter", "src": "fonts/Inter-Bold.ttf", "weight": 700 },
                { "family": "Karla", "src": "fonts/Karla-Regular.ttf", "weight": 400 },
                { "family": "Karla", "src": "fonts/Karla-Bold.ttf", "weight": 700 }
              ],
              "themes": { "t": { "colors": { "background": "#F03040", "foreground": "#3A1010" } } },
              "defaultTheme": "t",
              "slides": [${if (withSlide) "{ \"id\": \"before\", \"beats\": [{}], \"transition\": { \"type\": \"magicMove\", \"durationMs\": 600 }, \"nodes\": [{ \"id\": \"b\", \"frame\": { \"x\": 100, \"y\": 100, \"w\": 400, \"h\": 100 }, \"text\": { \"value\": \"before\", \"font\": \"Inter\", \"size\": 60 } }] }," else ""}{
                "id": "s", "beats": [${if (withSlide) "{}" else "{}, {}"}],
                "nodes": [{
                  "id": "t", ${if (withSlide) "\"magicMove\": { \"enter\": { \"effect\": \"fadeMove\", \"direction\": \"up\" } }," else ""} "frame": { "x": 128, "y": 220, "w": ${case.width}, "h": 640 },
                  "text": { "value": ${jsonString(case.text)}, "font": "${case.font}", "size": 116, "weight": ${case.weight}, "lineHeight": 140, "align": "${case.align}" },
                  "builds": [{ "kind": "enter", "beat": ${if (withSlide) 0 else 1}, "effect": "$effect", "durationMs": 400, "curve": "linear"$byField }]
                }]
              }]
            }
        """.trimIndent()
        return assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
    }

    private fun jsonString(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun RenderedFrame.save(name: String) {
        val dir = "build/delivery-rest-layout"
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixelRgba(x, y)
            img.setRGB(x, y, (p[3] shl 24) or (p[0] shl 16) or (p[1] shl 8) or p[2])
        }
        File(dir).mkdirs()
        ImageIO.write(img, "png", File(dir, "$name.png"))
    }

    private val bundledFonts = bundledFontsDirPath()

    // One test per render configuration. Each renders 96 stages of 1920x1080, and the build's
    // per-test limit applies to each one separately: as one test, all four took 96 s on a quiet
    // machine and more than the 180 s limit on a busy one.
    @Test
    fun everyDeliveryRestsExactlyLikeTheWholeParagraphWhenPresenting() =
        assertDeliveriesRestLikeTheWholeParagraph("present", DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFonts))

    @Test
    fun everyDeliveryRestsExactlyLikeTheWholeParagraphInStudio() = assertDeliveriesRestLikeTheWholeParagraph(
        "studio",
        DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFonts, isEditMode = true),
    )

    @Test
    fun everyDeliveryRestsExactlyLikeTheWholeParagraphOnASmallStage() = assertDeliveriesRestLikeTheWholeParagraph(
        "small",
        DocumentRenderConfig(baseDensity = 0.4f, fontsDir = bundledFonts, isEditMode = true),
    )

    @Test
    fun everyDeliveryRestsExactlyLikeTheWholeParagraphOnARetinaStage() = assertDeliveriesRestLikeTheWholeParagraph(
        "retina",
        DocumentRenderConfig(baseDensity = 2f, fontsDir = bundledFonts, isEditMode = true),
    )

    private fun assertDeliveriesRestLikeTheWholeParagraph(tag: String, config: DocumentRenderConfig) {
        val failures = mutableListOf<String>()
        for (withSlide in listOf(false, true)) for (effect in listOf("zoom", "dissolve")) {
            for (case in cases) {
                val frames = listOf(null, "paragraph", "word", "character").associateWith { by ->
                    DocumentStageHarness(document(case, by, effect, withSlide), initialConfig = config).use { h ->
                        val shots = linkedMapOf<String, RenderedFrame>()
                        shots["rest"] = h.jumpAndSettle(if (withSlide) Storyboard.Index(1, 0) else Storyboard.Index(0, 1))
                        if (withSlide) {
                            shots["end of build"] = h.seekSegment(h.entranceFromStateIndex(1), 1f)
                        } else {
                            shots["end of build"] = h.seekSegment(h.valueStateIndex(0, 0), 1f)
                        }
                        shots
                    }
                }
                val objectRest = frames.getValue(null).getValue("rest")
                val name = "$tag-$withSlide-${case.name}-$effect"
                for ((by, shots) in frames) {
                    for ((label, frame) in shots) {
                        val diff = diffFrames(objectRest, frame, tolerance = 2)
                        if (diff.differingPixels > 0) {
                            failures += "$tag${if (withSlide) " with slide" else ""} ${case.name}, $effect by ${by ?: "object"} ($label): ${diff.differingPixels} px differ, max delta ${diff.maxChannelDelta}"
                            // Only a failure needs pictures: writing all 768 frames as PNGs cost more than rendering them.
                            objectRest.save("$name-object-rest")
                            frame.save("$name-${by ?: "object"}-$label")
                        }
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
