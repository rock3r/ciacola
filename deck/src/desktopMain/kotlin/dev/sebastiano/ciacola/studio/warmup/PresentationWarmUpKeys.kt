package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.render.resolveActiveThemeSpec

/**
 * The warm-up key of each slide of [document] (by scene index, skipped slides left out), when it is
 * drawn with the theme [themeName].
 *
 * A key holds everything that decides how the slide looks: the slide itself, and the deck-wide
 * settings every slide uses. That includes the resolved theme spec, not only its name, so editing
 * the active theme (a color, the preset, the code scheme) changes every key and the warm-up draws
 * the deck again.
 */
internal fun presentationWarmUpSceneKey(document: DeckDocument, themeName: String?): (sceneIndex: Int) -> Any? {
    val slides = document.slides.filterNot { it.skipped }
    val deckWide = DeckWideLook(
        themeName = themeName,
        theme = resolveActiveThemeSpec(document, themeName),
        stage = document.stage,
        fonts = document.fonts,
        palettes = document.palettes,
        loopPeriodsMs = document.loopPeriodsMs,
        loopConfigs = document.loopConfigs,
    )
    return { sceneIndex -> SceneLook(slides.getOrNull(sceneIndex), deckWide) }
}

private data class SceneLook(val slide: SlideSpec?, val deckWide: DeckWideLook)

private data class DeckWideLook(
    val themeName: String?,
    val theme: DeckThemeSpec?,
    val stage: StageSize,
    val fonts: List<DeckFontDeclaration>,
    val palettes: Map<String, SlidePaletteSpec>,
    val loopPeriodsMs: Map<String, Long>,
    val loopConfigs: Map<String, LoopConfigSpec>,
)
