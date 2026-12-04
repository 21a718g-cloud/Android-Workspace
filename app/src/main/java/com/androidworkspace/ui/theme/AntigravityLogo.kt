package com.androidworkspace.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.androidworkspace.R

/**
 * Android Workspace brand symbol composable with dark surface styling.
 */
@Composable
fun AntigravityLogo(
    modifier: Modifier = Modifier,
    size: Dp = 76.dp,
    contentDescription: String? = null,
    isDark: Boolean = LocalIsDarkTheme.current
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(if (isDark) Color(0xFF14161B) else MaterialTheme.colorScheme.inverseSurface),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_agya_logo),
            contentDescription = contentDescription,
            modifier = Modifier.size(size * 0.78f)
        )
    }
}
