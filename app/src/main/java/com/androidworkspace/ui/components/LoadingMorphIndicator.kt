package com.androidworkspace.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.androidworkspace.ui.theme.LocalReducedMotion

private val MorphEasing = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)

/**
 * Material 3 Expressive Loading Indicator that animates organic shape morphing
 * between squircle and circle geometry with subtle breathing scale and rotation.
 */
@Composable
fun LoadingMorphIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    contentDescription: String? = "Loading"
) {
    val reducedMotion = LocalReducedMotion.current

    val rotationState: State<Float>
    val morphFactorState: State<Float>
    val breathScaleState: State<Float>

    if (reducedMotion) {
        rotationState = remember { mutableFloatStateOf(0f) }
        morphFactorState = remember { mutableFloatStateOf(0.35f) }
        breathScaleState = remember { mutableFloatStateOf(1f) }
    } else {
        val transition = rememberInfiniteTransition(label = "MorphTransition")

        rotationState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "RotationAnim"
        )

        morphFactorState = transition.animateFloat(
            initialValue = 0.18f,
            targetValue = 0.50f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1100, easing = MorphEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "MorphAnim"
        )

        breathScaleState = transition.animateFloat(
            initialValue = 0.88f,
            targetValue = 1.04f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1100, easing = MorphEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "BreathScaleAnim"
        )
    }

    Box(
        modifier = modifier
            .size(size)
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val canvasWidth = this.size.width
            val canvasHeight = this.size.height
            val cornerRadius = canvasWidth * morphFactorState.value

            scale(breathScaleState.value) {
                rotate(rotationState.value) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset.Zero,
                        size = Size(canvasWidth, canvasHeight),
                        cornerRadius = CornerRadius(cornerRadius, cornerRadius)
                    )
                }
            }
        }
    }
}
