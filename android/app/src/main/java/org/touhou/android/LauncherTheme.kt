package org.touhou.android

import androidx.annotation.DrawableRes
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

/**
 * Semantic accent & status tokens layered alongside Material 3's colorScheme.
 *
 * Every container/content pair is selected for WCAG AA/AAA legibility in both
 * Lacquered Obsidian (dark) and Washi Paper (light) palettes.
 */
@Immutable
internal data class TouhouPalette(
    val isDark: Boolean,
    val readyContainer: Color,
    val readyContent: Color,
    val pendingContainer: Color,
    val pendingContent: Color,
    val brandAccent: Color,
    val cardElevated: Color,
    val hairline: Color,
)

private val DarkTouhouPalette = TouhouPalette(
    isDark = true,
    readyContainer = Color(0xFF123324),
    readyContent = Color(0xFFA7F3C8),
    pendingContainer = Color(0xFF3A2712),
    pendingContent = Color(0xFFFFDDA8),
    brandAccent = Color(0xFFE84858),
    cardElevated = Color(0xFF1A1D2A),
    hairline = Color(0xFF2B2F42),
)

private val LightTouhouPalette = TouhouPalette(
    isDark = false,
    readyContainer = Color(0xFFD8F3E5),
    readyContent = Color(0xFF0E4F30),
    pendingContainer = Color(0xFFFCE7C8),
    pendingContent = Color(0xFF6B3A00),
    brandAccent = Color(0xFFB81D2B),
    cardElevated = Color(0xFFFFFFFF),
    hairline = Color(0xFFDFD9CC),
)

internal val LocalTouhouPalette = staticCompositionLocalOf { DarkTouhouPalette }

/** Static metadata & per-title visual identity for the three shipped engines. */
@Immutable
internal data class TitleMeta(
    val id: String,
    val code: String,
    val year: String,
    val subtitle: String,
    @DrawableRes val posterRes: Int,
    val accentDark: Color,
    val accentLight: Color,
    val ctaContainerDark: Color,
    val ctaContentDark: Color,
    val ctaContainerLight: Color,
    val ctaContentLight: Color,
) {
    fun accent(darkTheme: Boolean): Color = if (darkTheme) accentDark else accentLight
    fun ctaContainer(darkTheme: Boolean): Color = if (darkTheme) ctaContainerDark else ctaContainerLight
    fun ctaContent(darkTheme: Boolean): Color = if (darkTheme) ctaContentDark else ctaContentLight
}

internal object TitleCatalog {
    val all: List<TitleMeta> = listOf(
        TitleMeta(
            id = "th06",
            code = "TH06",
            year = "2002",
            subtitle = "Embodiment of Scarlet Devil",
            posterRes = R.drawable.th06_poster,
            accentDark = Color(0xFFEF5364),
            accentLight = Color(0xFFB81D2B),
            ctaContainerDark = Color(0xFFC82634),
            ctaContentDark = Color(0xFFFFFFFF),
            ctaContainerLight = Color(0xFFB81D2B),
            ctaContentLight = Color(0xFFFFFFFF),
        ),
        TitleMeta(
            id = "th07",
            code = "TH07",
            year = "2003",
            subtitle = "Perfect Cherry Blossom",
            posterRes = R.drawable.th07_poster,
            accentDark = Color(0xFF8CA0FF),
            accentLight = Color(0xFF3548B5),
            ctaContainerDark = Color(0xFF3E52C7),
            ctaContentDark = Color(0xFFFFFFFF),
            ctaContainerLight = Color(0xFF3548B5),
            ctaContentLight = Color(0xFFFFFFFF),
        ),
        TitleMeta(
            id = "th08",
            code = "TH08",
            year = "2004",
            subtitle = "Imperishable Night",
            posterRes = R.drawable.th08_poster,
            accentDark = Color(0xFFF2BC52),
            accentLight = Color(0xFF8C5B00),
            ctaContainerDark = Color(0xFFE0A62F),
            ctaContentDark = Color(0xFF14151F),
            ctaContainerLight = Color(0xFF8C5B00),
            ctaContentLight = Color(0xFFFFFFFF),
        ),
        TitleMeta(
            id = "th09",
            code = "TH09",
            year = "2005",
            subtitle = "Phantasmagoria of Flower View",
            posterRes = R.drawable.th09_poster,
            accentDark = Color(0xFF5CD69C),
            accentLight = Color(0xFF1B6B46),
            ctaContainerDark = Color(0xFF2FA36D),
            ctaContentDark = Color(0xFFFFFFFF),
            ctaContainerLight = Color(0xFF1B6B46),
            ctaContentLight = Color(0xFFFFFFFF),
        ),
        TitleMeta(
            id = "th10",
            code = "TH10",
            year = "2007",
            subtitle = "Mountain of Faith",
            posterRes = R.drawable.th10_poster,
            accentDark = Color(0xFFFF934F),
            accentLight = Color(0xFFA84308),
            ctaContainerDark = Color(0xFFD95B16),
            ctaContentDark = Color(0xFFFFFFFF),
            ctaContainerLight = Color(0xFFA84308),
            ctaContentLight = Color(0xFFFFFFFF),
        ),
    )

    fun of(gameId: String): TitleMeta =
        all.firstOrNull { it.id == gameId } ?: all.first()

    fun isPlayable(gameId: String): Boolean =
        all.any { it.id == gameId }
}

private val TouhouShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val TouhouTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
    ),
)

private val DarkLauncherColorScheme = darkColorScheme(
    primary = Color(0xFFE84858),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF47151D),
    onPrimaryContainer = Color(0xFFFFD9DC),
    secondary = Color(0xFFF2BC52),
    onSecondary = Color(0xFF14151F),
    secondaryContainer = Color(0xFF2A2417),
    onSecondaryContainer = Color(0xFFFFE5B0),
    background = Color(0xFF0D0E14),
    onBackground = Color(0xFFF6F2EA),
    surface = Color(0xFF141620),
    onSurface = Color(0xFFF6F2EA),
    surfaceVariant = Color(0xFF1E2231),
    onSurfaceVariant = Color(0xFFB4B8C8),
    surfaceContainerLowest = Color(0xFF0A0B10),
    surfaceContainerLow = Color(0xFF13151F),
    surfaceContainer = Color(0xFF1A1D2A),
    surfaceContainerHigh = Color(0xFF222636),
    surfaceContainerHighest = Color(0xFF2B3044),
    outline = Color(0xFF464B63),
    outlineVariant = Color(0xFF282C3E),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3E0A0A),
    errorContainer = Color(0xFF45161B),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightLauncherColorScheme = lightColorScheme(
    primary = Color(0xFFB81D2B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFCE3E5),
    onPrimaryContainer = Color(0xFF5C0A13),
    secondary = Color(0xFF8C5B00),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF8E8C8),
    onSecondaryContainer = Color(0xFF3D2500),
    background = Color(0xFFF7F4EE),
    onBackground = Color(0xFF161822),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF161822),
    surfaceVariant = Color(0xFFEDE8DC),
    onSurfaceVariant = Color(0xFF545869),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3EFE6),
    surfaceContainer = Color(0xFFECE7DC),
    surfaceContainerHigh = Color(0xFFE5DFD2),
    surfaceContainerHighest = Color(0xFFDDD6C7),
    outline = Color(0xFFC5BEB0),
    outlineVariant = Color(0xFFDFD9CC),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFCE4E2),
    onErrorContainer = Color(0xFF5C110D),
)

@Composable
internal fun TouhouTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkTouhouPalette else LightTouhouPalette
    CompositionLocalProvider(LocalTouhouPalette provides palette) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkLauncherColorScheme else LightLauncherColorScheme,
            typography = TouhouTypography,
            shapes = TouhouShapes,
            content = content,
        )
    }
}
