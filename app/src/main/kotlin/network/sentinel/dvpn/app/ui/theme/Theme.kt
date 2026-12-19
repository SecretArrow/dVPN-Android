package network.sentinel.dvpn.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Semantic status colors that the connection UI maps onto session states.
 * Kept outside [MaterialTheme] because Material 3 has no status slots, but
 * exposed via [LocalStatusColors] so screens never hardcode hex values.
 */
data class StatusColors(
    val connected: Color,
    val connectedContainer: Color,
    val connecting: Color,
    val warning: Color,
    val warningContainer: Color,
    val error: Color,
    val errorContainer: Color,
)

val LocalStatusColors = staticCompositionLocalOf {
    StatusColors(
        connected = StatusConnected,
        connectedContainer = StatusConnectedContainer,
        connecting = BluePrimary,
        warning = StatusWarning,
        warningContainer = StatusWarningContainer,
        error = StatusError,
        errorContainer = StatusErrorContainer,
    )
}

/** Extra rounded card corners: the connect card is the visual hero. */
val DvpnShapes = Shapes(
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
)

private val LightScheme: ColorScheme = lightColorScheme(
    primary = BluePrimary,
    onPrimary = BlueOnPrimary,
    primaryContainer = BluePrimaryContainer,
    onPrimaryContainer = BlueOnPrimaryContainer,
    secondary = BlueSecondary,
    onSecondary = Color.White,
    secondaryContainer = BlueSecondaryContainer,
    onSecondaryContainer = BlueOnSecondaryContainer,
    tertiary = BlueTertiary,
    onTertiary = Color.White,
    tertiaryContainer = BlueTertiaryContainer,
    onTertiaryContainer = BlueOnTertiaryContainer,
    error = StatusError,
    onError = Color.White,
    errorContainer = StatusErrorContainer,
    onErrorContainer = Color(0xFF410E0B),
)

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = BluePrimaryDark,
    onPrimary = BlueOnPrimaryDark,
    primaryContainer = BluePrimaryContainerDark,
    onPrimaryContainer = BlueOnPrimaryContainerDark,
    secondary = BlueSecondaryDark,
    onSecondary = BlueOnSecondaryDark,
    secondaryContainer = BlueSecondaryContainerDark,
    onSecondaryContainer = BlueOnSecondaryContainerDark,
    tertiary = BlueTertiaryDark,
    onTertiary = Color(0xFF00390F),
    tertiaryContainer = BlueTertiaryContainerDark,
    onTertiaryContainer = BlueOnTertiaryContainerDark,
    error = StatusErrorDark,
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = StatusErrorDark,
)

private val LightStatus = StatusColors(
    connected = StatusConnected,
    connectedContainer = StatusConnectedContainer,
    connecting = BluePrimary,
    warning = StatusWarning,
    warningContainer = StatusWarningContainer,
    error = StatusError,
    errorContainer = StatusErrorContainer,
)

private val DarkStatus = StatusColors(
    connected = StatusConnectedDark,
    connectedContainer = BlueTertiaryContainerDark,
    connecting = BluePrimaryDark,
    warning = StatusWarningDark,
    warningContainer = Color(0xFF4A3800),
    error = StatusErrorDark,
    errorContainer = Color(0xFF8C1D18),
)

/**
 * App theme: Material 3 with dynamic color on Android 12+ (the user's
 * wallpaper palette) and the brand blue scheme as fallback; full dark-theme
 * support. Session status colors are provided via [LocalStatusColors]
 * because they must stay recognizable even when dynamic color re-tints the
 * rest of the UI.
 */
@Composable
fun DvpnTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }
    val statusColors = if (darkTheme) DarkStatus else LightStatus

    CompositionLocalProvider(LocalStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = DvpnTypography,
            shapes = DvpnShapes,
            content = content,
        )
    }
}
