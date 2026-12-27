package com.hinnka.mycamera.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val KameraDarkColorScheme = darkColorScheme(
    primary = DefaultAccentColor,
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF3A1F14),
    onPrimaryContainer = Color(0xFFFFDBCC),
    secondary = Color(0xFFE0C2B5),
    onSecondary = Color(0xFF2B1810),
    background = DarkBackground,
    surface = DarkSurface,
    surfaceVariant = DarkSurfaceVariant,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    onSurfaceVariant = TextSecondary,
)

@Composable
fun KameraTheme(
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity()
            if (activity != null) {
                WindowCompat.getInsetsController(activity.window, view).isAppearanceLightStatusBars = false
            }
            view.isForceDarkAllowed = false
        }
    }
    MaterialTheme(
        colorScheme = KameraDarkColorScheme,
        typography = M3Typography,
        shapes = M3Shapes,
        content = content,
    )
}

@Composable
fun PhotonCameraTheme(content: @Composable () -> Unit) = KameraTheme(content)

private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
