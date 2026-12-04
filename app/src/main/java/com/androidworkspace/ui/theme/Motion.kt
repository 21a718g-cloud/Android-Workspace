package com.androidworkspace.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Spring physics parameters and easing curves honoring Material 3 Expressive guidelines.
 */
object AgyMotion {
    // Standard Material Design 3 Expressive easing curves
    val EmphasizedEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)

    // Snappy bounce for incoming tokens and reactive elements
    private val QuickBounce = spring<Float>(
        dampingRatio = 0.70f,
        stiffness = Spring.StiffnessMedium
    )

    // Smooth container morphing for expanding cards and diff viewers
    private val CardMorph = spring<Float>(
        dampingRatio = 0.75f,
        stiffness = Spring.StiffnessMediumLow
    )

    // IntSize spring for animateContentSize container transitions
    private val CardMorphIntSize = spring<IntSize>(
        dampingRatio = 0.75f,
        stiffness = Spring.StiffnessMediumLow
    )

    // Gentle emphasized spring for bottom sheets and large container transformations
    private val EmphasizedMorph = spring<IntSize>(
        dampingRatio = 0.80f,
        stiffness = Spring.StiffnessLow
    )

    // Tactile squish on button press and chevron rotations
    private val ButtonSquish = spring<Float>(
        dampingRatio = 0.60f,
        stiffness = Spring.StiffnessHigh
    )

    // Subtle fade spec for contextual action chips and pop-in items
    private val SubtleFadeSpec = tween<Float>(
        durationMillis = 200,
        easing = FastOutSlowInEasing
    )

    // Smooth slide spec for directional transitions
    private val SlideSpec = tween<IntOffset>(
        durationMillis = 250,
        easing = FastOutSlowInEasing
    )

    fun <T> specOrSnap(spec: FiniteAnimationSpec<T>, reducedMotion: Boolean): FiniteAnimationSpec<T> =
        if (reducedMotion) snap() else spec

    @Composable
    fun quickBounce(): FiniteAnimationSpec<Float> =
        specOrSnap(QuickBounce, LocalReducedMotion.current)

    @Composable
    fun cardMorph(): FiniteAnimationSpec<Float> =
        specOrSnap(CardMorph, LocalReducedMotion.current)

    @Composable
    fun cardMorphIntSize(): FiniteAnimationSpec<IntSize> =
        specOrSnap(CardMorphIntSize, LocalReducedMotion.current)

    @Composable
    fun emphasizedMorph(): FiniteAnimationSpec<IntSize> =
        specOrSnap(EmphasizedMorph, LocalReducedMotion.current)

    @Composable
    fun buttonSquish(): FiniteAnimationSpec<Float> =
        specOrSnap(ButtonSquish, LocalReducedMotion.current)

    @Composable
    fun subtleFadeSpec(): FiniteAnimationSpec<Float> =
        specOrSnap(SubtleFadeSpec, LocalReducedMotion.current)

    @Composable
    fun slideSpec(): FiniteAnimationSpec<IntOffset> =
        specOrSnap(SlideSpec, LocalReducedMotion.current)
}
