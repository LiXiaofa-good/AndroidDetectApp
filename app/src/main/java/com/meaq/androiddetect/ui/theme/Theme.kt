package com.meaq.androiddetect.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// 品牌色：农业智能检测 —— 深绿为主，白/浅灰为底
private val GreenPrimary = Color(0xFF1B5E20)
private val GreenLight = Color(0xFF4C8C4A)
private val GreenContainerLight = Color(0xFFA5D6A7)
private val GreenDark = Color(0xFF81C784)
private val SurfaceLight = Color(0xFFFAFAF8)
private val SurfaceVariantLight = Color(0xFFEEF2EC)
private val SurfaceDark = Color(0xFF1A1C1A)
private val SurfaceVariantDark = Color(0xFF2C302C)

private val LightColors = lightColorScheme(
    primary = GreenPrimary,
    onPrimary = Color.White,
    primaryContainer = GreenContainerLight,
    onPrimaryContainer = Color(0xFF072106),
    secondary = Color(0xFF52634F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5E8D0),
    onSecondaryContainer = Color(0xFF101F10),
    tertiary = Color(0xFF38656A),
    background = SurfaceLight,
    onBackground = Color(0xFF191C19),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF191C19),
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = Color(0xFF414941),
    outline = Color(0xFF717970),
    error = Color(0xFFBA1A1A),
    onError = Color.White
)

private val DarkColors = darkColorScheme(
    primary = GreenDark,
    onPrimary = Color(0xFF0A390D),
    primaryContainer = Color(0xFF255427),
    onPrimaryContainer = Color(0xFFA5D6A7),
    secondary = Color(0xFFB9CCB4),
    onSecondary = Color(0xFF253423),
    secondaryContainer = Color(0xFF3B4B38),
    onSecondaryContainer = Color(0xFFD5E8D0),
    tertiary = Color(0xFFA1CED4),
    background = SurfaceDark,
    onBackground = Color(0xFFE2E3DE),
    surface = Color(0xFF1E211E),
    onSurface = Color(0xFFE2E3DE),
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = Color(0xFFBFC9BB),
    outline = Color(0xFF8A9385),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005)
)

@Composable
fun AndroidDetectTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme) DarkColors else LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        val activity = LocalContext.current as? Activity
        SideEffect {
            activity?.window?.let { w ->
                WindowCompat.getInsetsController(w, view).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
        }
    }
    MaterialTheme(
        colorScheme = colors,
        content = content
    )
}