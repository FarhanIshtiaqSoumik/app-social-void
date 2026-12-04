package com.socialvoid.app.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Design tokens (PRD §7.1). */
object SvColors {
    val Red = Color(0xFFE53935)
    val RedPressed = Color(0xFFC62828)
    val White = Color(0xFFFFFFFF)
    val Surface = Color(0xFFF5F5F5)
    val Text = Color(0xFF111111)
    val DarkSurface = Color(0xFF1C1C1E)
    val Black = Color(0xFF000000)
    val Grey = Color(0xFF8E8E93)
    val Separator = Color(0x1F3C3C43)
    val Success = Color(0xFF34C759)
    val Warning = Color(0xFFFF9F0A)
    val Online = Color(0xFF30D158)
}

@Immutable
data class SvExtraColors(
    val card: Color,
    val separator: Color,
    val secondaryText: Color,
    val bubbleOutgoing: Color,
    val bubbleIncoming: Color,
    val onBubbleOutgoing: Color,
    val onBubbleIncoming: Color,
    val skeleton: Color,
)

val LocalSvColors = staticCompositionLocalOf {
    SvExtraColors(SvColors.White, SvColors.Separator, SvColors.Grey, SvColors.Red, SvColors.Surface, SvColors.White, SvColors.Text, Color(0xFFE9E9EB))
}

private val LightScheme: ColorScheme = lightColorScheme(
    primary = SvColors.Red,
    onPrimary = SvColors.White,
    primaryContainer = Color(0xFFFFDAD6),
    onPrimaryContainer = Color(0xFF410002),
    secondary = SvColors.Text,
    onSecondary = SvColors.White,
    background = SvColors.Surface,
    onBackground = SvColors.Text,
    surface = SvColors.White,
    onSurface = SvColors.Text,
    surfaceVariant = SvColors.Surface,
    onSurfaceVariant = Color(0xFF5C5C61),
    surfaceContainer = SvColors.White,
    surfaceContainerHigh = SvColors.White,
    surfaceContainerLow = SvColors.Surface,
    outline = Color(0xFFD1D1D6),
    outlineVariant = Color(0xFFE5E5EA),
    error = SvColors.RedPressed,
)

private val DarkScheme: ColorScheme = darkColorScheme(
    primary = SvColors.Red,
    onPrimary = SvColors.White,
    primaryContainer = Color(0xFF5C1111),
    onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = SvColors.White,
    onSecondary = SvColors.Black,
    background = SvColors.Black,
    onBackground = SvColors.White,
    surface = SvColors.DarkSurface,
    onSurface = SvColors.White,
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFFAEAEB2),
    surfaceContainer = SvColors.DarkSurface,
    surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerLow = SvColors.Black,
    outline = Color(0xFF3A3A3C),
    outlineVariant = Color(0xFF2C2C2E),
    error = Color(0xFFFF6B60),
)

private val base = FontFamily.Default

val SvTypography = Typography(
    displaySmall = TextStyle(fontFamily = base, fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontFamily = base, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.4).sp),
    headlineMedium = TextStyle(fontFamily = base, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontFamily = base, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = base, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = base, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = base, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = base, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = base, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = base, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = base, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = base, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = base, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
)

val SvShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun SocialVoidTheme(themePreference: String = "system", content: @Composable () -> Unit) {
    val dark = when (themePreference) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val extra = if (dark) {
        SvExtraColors(
            card = SvColors.DarkSurface, separator = Color(0xFF38383A), secondaryText = Color(0xFF98989F),
            bubbleOutgoing = SvColors.Red, bubbleIncoming = Color(0xFF2C2C2E), onBubbleOutgoing = SvColors.White,
            onBubbleIncoming = SvColors.White, skeleton = Color(0xFF2C2C2E),
        )
    } else {
        SvExtraColors(
            card = SvColors.White, separator = Color(0xFFE5E5EA), secondaryText = Color(0xFF6E6E73),
            bubbleOutgoing = SvColors.Red, bubbleIncoming = Color(0xFFEDEDF0), onBubbleOutgoing = SvColors.White,
            onBubbleIncoming = SvColors.Text, skeleton = Color(0xFFE9E9EB),
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalSvColors provides extra) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, typography = SvTypography, shapes = SvShapes, content = content)
    }
}

object Sv {
    val colors: SvExtraColors @Composable get() = LocalSvColors.current
}
