package com.enoogo.materiallong.ui.common.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Light = lightColorScheme(
    primary = Color(0xFF5244AE), onPrimary = Color.White,
    primaryContainer = Color(0xFFE6DFFF), onPrimaryContainer = Color(0xFF20105C),
    secondary = Color(0xFF595674), secondaryContainer = Color(0xFFE4E0FA),
    onSecondaryContainer = Color(0xFF1D1A33),
    tertiary = Color(0xFF006B58), tertiaryContainer = Color(0xFF89F6D6),
    onTertiaryContainer = Color(0xFF00211A),
    surface = Color(0xFFFCF8FF), background = Color(0xFFFCF8FF),
    surfaceContainerLow = Color(0xFFF6F2FC), surfaceContainer = Color(0xFFF0ECF7),
    surfaceContainerHigh = Color(0xFFEAE6F2), surfaceTint = Color(0xFF5244AE)
)

private val Dark = darkColorScheme(
    primary = Color(0xFFC9BEFF), onPrimary = Color(0xFF30227F),
    primaryContainer = Color(0xFF423598), onPrimaryContainer = Color(0xFFE6DFFF),
    secondary = Color(0xFFC9C3E5), secondaryContainer = Color(0xFF443F5B),
    onSecondaryContainer = Color(0xFFE4E0FA),
    tertiary = Color(0xFF70D9BB), tertiaryContainer = Color(0xFF005142),
    onTertiaryContainer = Color(0xFF89F6D6),
    surface = Color(0xFF141318), background = Color(0xFF141318),
    surfaceContainerLow = Color(0xFF1D1B22), surfaceContainer = Color(0xFF211F27),
    surfaceContainerHigh = Color(0xFF2C2932), surfaceTint = Color(0xFFC9BEFF)
)

@Composable
fun MaterialLongTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= 31) {
        if (darkTheme) dynamicDarkColorScheme(LocalContext.current)
        else dynamicLightColorScheme(LocalContext.current)
    } else if (darkTheme) Dark else Light
    MaterialTheme(colorScheme = scheme, typography = Typography(), shapes = Shapes(), content = content)
}
