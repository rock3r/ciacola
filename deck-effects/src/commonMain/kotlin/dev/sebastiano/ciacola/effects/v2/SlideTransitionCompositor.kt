package dev.sebastiano.ciacola.effects.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import dev.bnorm.storyboard.Storyboard

/**
 * All 9 whole-slide transitions, parameterized on canonical transition progress
 * `p ∈ [0, 1]` from slide `A` (`p = 0`) to slide `B` (`p = 1`).
 */
@Immutable
sealed interface SlideTransitionV2 {
    val canonicalName: String

    data object None : SlideTransitionV2 {
        override val canonicalName: String = "none"
    }

    @Immutable
    data class Dissolve(
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "dissolve"
    }

    @Immutable
    data class Push(
        val direction: EffectDirection8 = EffectDirection8.RightToLeft,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.PUSH),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "push"
    }

    @Immutable
    data class Slide(
        val direction: EffectDirection8 = EffectDirection8.RightToLeft,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.SLIDE),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "slide"
    }

    @Immutable
    data class Reveal(
        val direction: EffectDirection8 = EffectDirection8.RightToLeft,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.REVEAL),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "reveal"
    }

    /**
     * `B` revealed over `A` by a moving edge ([shape] `null`), a shape growing from [center]
     * (circle, diamond, plus) or [count] bars sweeping in [direction] (blinds).
     */
    @Immutable
    data class Wipe(
        val direction: EffectDirection8 = EffectDirection8.LeftToRight,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
        val shape: MaskShape? = null,
        val center: Offset = Offset(0.5f, 0.5f),
        val count: Int = 8,
    ) : SlideTransitionV2 {
        override val canonicalName: String = "wipe"
    }

    /**
     * Zoom navigation: flies from a hub into the thumbnail at [rect] (stage coordinates of the zoom
     * node's stage-shaped content), growing the next slide out of it; [outward] plays the return,
     * shrinking the outgoing slide back into the thumbnail on the incoming hub.
     */
    @Immutable
    data class Zoom(
        val rect: androidx.compose.ui.geometry.Rect,
        val outward: Boolean = false,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "zoom"
    }

    /**
     * Card flip: `A` turns away until edge-on, then `B` turns in from the other side; [direction]
     * is the way the near edge travels (left/right turn about the vertical axis, up/down about the
     * horizontal one). Neither slide's back is ever drawn.
     */
    @Immutable
    data class Flip(
        val direction: EffectDirection8 = EffectDirection8.RightToLeft,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "flip"
    }

    /**
     * Cube: `A` and `B` are neighbouring faces of a cube turning in [direction]; both travel like a
     * push while turning about their shared edge.
     */
    @Immutable
    data class Cube(
        val direction: EffectDirection8 = EffectDirection8.RightToLeft,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "cube"
    }

    /**
     * Zoom: `B` grows from [startScale] at [center] while fading in ([outward] `false`), or `A`
     * shrinks into [center] while fading out over `B` ([outward] `true`).
     */
    @Immutable
    data class Scale(
        val outward: Boolean = false,
        val center: Offset = Offset(0.5f, 0.5f),
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
        val startScale: Float = 0.2f,
    ) : SlideTransitionV2 {
        override val canonicalName: String = "scale"
    }

    /**
     * `B` opens from a centre seam ([outward]) or closes in from both edges to it; [vertical] seams
     * open left and right, horizontal ones up and down.
     */
    @Immutable
    data class Split(
        val vertical: Boolean = true,
        val outward: Boolean = true,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "split"
    }

    @Immutable
    data class Iris(
        val direction: IrisDirection = IrisDirection.In,
        val center: Offset = Offset(0.5f, 0.5f),
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "iris"
    }

    /**
     * Fades `A` out to a solid color veil at `p = 0.5`, then fades `B` in from that solid color.
     *
     * Guarded to enforce opaque `alpha = 1f` on the veil color regardless of what was supplied so
     * transparent colors can never break the midpoint occlusion guarantee.
     */
    @Immutable
    data class FadeThroughColor(
        val color: Color = Color.Black,
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        val opaqueColor: Color = color.copy(alpha = 1f)
        override val canonicalName: String = "fadeThroughColor"
    }

    @Immutable
    data class MagicMove(
        val curve: CurveV2 = CurveV2.Preset(KeynoteCurves.EASE_IN_OUT),
    ) : SlideTransitionV2 {
        override val canonicalName: String = "magicMove"
    }
}

/**
 * Identifies which slide layer is drawn when ordering layers in [SlideTransitionComposition].
 */
enum class SlideSlot {
    OutgoingA,
    IncomingB,
}

/**
 * Exact compositor state for one slide (`A` or `B`) at canonical progress `p`.
 */
@Immutable
data class SlideLayerComposition(
    val slot: SlideSlot,
    val zIndex: Float,
    val visible: Boolean,
    val layer: LayerState,
)

/**
 * Optional full-stage solid color veil drawn above both slide layers (used by `FadeThroughColor`).
 */
@Immutable
data class SlideColorVeil(
    val color: Color,
    val alpha: Float,
)

/**
 * Optional Magic Move background & travelling overlay state (non-null only for [SlideTransitionV2.MagicMove]).
 */
@Immutable
data class MagicMoveHostState(
    val backgroundAAlpha: Float,
    val backgroundBAlpha: Float,
    val overlayProgress: Float,
    val overlayZIndex: Float = 2f,
)

/**
 * Complete canonical compositor plan for `(A, B, p)`.
 *
 * Depends strictly on `(transition, canonicalProgress, stageSize, reducedMotion)`, guaranteeing
 * pixel-identical results for forward travel, backward travel, mid-flight reversal, and cold seek
 * at equal canonical progress `p`.
 */
@Immutable
data class SlideTransitionComposition(
    val canonicalProgress: Float,
    val slideA: SlideLayerComposition,
    val slideB: SlideLayerComposition,
    val veil: SlideColorVeil? = null,
    val magicMove: MagicMoveHostState? = null,
) {
    /** Slide layers ordered strictly bottom-to-top by `zIndex`. */
    val drawOrder: List<SlideSlot>
        get() = if (slideA.zIndex <= slideB.zIndex) {
            listOf(SlideSlot.OutgoingA, SlideSlot.IncomingB)
        } else {
            listOf(SlideSlot.IncomingB, SlideSlot.OutgoingA)
        }

    /** `true` iff slide `A` is stacked strictly above slide `B` (e.g. `Reveal`, `Iris(Out)`). */
    val outgoingAboveIncoming: Boolean
        get() = slideA.zIndex > slideB.zIndex
}

/**
 * Returns whether [transition] requires outgoing slide `A` to be stacked above incoming slide `B`.
 */
fun SlideTransitionV2.stacksOutgoingAboveIncoming(): Boolean = when (this) {
    is SlideTransitionV2.Reveal -> true
    is SlideTransitionV2.Scale -> outward
    is SlideTransitionV2.Zoom -> outward
    is SlideTransitionV2.Iris -> direction == IrisDirection.Out
    else -> false
}

/**
 * Produces a `Storyboard.sceneZIndex` lambda implementing the exact stacking rule of [transition]
 * between [fromSceneIndex] (`A`) and [toSceneIndex] (`B`) regardless of navigation direction.
 */
fun sceneZIndexForTransition(
    transition: SlideTransitionV2,
    fromSceneIndex: Int,
    toSceneIndex: Int,
    reducedMotion: Boolean = false,
): (Storyboard.Index) -> Float {
    val outgoingOnTop = !reducedMotion && transition.stacksOutgoingAboveIncoming()
    return { index ->
        when (index.sceneIndex) {
            fromSceneIndex -> if (outgoingOnTop) 1f else 0f
            toSceneIndex -> if (outgoingOnTop) 0f else 1f
            else -> if (index.sceneIndex < toSceneIndex) 0f else 1f
        }
    }
}

/**
 * Pure canonical compositor evaluating all 9 [SlideTransitionV2] modes on `(A, B, p)`.
 */
fun composeSlideTransition(
    transition: SlideTransitionV2,
    canonicalProgress: Float,
    stageSize: Size = Size(1920f, 1080f),
    reducedMotion: Boolean = false,
): SlideTransitionComposition {
    val p = canonicalProgress.coerceIn(0f, 1f)
    if (reducedMotion && transition !is SlideTransitionV2.None && transition !is SlideTransitionV2.FadeThroughColor) {
        return composeDissolve(p, CurveV2.EaseInOut)
    }

    return when (transition) {
        SlideTransitionV2.None -> {
            val showB = p >= 0.5f
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(SlideSlot.OutgoingA, zIndex = 0f, visible = !showB, layer = if (!showB) LayerState.Identity else LayerState.Hidden),
                slideB = SlideLayerComposition(SlideSlot.IncomingB, zIndex = 1f, visible = showB, layer = if (showB) LayerState.Identity else LayerState.Hidden),
            )
        }

        is SlideTransitionV2.Dissolve -> composeDissolve(p, transition.curve)

        is SlideTransitionV2.Push -> {
            // A curve that passes its end (a spring) must not carry the slides past the stage edges:
            // that would open a gap where neither the arriving slide nor its neighbour draws.
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            val shift = fullStageShift(transition.direction, stageSize)
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 0f,
                    visible = p < 1f,
                    layer = LayerState(
                        alpha = if (p < 1f) 1f else 0f,
                        translationX = shift.x * e,
                        translationY = shift.y * e,
                    ),
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 1f,
                    visible = p > 0f,
                    layer = LayerState(
                        alpha = if (p > 0f) 1f else 0f,
                        translationX = -shift.x * (1f - e),
                        translationY = -shift.y * (1f - e),
                    ),
                ),
            )
        }

        is SlideTransitionV2.Slide -> {
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            val shift = fullStageShift(transition.direction, stageSize)
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 0f,
                    visible = p < 1f,
                    layer = if (p < 1f) LayerState.Identity else LayerState.Hidden,
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 1f,
                    visible = p > 0f,
                    layer = LayerState(
                        alpha = if (p > 0f) 1f else 0f,
                        translationX = -shift.x * (1f - e),
                        translationY = -shift.y * (1f - e),
                    ),
                ),
            )
        }

        is SlideTransitionV2.Reveal -> {
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            val shift = fullStageShift(transition.direction, stageSize)
            // B sits statically below A; A slides off in `direction` revealing B underneath.
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 1f,
                    visible = p < 1f,
                    layer = LayerState(
                        alpha = if (p < 1f) 1f else 0f,
                        translationX = shift.x * e,
                        translationY = shift.y * e,
                    ),
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 0f,
                    visible = p > 0f,
                    layer = if (p > 0f) LayerState.Identity else LayerState.Hidden,
                ),
            )
        }

        is SlideTransitionV2.Wipe -> {
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 0f,
                    visible = p < 1f,
                    layer = if (p < 1f) LayerState.Identity else LayerState.Hidden,
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 1f,
                    visible = p > 0f,
                    layer = when {
                        p <= 0f -> LayerState.Hidden
                        p >= 1f -> LayerState.Identity
                        else -> LayerState(alpha = 1f, clip = wipeClip(transition, e))
                    },
                ),
            )
        }

        is SlideTransitionV2.Iris -> {
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            when (transition.direction) {
                IrisDirection.In -> SlideTransitionComposition(
                    canonicalProgress = p,
                    slideA = SlideLayerComposition(
                        slot = SlideSlot.OutgoingA,
                        zIndex = 0f,
                        visible = p < 1f,
                        layer = if (p < 1f) LayerState.Identity else LayerState.Hidden,
                    ),
                    slideB = SlideLayerComposition(
                        slot = SlideSlot.IncomingB,
                        zIndex = 1f,
                        visible = p > 0f,
                        layer = when {
                            p <= 0f -> LayerState.Hidden
                            p >= 1f -> LayerState.Identity
                            else -> LayerState(
                                alpha = 1f,
                                clip = EffectClip.Iris(center = transition.center, radiusFraction = e, keepInside = true),
                            )
                        },
                    ),
                )

                IrisDirection.Out -> SlideTransitionComposition(
                    canonicalProgress = p,
                    // Iris Out: B sits below A; A shrinks inside a closing circular iris revealing B.
                    slideA = SlideLayerComposition(
                        slot = SlideSlot.OutgoingA,
                        zIndex = 1f,
                        visible = p < 1f,
                        layer = when {
                            p <= 0f -> LayerState.Identity
                            p >= 1f -> LayerState.Hidden
                            else -> LayerState(
                                alpha = 1f,
                                clip = EffectClip.Iris(center = transition.center, radiusFraction = 1f - e, keepInside = true),
                            )
                        },
                    ),
                    slideB = SlideLayerComposition(
                        slot = SlideSlot.IncomingB,
                        zIndex = 0f,
                        visible = p > 0f,
                        layer = if (p > 0f) LayerState.Identity else LayerState.Hidden,
                    ),
                )
            }
        }

        is SlideTransitionV2.Split -> {
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 0f,
                    visible = p < 1f,
                    layer = if (p < 1f) LayerState.Identity else LayerState.Hidden,
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 1f,
                    visible = p > 0f,
                    layer = when {
                        p <= 0f -> LayerState.Hidden
                        p >= 1f -> LayerState.Identity
                        // Closing in keeps B outside a shrinking band of A around the seam.
                        else -> LayerState(
                            alpha = 1f,
                            clip = EffectClip.Mask(
                                shape = MaskShape.Split,
                                fraction = if (transition.outward) e else 1f - e,
                                vertical = transition.vertical,
                                keepInside = transition.outward,
                            ),
                        )
                    },
                ),
            )
        }

        is SlideTransitionV2.Scale -> composeScale(transition, p)

        is SlideTransitionV2.Flip -> composeFlip(transition, p, stageSize)

        is SlideTransitionV2.Zoom -> composeZoom(transition, p, stageSize)

        is SlideTransitionV2.Cube -> composeCube(transition, p, stageSize)

        is SlideTransitionV2.FadeThroughColor -> {
            val veilColor = transition.opaqueColor
            val (showA, showB, veilAlpha) = when {
                p < 0.5f -> {
                    val halfE = transition.curve.sample((p * 2f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
                    Triple(true, false, halfE)
                }
                p == 0.5f -> Triple(false, false, 1f)
                else -> {
                    val halfE = transition.curve.sample(((p - 0.5f) * 2f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
                    Triple(false, true, 1f - halfE)
                }
            }
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 0f,
                    visible = showA,
                    layer = if (showA) LayerState.Identity else LayerState.Hidden,
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 1f,
                    visible = showB,
                    layer = if (showB) LayerState.Identity else LayerState.Hidden,
                ),
                veil = if (veilAlpha > 0f) SlideColorVeil(color = veilColor, alpha = veilAlpha) else null,
            )
        }

        is SlideTransitionV2.MagicMove -> {
            val e = transition.curve.sample(p).coerceIn(0f, 1f)
            val exitAlpha = if (p <= 0f) {
                1f
            } else if (p >= 0.45f) {
                0f
            } else {
                1f - transition.curve.sample((p / 0.45f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
            }
            val enterAlpha = if (p <= 0.35f) {
                0f
            } else if (p >= 1f) {
                1f
            } else {
                transition.curve.sample(((p - 0.35f) / 0.65f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
            }
            SlideTransitionComposition(
                canonicalProgress = p,
                slideA = SlideLayerComposition(
                    slot = SlideSlot.OutgoingA,
                    zIndex = 0f,
                    visible = exitAlpha > 0f,
                    layer = LayerState(alpha = exitAlpha),
                ),
                slideB = SlideLayerComposition(
                    slot = SlideSlot.IncomingB,
                    zIndex = 1f,
                    visible = enterAlpha > 0f,
                    layer = LayerState(alpha = enterAlpha),
                ),
                magicMove = MagicMoveHostState(
                    backgroundAAlpha = if (p < 1f) 1f else 0f,
                    backgroundBAlpha = e,
                    overlayProgress = e,
                ),
            )
        }
    }
}

/**
 * Camera distance for the 3D slide transitions, in the graphics layer's units (72 px each, as on
 * Android): 1.5 stage widths away, close enough for visible depth and far enough that the near edge
 * never reaches the camera.
 */
private fun slideCameraDistance(stageSize: Size): Float = 1.5f * maxOf(stageSize.width, stageSize.height) / 72f

private fun composeFlip(transition: SlideTransitionV2.Flip, p: Float, stageSize: Size): SlideTransitionComposition {
    val e = transition.curve.sample(p).coerceIn(0f, 1f)
    val signs = transition.direction.axisSigns()
    val horizontal = signs.x != 0f || signs.y == 0f
    // Leftward travel turns the right edge towards the viewer: a negative turn about y; upward
    // travel turns the bottom edge towards the viewer: a positive turn about x.
    val sign = if (horizontal) (if (signs.x > 0f) 1f else -1f) else (if (signs.y < 0f) 1f else -1f)
    val angle = 180f * e
    val camera = slideCameraDistance(stageSize)
    fun turned(deg: Float) = if (horizontal) LayerState(rotationY = deg, cameraDistance = camera) else LayerState(rotationX = deg, cameraDistance = camera)
    // Each slide shows only while it faces the viewer: A for the first half, B for the second.
    val showA = p < 1f && angle < 90f
    val showB = p > 0f && angle >= 90f
    return SlideTransitionComposition(
        canonicalProgress = p,
        slideA = SlideLayerComposition(SlideSlot.OutgoingA, zIndex = 0f, visible = showA, layer = if (showA) turned(sign * angle) else LayerState.Hidden),
        slideB = SlideLayerComposition(
            slot = SlideSlot.IncomingB,
            zIndex = 1f,
            visible = showB,
            layer = when {
                !showB -> LayerState.Hidden
                p >= 1f -> LayerState.Identity
                else -> turned(sign * (angle - 180f))
            },
        ),
    )
}

private fun composeCube(transition: SlideTransitionV2.Cube, p: Float, stageSize: Size): SlideTransitionComposition {
    val e = transition.curve.sample(p).coerceIn(0f, 1f)
    val shift = fullStageShift(transition.direction, stageSize)
    val signs = transition.direction.axisSigns()
    val horizontal = signs.x != 0f || signs.y == 0f
    val camera = slideCameraDistance(stageSize)
    // Each face pivots about the edge it shares with the other; that edge rides the push.
    return if (horizontal) {
        val leftward = signs.x <= 0f
        val sign = if (leftward) -1f else 1f
        SlideTransitionComposition(
            canonicalProgress = p,
            slideA = SlideLayerComposition(
                slot = SlideSlot.OutgoingA,
                zIndex = 0f,
                visible = p < 1f,
                layer = if (p >= 1f) {
                    LayerState.Hidden
                } else {
                    LayerState(
                        translationX = shift.x * e,
                        rotationY = sign * 90f * e,
                        transformOrigin = TransformOrigin(if (leftward) 1f else 0f, 0.5f),
                        cameraDistance = camera,
                    )
                },
            ),
            slideB = SlideLayerComposition(
                slot = SlideSlot.IncomingB,
                zIndex = 1f,
                visible = p > 0f,
                layer = when {
                    p <= 0f -> LayerState.Hidden
                    p >= 1f -> LayerState.Identity
                    else -> LayerState(
                        translationX = -shift.x * (1f - e),
                        rotationY = -sign * 90f * (1f - e),
                        transformOrigin = TransformOrigin(if (leftward) 0f else 1f, 0.5f),
                        cameraDistance = camera,
                    )
                },
            ),
        )
    } else {
        val upward = signs.y < 0f
        val sign = if (upward) 1f else -1f
        SlideTransitionComposition(
            canonicalProgress = p,
            slideA = SlideLayerComposition(
                slot = SlideSlot.OutgoingA,
                zIndex = 0f,
                visible = p < 1f,
                layer = if (p >= 1f) {
                    LayerState.Hidden
                } else {
                    LayerState(
                        translationY = shift.y * e,
                        rotationX = sign * 90f * e,
                        // Going up, A leaves by its top, so its bottom is the edge it shares with B.
                        transformOrigin = TransformOrigin(0.5f, if (upward) 1f else 0f),
                        cameraDistance = camera,
                    )
                },
            ),
            slideB = SlideLayerComposition(
                slot = SlideSlot.IncomingB,
                zIndex = 1f,
                visible = p > 0f,
                layer = when {
                    p <= 0f -> LayerState.Hidden
                    p >= 1f -> LayerState.Identity
                    else -> LayerState(
                        translationY = -shift.y * (1f - e),
                        rotationX = -sign * 90f * (1f - e),
                        transformOrigin = TransformOrigin(0.5f, if (upward) 0f else 1f),
                        cameraDistance = camera,
                    )
                },
            ),
        )
    }
}

/** Share of the stage the zoom flies through when it has no `via` thumbnail. */
private const val CENTRED_ZOOM_SHARE: Float = 0.2f

/** A stage-shaped rect in the middle of the stage, [CENTRED_ZOOM_SHARE] of its size. */
private fun centredZoomRect(stageSize: Size): androidx.compose.ui.geometry.Rect {
    val w = stageSize.width * CENTRED_ZOOM_SHARE
    val h = stageSize.height * CENTRED_ZOOM_SHARE
    val left = (stageSize.width - w) / 2f
    val top = (stageSize.height - h) / 2f
    return androidx.compose.ui.geometry.Rect(left, top, left + w, top + h)
}

private fun composeZoom(transition: SlideTransitionV2.Zoom, p: Float, stageSize: Size): SlideTransitionComposition {
    val r0 = transition.rect.takeIf { it.width > 0f && it.height > 0f } ?: centredZoomRect(stageSize)
    if (r0.width <= 0f || r0.height <= 0f) return composeDissolve(p, transition.curve)
    val e = transition.curve.sample(p).coerceIn(0f, 1f)
    val origin = TransformOrigin(0f, 0f)
    // The thumbnail's rect on screen: thumbnail-sized on the hub, the whole stage on the section.
    val t = if (transition.outward) 1f - e else e
    val left = r0.left * (1f - t)
    val top = r0.top * (1f - t)
    // Each axis on its own: a thumbnail stretched by an unequal scale shows the section stretched
    // the same way, so the flight starts on it exactly and ends on the stage.
    val width = r0.width + (stageSize.width - r0.width) * t
    val height = r0.height + (stageSize.height - r0.height) * t
    // The hub maps its thumbnail rect onto that rect; the section fills it.
    val hubScaleX = width / r0.width
    val hubScaleY = height / r0.height
    val hub = LayerState(
        scaleX = hubScaleX,
        scaleY = hubScaleY,
        translationX = left - r0.left * hubScaleX,
        translationY = top - r0.top * hubScaleY,
        transformOrigin = origin,
    )
    // The section fades over the thumbnail early on the way in, late on the way out.
    val sectionAlpha = (t / 0.4f).coerceIn(0f, 1f)
    val section = LayerState(
        alpha = sectionAlpha,
        scaleX = width / stageSize.width,
        scaleY = height / stageSize.height,
        translationX = left,
        translationY = top,
        transformOrigin = origin,
    )
    return if (!transition.outward) {
        SlideTransitionComposition(
            canonicalProgress = p,
            slideA = SlideLayerComposition(SlideSlot.OutgoingA, zIndex = 0f, visible = p < 1f, layer = if (p < 1f) hub else LayerState.Hidden),
            slideB = SlideLayerComposition(
                slot = SlideSlot.IncomingB,
                zIndex = 1f,
                visible = p > 0f,
                layer = when {
                    p <= 0f -> LayerState.Hidden
                    p >= 1f -> LayerState.Identity
                    else -> section
                },
            ),
        )
    } else {
        SlideTransitionComposition(
            canonicalProgress = p,
            slideA = SlideLayerComposition(
                slot = SlideSlot.OutgoingA,
                zIndex = 1f,
                visible = p < 1f,
                layer = when {
                    p <= 0f -> LayerState.Identity
                    p >= 1f -> LayerState.Hidden
                    else -> section
                },
            ),
            slideB = SlideLayerComposition(SlideSlot.IncomingB, zIndex = 0f, visible = p > 0f, layer = if (p >= 1f) LayerState.Identity else hub),
        )
    }
}

private fun composeScale(transition: SlideTransitionV2.Scale, p: Float): SlideTransitionComposition {
    val e = transition.curve.sample(p).coerceIn(0f, 1f)
    val origin = TransformOrigin(transition.center.x.coerceIn(0f, 1f), transition.center.y.coerceIn(0f, 1f))
    val small = transition.startScale.coerceIn(0.01f, 1f)
    // The moving slide fades over the first part of its scale so it never pops in or out at a point.
    val fade = (if (transition.outward) 1f - e else e).let { (it / 0.6f).coerceIn(0f, 1f) }
    return if (!transition.outward) {
        val scale = small + (1f - small) * e
        SlideTransitionComposition(
            canonicalProgress = p,
            slideA = SlideLayerComposition(SlideSlot.OutgoingA, zIndex = 0f, visible = p < 1f, layer = if (p < 1f) LayerState.Identity else LayerState.Hidden),
            slideB = SlideLayerComposition(
                slot = SlideSlot.IncomingB,
                zIndex = 1f,
                visible = p > 0f,
                layer = when {
                    p <= 0f -> LayerState.Hidden
                    p >= 1f -> LayerState.Identity
                    else -> LayerState(alpha = fade, scaleX = scale, scaleY = scale, transformOrigin = origin)
                },
            ),
        )
    } else {
        val scale = 1f - (1f - small) * e
        SlideTransitionComposition(
            canonicalProgress = p,
            slideA = SlideLayerComposition(
                slot = SlideSlot.OutgoingA,
                zIndex = 1f,
                visible = p < 1f,
                layer = when {
                    p <= 0f -> LayerState.Identity
                    p >= 1f -> LayerState.Hidden
                    else -> LayerState(alpha = fade, scaleX = scale, scaleY = scale, transformOrigin = origin)
                },
            ),
            slideB = SlideLayerComposition(SlideSlot.IncomingB, zIndex = 0f, visible = p > 0f, layer = if (p > 0f) LayerState.Identity else LayerState.Hidden),
        )
    }
}

private fun wipeClip(transition: SlideTransitionV2.Wipe, e: Float): EffectClip {
    val shape = transition.shape ?: return EffectClip.Wipe(direction = transition.direction, revealFraction = e, isExit = false)
    val signs = transition.direction.axisSigns()
    return EffectClip.Mask(
        shape = shape,
        fraction = e,
        center = transition.center,
        vertical = signs.x != 0f,
        reverse = if (signs.x != 0f) signs.x < 0f else signs.y < 0f,
        count = transition.count,
    )
}

private fun composeDissolve(p: Float, curve: CurveV2): SlideTransitionComposition {
    val e = curve.sample(p).coerceIn(0f, 1f)
    return SlideTransitionComposition(
        canonicalProgress = p,
        slideA = SlideLayerComposition(
            slot = SlideSlot.OutgoingA,
            zIndex = 0f,
            visible = p < 1f,
            // Hold A opaque beneath B while B fades in so identical backgrounds never dip in luminance.
            layer = if (p < 1f) LayerState.Identity else LayerState.Hidden,
        ),
        slideB = SlideLayerComposition(
            slot = SlideSlot.IncomingB,
            zIndex = 1f,
            visible = p > 0f,
            layer = when {
                p <= 0f -> LayerState.Hidden
                p >= 1f -> LayerState.Identity
                else -> LayerState(alpha = e)
            },
        ),
    )
}

private fun fullStageShift(direction: EffectDirection8, stageSize: Size): Offset {
    val signs = direction.axisSigns()
    return Offset(signs.x * stageSize.width, signs.y * stageSize.height)
}

/**
 * How far the slide that leaves reaches under the slide that arrives, in stage pixels. Two of them
 * also cover the shared pixel where the stage is shown at half its size.
 */
private const val SHARED_EDGE_OVERLAP_PX: Float = 2f

/**
 * The layer to draw the outgoing slide with. In a `push` or a `cube` the two slides share an edge.
 * Between whole pixels each slide covers only a part of the pixels on that edge, so what is behind the
 * stage would show through as a thin line. The outgoing slide is below, so it goes on a little under
 * the incoming one.
 */
internal fun SlideTransitionComposition.outgoingLayerToDraw(transition: SlideTransitionV2): LayerState {
    val layer = slideA.layer
    if (transition !is SlideTransitionV2.Push && transition !is SlideTransitionV2.Cube) return layer
    if (layer.translationX == 0f && layer.translationY == 0f) return layer
    return layer.copy(
        translationX = layer.translationX.closerToZero(SHARED_EDGE_OVERLAP_PX),
        translationY = layer.translationY.closerToZero(SHARED_EDGE_OVERLAP_PX),
    )
}

private fun Float.closerToZero(by: Float): Float = if (this > 0f) (this - by).coerceAtLeast(0f) else (this + by).coerceAtMost(0f)

/**
 * Applies a [SlideLayerComposition]'s transform, alpha, and clip (`Wipe`/`Iris`) to a slide box. A slide
 * that is moved, turned or scaled is cut at its own edges, as the stage cuts it at rest.
 */
fun Modifier.slideLayerTransform(layer: LayerState): Modifier =
    if (layer.isIdentity) this else slideLayerTransform { layer }

/**
 * Deferred [slideLayerTransform] that evaluates [layer] strictly inside `graphicsLayer` and
 * `drawWithContent` so per-frame transition ticks never recompose the slide subtree.
 */
fun Modifier.slideLayerTransform(layer: () -> LayerState): Modifier = this
    .drawWithContent {
        val state = layer()
        val clip = state.clip.restBounds
        if (clip != null) {
            clipRect(
                left = -clip.padLeft,
                top = -clip.padTop,
                right = size.width + clip.padRight,
                bottom = size.height + clip.padBottom,
            ) {
                this@drawWithContent.drawContent()
            }
        } else {
            drawContent()
        }
    }
    .graphicsLayer {
        val state = layer()
        val clampedAlpha = state.alpha.coerceIn(0f, 1f)
        alpha = clampedAlpha
        translationX = state.translationX
        translationY = state.translationY
        scaleX = state.scaleX
        scaleY = state.scaleY
        transformOrigin = state.transformOrigin
        rotationZ = state.rotationZ
        rotationX = state.rotationX
        rotationY = state.rotationY
        cameraDistance = if (state.cameraDistance > 0f) state.cameraDistance else DefaultCameraDistance
        // At rest the stage does this, and a second clip would make the edge of a scaled stage softer.
        clip = !state.isIdentity
        compositingStrategy = if (clampedAlpha < 1f || state.clip != EffectClip.None) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
    }
    .drawWithContent {
        val state = layer()
        when (val clip = state.clip) {
            EffectClip.None, is EffectClip.RestBounds -> drawContent()
            is EffectClip.Wipe -> {
                val path = LayerEffects.buildWipeClipPath(size, clip)
                clipPath(path) {
                    this@drawWithContent.drawContent()
                }
            }
            is EffectClip.Iris -> {
                val path = LayerEffects.buildIrisClipPath(size, clip)
                clipPath(path) {
                    this@drawWithContent.drawContent()
                }
            }
            is EffectClip.Mask -> {
                clipPath(LayerEffects.buildMaskClipPath(size, clip)) {
                    this@drawWithContent.drawContent()
                }
            }
            is EffectClip.Combined -> drawContentInside(clip.shapes, overflowPx = 0f, reachPx = 0f)
        }
    }

/** Clips to the untransformed layout box grown by [clip]'s padding (applied outside the layer). */
fun Modifier.restBoundsClip(clip: EffectClip.RestBounds): Modifier = this.drawWithContent {
    clipRect(
        left = -clip.padLeft,
        top = -clip.padTop,
        right = size.width + clip.padRight,
        bottom = size.height + clip.padBottom,
    ) {
        this@drawWithContent.drawContent()
    }
}
