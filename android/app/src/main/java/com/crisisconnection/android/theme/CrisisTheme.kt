package com.crisisconnection.android.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class CrisisSemanticColors(
    val recessed: Color,
    val hairline: Color,
    val controlBorder: Color,
    val safe: Color,
    val safeContainer: Color,
    val caution: Color,
    val cautionContainer: Color,
    val hazard: Color,
    val hazardContainer: Color,
    val mutedInk: Color
)

private val DarkSemantic = CrisisSemanticColors(
    recessed = Color(0xFF0C0D0C),
    hairline = Color(0x17EDEDEB),
    controlBorder = Color(0x2EEDEDEB),
    safe = Color(0xFF4CC38A),
    safeContainer = Color(0xFF193126),
    caution = Color(0xFFE2A43B),
    cautionContainer = Color(0xFF332714),
    hazard = Color(0xFFE5484D),
    hazardContainer = Color(0xFF351719),
    mutedInk = Color(0xFF828581)
)

private val LightSemantic = CrisisSemanticColors(
    recessed = Color(0xFFEEEEEC),
    hairline = Color(0x1A171817),
    controlBorder = Color(0x33171817),
    safe = Color(0xFF1E7E50),
    safeContainer = Color(0xFFE1F3EA),
    caution = Color(0xFF9E660B),
    cautionContainer = Color(0xFFF9EEDB),
    hazard = Color(0xFFC42D32),
    hazardContainer = Color(0xFFFBE4E5),
    mutedInk = Color(0xFF636661)
)

val LocalCrisisColors = staticCompositionLocalOf { DarkSemantic }

private val MatteGraphiteDarkScheme = darkColorScheme(
    primary = Color(0xFFEDEDEB),
    onPrimary = Color(0xFF111211),
    primaryContainer = Color(0xFF24405C),
    onPrimaryContainer = Color(0xFFEDEDEB),
    secondary = Color(0xFF4EA1F3),
    onSecondary = Color(0xFF0C0D0C),
    secondaryContainer = Color(0xFF202120),
    onSecondaryContainer = Color(0xFFEDEDEB),
    background = Color(0xFF111211),
    onBackground = Color(0xFFEDEDEB),
    surface = Color(0xFF171817),
    onSurface = Color(0xFFEDEDEB),
    surfaceVariant = Color(0xFF202120),
    onSurfaceVariant = Color(0xFFA5A7A4),
    outline = Color(0x2EEDEDEB),
    outlineVariant = Color(0x17EDEDEB),
    error = Color(0xFFE5484D),
    onError = Color(0xFF111211),
    errorContainer = Color(0xFF351719),
    onErrorContainer = Color(0xFFF3B2B4)
)

private val MatteGraphiteLightScheme = lightColorScheme(
    primary = Color(0xFF171817),
    onPrimary = Color(0xFFFAFAFA),
    primaryContainer = Color(0xFFDCEBFA),
    onPrimaryContainer = Color(0xFF111211),
    secondary = Color(0xFF1E6FB8),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7E8E5),
    onSecondaryContainer = Color(0xFF171817),
    background = Color(0xFFF6F6F4),
    onBackground = Color(0xFF171817),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171817),
    surfaceVariant = Color(0xFFEEEEEC),
    onSurfaceVariant = Color(0xFF525450),
    outline = Color(0x33171817),
    outlineVariant = Color(0x1A171817),
    error = Color(0xFFC42D32),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE4E5),
    onErrorContainer = Color(0xFF5E1215)
)

private val CrisisShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

private val CrisisTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

@Composable
fun CrisisConnectionTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) MatteGraphiteDarkScheme else MatteGraphiteLightScheme
    val semantic = if (darkTheme) DarkSemantic else LightSemantic

    CompositionLocalProvider(LocalCrisisColors provides semantic) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CrisisTypography,
            shapes = CrisisShapes,
            content = content
        )
    }
}
