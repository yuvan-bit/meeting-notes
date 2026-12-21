package com.meetingnotes.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val PaperColors = lightColorScheme(
    primary = Color(0xFF163C35),
    onPrimary = Color(0xFFFFFCF6),
    primaryContainer = Color(0xFFDCE8DD),
    onPrimaryContainer = Color(0xFF12342D),
    inversePrimary = Color(0xFFB5D0BE),
    secondary = Color(0xFF83543D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF1E1D6),
    onSecondaryContainer = Color(0xFF4B2D20),
    tertiary = Color(0xFF78612F),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF0E4C8),
    onTertiaryContainer = Color(0xFF453311),
    background = Color(0xFFF6F2E8),
    onBackground = Color(0xFF202923),
    surface = Color(0xFFFFFDF8),
    onSurface = Color(0xFF202923),
    surfaceVariant = Color(0xFFE9E5DC),
    onSurfaceVariant = Color(0xFF4F5A53),
    surfaceTint = Color(0xFF163C35),
    inverseSurface = Color(0xFF2D342F),
    inverseOnSurface = Color(0xFFF1F0E9),
    outline = Color(0xFF777D74),
    outlineVariant = Color(0xFFD8D3C8),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF7DEDA),
    onErrorContainer = Color(0xFF601410),
    scrim = Color(0x99000000),
)

private val ForestColors = darkColorScheme(
    primary = Color(0xFFB5D0BE),
    onPrimary = Color(0xFF17382F),
    primaryContainer = Color(0xFF2B5140),
    onPrimaryContainer = Color(0xFFDCE8DD),
    inversePrimary = Color(0xFF163C35),
    secondary = Color(0xFFE7BCA2),
    onSecondary = Color(0xFF4B2D20),
    secondaryContainer = Color(0xFF684331),
    onSecondaryContainer = Color(0xFFF1E1D6),
    tertiary = Color(0xFFE0C78D),
    onTertiary = Color(0xFF453311),
    tertiaryContainer = Color(0xFF5B4923),
    onTertiaryContainer = Color(0xFFF0E4C8),
    background = Color(0xFF121B18),
    onBackground = Color(0xFFE4E9E2),
    surface = Color(0xFF1B2621),
    onSurface = Color(0xFFE4E9E2),
    surfaceVariant = Color(0xFF29362F),
    onSurfaceVariant = Color(0xFFC8D1C7),
    surfaceTint = Color(0xFFB5D0BE),
    inverseSurface = Color(0xFFE4E9E2),
    inverseOnSurface = Color(0xFF2D342F),
    outline = Color(0xFF89968C),
    outlineVariant = Color(0xFF414D45),
    error = Color(0xFFFFB4A9),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF61251F),
    onErrorContainer = Color(0xFFFFDAD4),
    scrim = Color(0x99000000),
)

private val CutawayPaperColors = lightColorScheme(
    primary = Color(0xFF9E341A),
    onPrimary = Color(0xFFFAF8F1),
    primaryContainer = Color(0xFFF5D3C9),
    onPrimaryContainer = Color(0xFF3A180E),
    inversePrimary = Color(0xFFFFB59F),
    secondary = Color(0xFF2A746B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5EAE5),
    onSecondaryContainer = Color(0xFF102D28),
    tertiary = Color(0xFF755B18),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF3E4B8),
    onTertiaryContainer = Color(0xFF302300),
    background = Color(0xFFF3F0E7),
    onBackground = Color(0xFF141412),
    surface = Color(0xFFFAF8F1),
    onSurface = Color(0xFF141412),
    surfaceVariant = Color(0xFFECE8DB),
    onSurfaceVariant = Color(0xFF47453F),
    surfaceTint = Color(0xFFE4572E),
    inverseSurface = Color(0xFF23231E),
    inverseOnSurface = Color(0xFFF1EEE4),
    outline = Color(0xFF77746B),
    outlineVariant = Color(0xFFC4C0B2),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF7DEDA),
    onErrorContainer = Color(0xFF601410),
    scrim = Color(0x99000000),
)

private val CutawayDarkColors = darkColorScheme(
    primary = Color(0xFFF2C230),
    onPrimary = Color(0xFF141412),
    primaryContainer = Color(0xFF51421A),
    onPrimaryContainer = Color(0xFFFFF0B5),
    inversePrimary = Color(0xFF735C16),
    secondary = Color(0xFF74C9BC),
    onSecondary = Color(0xFF062F29),
    secondaryContainer = Color(0xFF1B5148),
    onSecondaryContainer = Color(0xFFB7E9E1),
    tertiary = Color(0xFFF2A18A),
    onTertiary = Color(0xFF471B0F),
    tertiaryContainer = Color(0xFF663321),
    onTertiaryContainer = Color(0xFFFFDBCF),
    background = Color(0xFF23231E),
    onBackground = Color(0xFFF1EEE4),
    surface = Color(0xFF2C2C26),
    onSurface = Color(0xFFF1EEE4),
    surfaceVariant = Color(0xFF3A3A33),
    onSurfaceVariant = Color(0xFFCCC8BC),
    surfaceTint = Color(0xFFF2C230),
    inverseSurface = Color(0xFFF1EEE4),
    inverseOnSurface = Color(0xFF23231E),
    outline = Color(0xFFAAA69A),
    outlineVariant = Color(0xFF5E5A50),
    error = Color(0xFFFFB4A9),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF61251F),
    onErrorContainer = Color(0xFFFFDAD4),
    scrim = Color(0x99000000),
)

private val ReadingTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Medium,
            letterSpacing = (-0.4).sp,
        ),
        displayMedium = displayMedium.copy(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Medium,
            letterSpacing = (-0.25).sp,
        ),
        displaySmall = displaySmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium),
        headlineLarge = headlineLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        headlineMedium = headlineMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        headlineSmall = headlineSmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
        bodySmall = bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
        labelSmall = labelSmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

private val QuietShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val CutawayTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black),
        displayMedium = displayMedium.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black),
        displaySmall = displaySmall.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold),
        headlineLarge = headlineLarge.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black),
        headlineMedium = headlineMedium.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold),
        headlineSmall = headlineSmall.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontFamily = FontFamily.Serif, fontSize = 16.sp, lineHeight = 25.sp),
        bodyMedium = bodyMedium.copy(fontFamily = FontFamily.Serif, fontSize = 15.sp, lineHeight = 23.sp),
        bodySmall = bodySmall.copy(fontFamily = FontFamily.Serif, fontSize = 13.sp, lineHeight = 20.sp),
        labelLarge = labelLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium),
        labelMedium = labelMedium.copy(fontFamily = FontFamily.Monospace),
        labelSmall = labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp),
    )
}

private val CutawayShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp),
)

val LocalCutawayUi = staticCompositionLocalOf { false }

/** Applies hard edges in Cutaway while preserving each component's current shape otherwise. */
@Composable
fun AdaptiveShape(shape: Shape): Shape = if (LocalCutawayUi.current) RectangleShape else shape

@Composable
fun MeetingTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    cutaway: Boolean = false,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalCutawayUi provides cutaway) {
        MaterialTheme(
            colorScheme = when {
                cutaway && darkTheme -> CutawayDarkColors
                cutaway -> CutawayPaperColors
                darkTheme -> ForestColors
                else -> PaperColors
            },
            typography = if (cutaway) CutawayTypography else ReadingTypography,
            shapes = if (cutaway) CutawayShapes else QuietShapes,
            content = content,
        )
    }
}
