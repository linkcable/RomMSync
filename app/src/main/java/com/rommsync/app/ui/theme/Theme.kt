package com.rommsync.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.rommsync.app.data.prefs.ThemeMode

private val OledDark = darkColorScheme(
    primary = Periwinkle,
    onPrimary = Color(0xFF0A1440),
    primaryContainer = PeriwinkleDeep,
    onPrimaryContainer = Color(0xFFDCE3FF),
    secondary = Mint,
    onSecondary = Color(0xFF00201C),
    secondaryContainer = MintDeep,
    onSecondaryContainer = Color(0xFFC9FFF5),
    tertiary = StatusUploading,
    background = OledBlack,
    onBackground = Slate100,
    surface = OledBlack,
    onSurface = Slate100,
    surfaceVariant = Slate850,
    onSurfaceVariant = Slate300,
    surfaceContainerLowest = OledBlack,
    surfaceContainerLow = Slate950,
    surfaceContainer = Slate900,
    surfaceContainerHigh = Slate850,
    surfaceContainerHighest = Slate800,
    outline = Slate500,
    outlineVariant = Slate700,
    error = StatusError,
    onError = Color(0xFF3B0A0A),
    errorContainer = Color(0xFF4A1515),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val Light = lightColorScheme(
    primary = Color(0xFF3D5AD6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE3FF),
    onPrimaryContainer = Color(0xFF0A1A5C),
    secondary = Color(0xFF0F766E),
    secondaryContainer = Color(0xFFCCF5EE),
    background = Color(0xFFF7F8FB),
    surface = Color(0xFFF7F8FB),
    surfaceContainer = Color(0xFFEEF0F5),
    surfaceContainerHigh = Color(0xFFE6E9F0),
    surfaceContainerHighest = Color(0xFFDDE1EA),
    error = Color(0xFFB3261E),
)

@Composable
fun RomMSyncTheme(themeMode: ThemeMode = ThemeMode.DARK, dynamicColor: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val scheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context).toOled() else dynamicLightColorScheme(context)
        dark -> OledDark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
}

/** Keeps Material You accents but forces true-black surfaces. */
private fun ColorScheme.toOled() = copy(
    background = OledBlack, surface = OledBlack, surfaceContainerLowest = OledBlack,
    surfaceContainerLow = Slate950, surfaceContainer = Slate900,
    surfaceContainerHigh = Slate850, surfaceContainerHighest = Slate800,
)
