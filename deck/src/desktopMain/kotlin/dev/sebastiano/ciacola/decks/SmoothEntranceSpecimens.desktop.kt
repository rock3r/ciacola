package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_AI_CHAT_ANSWER_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_ATTEMPT_COUNTER_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_TOKENS_ECHO_REF
import dev.sebastiano.ciacola.replications.smooth.registerTokensEchoSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerAttemptCounterSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_FIFTEEN_SCRIPT_FLOW_REF
import dev.sebastiano.ciacola.replications.smooth.registerFifteenScriptFlowSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_MINI_LAYOUT_INTRO_REF
import dev.sebastiano.ciacola.replications.smooth.registerMiniLayoutIntroSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_DST_OUT_LAYER_REF
import dev.sebastiano.ciacola.replications.smooth.registerDstOutLayerSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_SHAPER_BLOBS_REF
import dev.sebastiano.ciacola.replications.smooth.registerShaperBlobsSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_FOREGROUND_PAINT_RANGE_REF
import dev.sebastiano.ciacola.replications.smooth.registerForegroundPaintRangeSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_BIDI_DRAG_SELECT_REF
import dev.sebastiano.ciacola.replications.smooth.registerBidiDragSelectSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_BIDI_MEMORY_VS_SCREEN_REF
import dev.sebastiano.ciacola.replications.smooth.registerBidiMemoryVsScreenSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_SPLIT_CARET_REF
import dev.sebastiano.ciacola.replications.smooth.registerSplitCaretSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_PREFIX_TELEPORT_REF
import dev.sebastiano.ciacola.replications.smooth.registerPrefixTeleportSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_GHOST_COPY_SELECTION_REF
import dev.sebastiano.ciacola.replications.smooth.registerGhostCopySelectionSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_LINK_HOVER_WIPE_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_PAINT_SPLIT_HOVER_BENCH_REF
import dev.sebastiano.ciacola.replications.smooth.registerPaintSplitHoverBenchSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_MITOSIS_SPLIT_REF
import dev.sebastiano.ciacola.replications.smooth.registerMitosisSplitSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_INFLATING_HEART_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_MELTING_FACE_REF
import dev.sebastiano.ciacola.replications.smooth.registerMeltingFaceSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerInflatingHeartSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerLinkHoverWipeSpecimen
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_BURST_REPLAY_STAGE_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_CHAT_STREAM_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_CLIP_TAIL_DEMO_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_CLIP_TAIL_STAGE_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_RANGE_LAYERS_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_COLOR_PRODUCER_SAMPLE_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_DRAG_SELECT_DEMO_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_FIFTEEN_SCRIPT_WALL_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_FLOW_ROW_SHAPING_TRAP_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_FOUR_PASS_EXPLODED_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_INLINE_CODE_CHIP_DEMO_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_LIE_MELT_SHADER_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_PIPELINE_RIPPLE_STACK_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_PIXEL_DIFF_STAGE_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_RABBIT_HOLE_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_EMOJI_HALO_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_RECT_MASK_OVERHANG_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_ROLLING_COUNTER_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_SCRIPT_PARITY_ROW_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_SK_PARAGRAPH_RUN_BUG_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_STREAMING_PREVIEW_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_THAI_ICU_BREAKER_REF
import dev.sebastiano.ciacola.replications.smooth.SMOOTH_WORD_FADE_TEXT_REF
import dev.sebastiano.ciacola.replications.smooth.registerBurstReplayStageSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerChatStreamSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerClipTailDemoSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerClipTailStageSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerRangeLayersSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerColorProducerSampleSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerDevanagariAndAatWallsSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerDragSelectDemoSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerFifteenScriptWallSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerFlowRowShapingTrapSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerFourPassExplodedSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerInlineCodeChipDemoSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerLieMeltShaderSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerPipelineRippleStackSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerPixelDiffStageSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerRabbitHoleSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerEmojiHaloSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerRectMaskOverhangSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerAiChatAnswerSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerRollingCounterSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerScriptParityRowSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerSkParagraphRunBugSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerStreamingPreviewSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerThaiIcuBreakerSpecimen
import dev.sebastiano.ciacola.replications.smooth.registerWordFadeTextSpecimen

/** Cached current [DeckSpecimenRegistry] for `smooth-entrance.deck.json` (refreshed on hot reload). */
val smoothEntranceSpecimens: DeckSpecimenRegistry
    get() = AllDocumentDecks.smoothEntrance.specimens

/**
 * Builds the [DeckSpecimenRegistry] for `smooth-entrance.deck.json` (Chapters 0-5, 33 atomic
 * `smooth.*` clean-room deterministic specimens).
 */
fun buildSmoothEntranceSpecimens(): DeckSpecimenRegistry = deckSpecimens {
    specimen(SMOOTH_WORD_FADE_TEXT_REF, label = "Word Fade Text") {
        registerWordFadeTextSpecimen()
    }
    specimen(SMOOTH_CHAT_STREAM_REF, label = "Chat Stream") {
        registerChatStreamSpecimen()
    }
    specimen(SMOOTH_STREAMING_PREVIEW_REF, label = "Streaming Text Preview") {
        registerStreamingPreviewSpecimen()
    }
    specimen(SMOOTH_AI_CHAT_ANSWER_REF, label = "AI Chat Answer") {
        registerAiChatAnswerSpecimen()
    }
    specimen(SMOOTH_RABBIT_HOLE_REF, label = "Down the Rabbit Hole") {
        registerRabbitHoleSpecimen()
    }
    specimen(SMOOTH_PIPELINE_RIPPLE_STACK_REF, label = "Compose Text Pipeline Stack") {
        registerPipelineRippleStackSpecimen()
    }
    specimen(SMOOTH_FLOW_ROW_SHAPING_TRAP_REF, label = "FlowRow Shaping Trap") {
        registerFlowRowShapingTrapSpecimen()
    }
    specimen(SMOOTH_COLOR_PRODUCER_SAMPLE_REF, label = "ColorProducer Sample") {
        registerColorProducerSampleSpecimen()
    }
    specimen(SMOOTH_ROLLING_COUNTER_REF, label = "Rolling Metric Counter") {
        registerRollingCounterSpecimen()
    }
    specimen(SMOOTH_BURST_REPLAY_STAGE_REF, label = "Burst Replay Stage") {
        registerBurstReplayStageSpecimen()
    }
    specimen(SMOOTH_RECT_MASK_OVERHANG_REF, label = "Rect Mask Overhang") {
        registerRectMaskOverhangSpecimen()
    }
    specimen(SMOOTH_EMOJI_HALO_REF, label = "Emoji Halo") {
        registerEmojiHaloSpecimen()
    }
    specimen(SMOOTH_DRAG_SELECT_DEMO_REF, label = "Drag Select Demo") {
        registerDragSelectDemoSpecimen()
    }
    specimen(SMOOTH_CLIP_TAIL_DEMO_REF, label = "RTL Clip Tail Demo") {
        registerClipTailDemoSpecimen()
    }
    specimen(SMOOTH_CLIP_TAIL_STAGE_REF, label = "Clip Prefix + Additive Tail Stage") {
        registerClipTailStageSpecimen()
    }
    specimen(SMOOTH_RANGE_LAYERS_REF, label = "Synthetic Per-Range Layers") {
        registerRangeLayersSpecimen()
    }
    specimen(SMOOTH_SK_PARAGRAPH_RUN_BUG_REF, label = "SkParagraph Run Bug") {
        registerSkParagraphRunBugSpecimen()
    }
    specimen(SMOOTH_SCRIPT_PARITY_ROW_REF, label = "Script Parity Row") {
        registerScriptParityRowSpecimen()
    }
    specimen(SMOOTH_THAI_ICU_BREAKER_REF, label = "Thai ICU Breaker & URL Trap") {
        registerThaiIcuBreakerSpecimen()
    }
    specimen(SMOOTH_PIXEL_DIFF_STAGE_REF, label = "SkSL Pixel-Diff Stage") {
        registerPixelDiffStageSpecimen()
    }
    specimen(SMOOTH_DEVANAGARI_AND_AAT_WALLS_REF, label = "Devanagari & Arabic AAT Diff") {
        registerDevanagariAndAatWallsSpecimen()
    }
    specimen(SMOOTH_LIE_MELT_SHADER_REF, label = "LIE SkSL Melt Shader") {
        registerLieMeltShaderSpecimen()
    }
    specimen(SMOOTH_FOUR_PASS_EXPLODED_REF, label = "Four-Pass Exploded Stack") {
        registerFourPassExplodedSpecimen()
    }
    specimen(SMOOTH_FIFTEEN_SCRIPT_WALL_REF, label = "Fifteen-Script Streaming Wall") {
        registerFifteenScriptWallSpecimen()
    }
    specimen(SMOOTH_INLINE_CODE_CHIP_DEMO_REF, label = "Inline-Code Chip Demo") {
        registerInlineCodeChipDemoSpecimen()
    }
    specimen(SMOOTH_BIDI_DRAG_SELECT_REF, label = "Bidi Drag Select") {
        registerBidiDragSelectSpecimen()
    }
    specimen(SMOOTH_BIDI_MEMORY_VS_SCREEN_REF, label = "Bidi Memory vs. Screen") {
        registerBidiMemoryVsScreenSpecimen()
    }
    specimen(SMOOTH_SPLIT_CARET_REF, label = "Split Caret at a Bidi Boundary") {
        registerSplitCaretSpecimen()
    }
    specimen(SMOOTH_PREFIX_TELEPORT_REF, label = "Prefix Layout Teleport") {
        registerPrefixTeleportSpecimen()
    }
    specimen(SMOOTH_GHOST_COPY_SELECTION_REF, label = "Ghost Copy Selection") {
        registerGhostCopySelectionSpecimen()
    }
    specimen(SMOOTH_LINK_HOVER_WIPE_REF, label = "Link Hover Selection Wipe") {
        registerLinkHoverWipeSpecimen()
    }
    specimen(SMOOTH_PAINT_SPLIT_HOVER_BENCH_REF, label = "Paint-Split Hover Bench") {
        registerPaintSplitHoverBenchSpecimen()
    }
    specimen(SMOOTH_MITOSIS_SPLIT_REF, label = "Mitosis Split") {
        registerMitosisSplitSpecimen()
    }
    specimen(SMOOTH_INFLATING_HEART_REF, label = "Inflating Heart") {
        registerInflatingHeartSpecimen()
    }
    specimen(SMOOTH_MELTING_FACE_REF, label = "Melting Face") {
        registerMeltingFaceSpecimen()
    }
    specimen(SMOOTH_ATTEMPT_COUNTER_REF, label = "Attempt Counter") {
        registerAttemptCounterSpecimen()
    }
    specimen(SMOOTH_TOKENS_ECHO_REF, label = "Tokens Colorama Echo") {
        registerTokensEchoSpecimen()
    }
    specimen(SMOOTH_FIFTEEN_SCRIPT_FLOW_REF, label = "Fifteen-Script Flowing Wall") {
        registerFifteenScriptFlowSpecimen()
    }
    specimen(SMOOTH_MINI_LAYOUT_INTRO_REF, label = "Mini Layout per Word Intro") {
        registerMiniLayoutIntroSpecimen()
    }
    specimen(SMOOTH_DST_OUT_LAYER_REF, label = "saveLayer + DstOut Eraser") {
        registerDstOutLayerSpecimen()
    }
    specimen(SMOOTH_SHAPER_BLOBS_REF, label = "SkShaper Run to Cached Blobs") {
        registerShaperBlobsSpecimen()
    }
    specimen(SMOOTH_FOREGROUND_PAINT_RANGE_REF, label = "Foreground Paint Range") {
        registerForegroundPaintRangeSpecimen()
    }
}
