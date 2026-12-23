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
 * Semantic status & surface tokens layered alongside Material 3's colorScheme.
 *
 * Tuned around two archival palettes:
 * - Sumi Obsidian (dark): warm ink-tinted neutrals so the fifteen title posters carry color.
 * - Washi Paper (light): uncoated warm paper surfaces with deep sumi ink typography.
 *
 * Every container/content pair meets WCAG AA/AAA contrast in both themes.
 */
@Immutable
internal data class TouhouPalette(
    val isDark: Boolean,
    val readyContent: Color,
    val cardElevated: Color,
    val hairline: Color,
)

private val DarkTouhouPalette = TouhouPalette(
    isDark = true,
    readyContent = Color(0xFF9CE8BE),
    cardElevated = Color(0xFF19181E),
    hairline = Color(0xFF2B2831),
)

private val LightTouhouPalette = TouhouPalette(
    isDark = false,
    readyContent = Color(0xFF104C2E),
    cardElevated = Color(0xFFFCF9F4),
    hairline = Color(0xFFDDD5C7),
)

internal val LocalTouhouPalette = staticCompositionLocalOf { DarkTouhouPalette }

/** Static metadata & per-title visual identity for the shipped engines. */
@Immutable
internal data class TitleMeta(
    val id: String,
    val code: String,
    val year: String,
    val subtitle: String,
    @DrawableRes val posterRes: Int,
    val accentDark: Color,
    val accentLight: Color,
) {
    fun accent(darkTheme: Boolean): Color = if (darkTheme) accentDark else accentLight
}

internal object TitleCatalog {
    // TH09.5 is pulled from the selection screen for now: its engine still
    // freezes during startup on device, and a broken title must not ship.
    // The catalog entry stays so re-enabling is just removing the id here.
    private val hiddenIds = setOf("th095")

    val all: List<TitleMeta> = listOf(
        TitleMeta(
            id = "th06",
            code = "TH06",
            year = "2002",
            subtitle = "Embodiment of Scarlet Devil",
            posterRes = R.drawable.th06_poster,
            accentDark = Color(0xFFEC5B6A),
            accentLight = Color(0xFFB51F2C),
        ),
        TitleMeta(
            id = "th07",
            code = "TH07",
            year = "2003",
            subtitle = "Perfect Cherry Blossom",
            posterRes = R.drawable.th07_poster,
            accentDark = Color(0xFF96A7FF),
            accentLight = Color(0xFF3346B0),
        ),
        TitleMeta(
            id = "th075",
            code = "TH07.5",
            year = "2009",
            subtitle = "Immaterial and Missing Power",
            posterRes = R.drawable.th075_poster,
            accentDark = Color(0xFFC49AFF),
            accentLight = Color(0xFF6B3FA0),
        ),
        TitleMeta(
            id = "th08",
            code = "TH08",
            year = "2004",
            subtitle = "Imperishable Night",
            posterRes = R.drawable.th08_poster,
            accentDark = Color(0xFFEDBC5A),
            accentLight = Color(0xFF875800),
        ),
        TitleMeta(
            id = "th09",
            code = "TH09",
            year = "2005",
            subtitle = "Phantasmagoria of Flower View",
            posterRes = R.drawable.th09_poster,
            accentDark = Color(0xFF66D49F),
            accentLight = Color(0xFF1A6844),
        ),
        TitleMeta(
            id = "th095",
            code = "TH09.5",
            year = "2005",
            subtitle = "Shoot the Bullet",
            posterRes = R.drawable.th095_poster,
            accentDark = Color(0xFF5B9BD5),
            accentLight = Color(0xFF2E5F8A),
        ),
        TitleMeta(
            id = "th10",
            code = "TH10",
            year = "2007",
            subtitle = "Mountain of Faith",
            posterRes = R.drawable.th10_poster,
            accentDark = Color(0xFFF89658),
            accentLight = Color(0xFFA64308),
        ),
        TitleMeta(
            id = "th11",
            code = "TH11",
            year = "2008",
            subtitle = "Subterranean Animism",
            posterRes = R.drawable.th11_poster,
            accentDark = Color(0xFFF37DA3),
            accentLight = Color(0xFF9C1F4A),
        ),
        TitleMeta(
            id = "th12",
            code = "TH12",
            year = "2009",
            subtitle = "Undefined Fantastic Object",
            posterRes = R.drawable.th12_poster,
            accentDark = Color(0xFF7FD6FF),
            accentLight = Color(0xFF155E8A),
        ),
        TitleMeta(
            id = "th13",
            code = "TH13",
            year = "2011",
            subtitle = "Ten Desires",
            posterRes = R.drawable.th13_poster,
            accentDark = Color(0xFF6CF0D8),
            accentLight = Color(0xFF0E6E64),
        ),
        TitleMeta(
            id = "th14",
            code = "TH14",
            year = "2013",
            subtitle = "Double Dealing Character",
            posterRes = R.drawable.th14_poster,
            accentDark = Color(0xFFFF7A90),
            accentLight = Color(0xFF96182F),
        ),
        TitleMeta(
            id = "th15",
            code = "TH15",
            year = "2015",
            subtitle = "Legacy of Lunatic Kingdom",
            posterRes = R.drawable.th15_poster,
            accentDark = Color(0xFF9AC6FF),
            accentLight = Color(0xFF1D4D9B),
        ),
        TitleMeta(
            id = "th16",
            code = "TH16",
            year = "2017",
            subtitle = "Hidden Star in Four Seasons",
            posterRes = R.drawable.th16_poster,
            accentDark = Color(0xFFFFC86B),
            accentLight = Color(0xFF9C4D00),
        ),
        TitleMeta(
            id = "th17",
            code = "TH17",
            year = "2019",
            subtitle = "Wily Beast and Weakest Creature",
            posterRes = R.drawable.th17_poster,
            accentDark = Color(0xFFFF9671),
            accentLight = Color(0xFF9E2B14),
        ),
        TitleMeta(
            id = "th19",
            code = "TH19",
            year = "2023",
            subtitle = "Unfinished Dream of All Living Ghost",
            posterRes = R.drawable.th19_poster,
            accentDark = Color(0xFFFFB566),
            accentLight = Color(0xFF8C4600),
        ),
        TitleMeta(
            id = "th20",
            code = "TH20",
            year = "2025",
            subtitle = "Fossilized Wonders",
            posterRes = R.drawable.th20_poster,
            accentDark = Color(0xFFE8C97E),
            accentLight = Color(0xFF7D560A),
        ),
    ).filterNot { it.id in hiddenIds }

    fun of(gameId: String): TitleMeta =
        all.firstOrNull { it.id == gameId } ?: all.first()

    fun isPlayable(gameId: String): Boolean =
        all.any { it.id == gameId }
}

private val TouhouShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp),
)

private val TouhouTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 33.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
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
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
)

private val DarkLauncherColorScheme = darkColorScheme(
    primary = Color(0xFFDF4654),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF42181E),
    onPrimaryContainer = Color(0xFFFFD9DC),
    secondary = Color(0xFFEDBC5A),
    onSecondary = Color(0xFF171512),
    secondaryContainer = Color(0xFF2B2418),
    onSecondaryContainer = Color(0xFFFFE5B0),
    background = Color(0xFF100F13),
    onBackground = Color(0xFFF4EFE6),
    surface = Color(0xFF17161B),
    onSurface = Color(0xFFF4EFE6),
    surfaceVariant = Color(0xFF211F27),
    onSurfaceVariant = Color(0xFFB5AEA4),
    surfaceContainerLowest = Color(0xFF0C0B0E),
    surfaceContainerLow = Color(0xFF151419),
    surfaceContainer = Color(0xFF1D1B22),
    surfaceContainerHigh = Color(0xFF25232B),
    surfaceContainerHighest = Color(0xFF2E2B35),
    outline = Color(0xFF4A4652),
    outlineVariant = Color(0xFF2B2831),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3E0A0A),
    errorContainer = Color(0xFF44171B),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightLauncherColorScheme = lightColorScheme(
    primary = Color(0xFFB51F2C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF9E1E3),
    onPrimaryContainer = Color(0xFF5A0B13),
    secondary = Color(0xFF875800),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF6E6C6),
    onSecondaryContainer = Color(0xFF3A2400),
    background = Color(0xFFF5F1E9),
    onBackground = Color(0xFF1A1815),
    surface = Color(0xFFFCF9F4),
    onSurface = Color(0xFF1A1815),
    surfaceVariant = Color(0xFFECE5D8),
    onSurfaceVariant = Color(0xFF5B554D),
    surfaceContainerLowest = Color(0xFFFFFDFA),
    surfaceContainerLow = Color(0xFFF2EDE3),
    surfaceContainer = Color(0xFFEBE4D7),
    surfaceContainerHigh = Color(0xFFE2DACB),
    surfaceContainerHighest = Color(0xFFD8CFC0),
    outline = Color(0xFFC2B9AA),
    outlineVariant = Color(0xFFDDD5C7),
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
