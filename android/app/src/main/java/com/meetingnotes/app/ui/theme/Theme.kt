package com.meetingnotes.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val PaperColors = lightColorScheme(
    primary = Color(0xFF245B4B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCEADF),
    onPrimaryContainer = Color(0xFF173D31),
    inversePrimary = Color(0xFFA0CFB6),
    secondary = Color(0xFF9A4E37),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF3DED5),
    onSecondaryContainer = Color(0xFF54261A),
    tertiary = Color(0xFF705A7B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFEDE1F2),
    onTertiaryContainer = Color(0xFF382542),
    background = Color(0xFFF3F0E8),
    onBackground = Color(0xFF202923),
    surface = Color(0xFFFFFCF6),
    onSurface = Color(0xFF202923),
    surfaceVariant = Color(0xFFE9E5DC),
    onSurfaceVariant = Color(0xFF5F675F),
    surfaceTint = Color(0xFF245B4B),
    inverseSurface = Color(0xFF2D342F),
    inverseOnSurface = Color(0xFFF1F0E9),
    outline = Color(0xFF858B82),
    outlineVariant = Color(0xFFD6D2C8),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF7DEDA),
    onErrorContainer = Color(0xFF601410),
    scrim = Color(0x99000000),
)

private val ForestColors = darkColorScheme(
    primary = Color(0xFFA0CFB6),
    onPrimary = Color(0xFF173D31),
    primaryContainer = Color(0xFF2B5040),
    onPrimaryContainer = Color(0xFFDCEADF),
    inversePrimary = Color(0xFF245B4B),
    secondary = Color(0xFFFFB59A),
    onSecondary = Color(0xFF54261A),
    secondaryContainer = Color(0xFF713D2D),
    onSecondaryContainer = Color(0xFFF3DED5),
    tertiary = Color(0xFFD8BDE2),
    onTertiary = Color(0xFF382542),
    tertiaryContainer = Color(0xFF51405A),
    onTertiaryContainer = Color(0xFFEDE1F2),
    background = Color(0xFF121B18),
    onBackground = Color(0xFFE4E9E2),
    surface = Color(0xFF1A2520),
    onSurface = Color(0xFFE4E9E2),
    surfaceVariant = Color(0xFF29362F),
    onSurfaceVariant = Color(0xFFC0C9BF),
    surfaceTint = Color(0xFFA0CFB6),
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
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.12).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
        bodySmall = bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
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

@Composable
fun MeetingTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) ForestColors else PaperColors,
        typography = ReadingTypography,
        shapes = QuietShapes,
        content = content,
    )
}
