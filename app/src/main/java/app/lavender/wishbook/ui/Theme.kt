package app.lavender.wishbook.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFF7B66C4), onPrimary = Color.White,
    primaryContainer = Color(0xFFE7DFFB), onPrimaryContainer = Color(0xFF2C2152),
    secondary = Color(0xFF8C7FB0), onSecondary = Color.White,
    secondaryContainer = Color(0xFFECE6F9), onSecondaryContainer = Color(0xFF332B4D),
    tertiary = Color(0xFFC0729E), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF7E1EE), onTertiaryContainer = Color(0xFF4A1F38),
    background = Color(0xFFF7F4FC), onBackground = Color(0xFF1E1A27),
    surface = Color(0xFFF7F4FC), onSurface = Color(0xFF1E1A27),
    surfaceVariant = Color(0xFFEAE4F4), onSurfaceVariant = Color(0xFF6A6380),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF3EFFA), surfaceContainerHigh = Color(0xFFEFEAF8),
    surfaceContainerHighest = Color(0xFFE8E2F3),
    outline = Color(0xFFB9B0CC), outlineVariant = Color(0xFFE6E0F0),
    error = Color(0xFFD0506A), onError = Color.White,
    errorContainer = Color(0xFFFBE1E6), onErrorContainer = Color(0xFF5A1022),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFCBBEF5), onPrimary = Color(0xFF33275C),
    primaryContainer = Color(0xFF433771), onPrimaryContainer = Color(0xFFEAE3FC),
    secondary = Color(0xFFC9C0E0), onSecondary = Color(0xFF322B47),
    secondaryContainer = Color(0xFF3A3350), onSecondaryContainer = Color(0xFFE6E0F5),
    tertiary = Color(0xFFF0B3D3), onTertiary = Color(0xFF4E1F3A),
    tertiaryContainer = Color(0xFF66324F), onTertiaryContainer = Color(0xFFF7E1EE),
    background = Color(0xFF16141C), onBackground = Color(0xFFE7E2EF),
    surface = Color(0xFF16141C), onSurface = Color(0xFFE7E2EF),
    surfaceVariant = Color(0xFF2E2A38), onSurfaceVariant = Color(0xFFC0B9CF),
    surfaceContainerLowest = Color(0xFF110F16), surfaceContainerLow = Color(0xFF211E29),
    surfaceContainer = Color(0xFF25212E), surfaceContainerHigh = Color(0xFF2C2836),
    surfaceContainerHighest = Color(0xFF37323F),
    outline = Color(0xFF8E87A0), outlineVariant = Color(0xFF3D3848),
    error = Color(0xFFF2A0B2), onError = Color(0xFF5A1022),
    errorContainer = Color(0xFF7A2A3D), onErrorContainer = Color(0xFFFBE1E6),
)

/** 分类的柔和色板 */
val CategoryColors = listOf(
    0xFFB39DDB, 0xFF90B8F0, 0xFFF0A0BE, 0xFF9ED3A6,
    0xFFF5C98A, 0xFF86CBC3, 0xFFD3A0DC, 0xFFC4B4AC,
).map { Color(it) }

@Composable
fun WishTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(28.dp),
        ),
        typography = TabularTypography,
        content = content,
    )
}

/** 数字等宽（tnum），金额上下对齐、跳动时不晃 */
private val TabularTypography = Typography().let { t ->
    fun TextStyle.tnum() = copy(fontFeatureSettings = "tnum")
    t.copy(
        displayLarge = t.displayLarge.tnum(), displayMedium = t.displayMedium.tnum(), displaySmall = t.displaySmall.tnum(),
        headlineLarge = t.headlineLarge.tnum(), headlineMedium = t.headlineMedium.tnum(), headlineSmall = t.headlineSmall.tnum(),
        titleLarge = t.titleLarge.tnum(), titleMedium = t.titleMedium.tnum(), titleSmall = t.titleSmall.tnum(),
        bodyLarge = t.bodyLarge.tnum(), bodyMedium = t.bodyMedium.tnum(), bodySmall = t.bodySmall.tnum(),
        labelLarge = t.labelLarge.tnum(), labelMedium = t.labelMedium.tnum(), labelSmall = t.labelSmall.tnum(),
    )
}
