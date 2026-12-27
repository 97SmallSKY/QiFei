package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.example.domain.ThemeState

@Immutable
data class QiFeiSemanticColors(
    val isDampDark: Boolean,
    val sealAccent: Color,
    val sealContainer: Color,
    val emberGold: Color,
    val jadePositive: Color,
    val jadeContainer: Color,
    val borderSubtle: Color,
    val moldOverlayTint: Color,
    val danmakuText: Color
)

private val ScholarSemantic = QiFeiSemanticColors(
    isDampDark = false,
    sealAccent = VermilionSeal,
    sealContainer = VermilionSoftBg,
    emberGold = EmberGlow,
    jadePositive = CeladonJade,
    jadeContainer = CeladonSoftBg,
    borderSubtle = SilkBorder,
    moldOverlayTint = Color.Transparent,
    danmakuText = Color.Transparent
)

private val DampSemantic = QiFeiSemanticColors(
    isDampDark = true,
    sealAccent = DampRustAlert,
    sealContainer = DampRustContainer,
    emberGold = SicklyMossPrimary,
    jadePositive = SicklyMossPrimary,
    jadeContainer = DampMossContainer,
    borderSubtle = MoldStainBorder,
    moldOverlayTint = DampWaterStain,
    danmakuText = DampMistText
)

val LocalQiFeiColors = staticCompositionLocalOf { ScholarSemantic }

private val ScholarPaperColorScheme = lightColorScheme(
    primary = WarmCandleAmber,
    onPrimary = SilkCardSurface,
    primaryContainer = DeepAmberContainer,
    onPrimaryContainer = PineInkPrimary,
    secondary = CeladonJade,
    onSecondary = SilkCardSurface,
    secondaryContainer = CeladonSoftBg,
    onSecondaryContainer = PineInkPrimary,
    tertiary = VermilionSeal,
    onTertiary = SilkCardSurface,
    tertiaryContainer = VermilionSoftBg,
    onTertiaryContainer = VermilionSeal,
    background = XuanPaperBg,
    onBackground = PineInkPrimary,
    surface = SilkCardSurface,
    onSurface = PineInkPrimary,
    surfaceVariant = WarmParchmentVariant,
    onSurfaceVariant = FadedInkSecondary,
    outline = SilkBorder,
    error = VermilionSeal,
    onError = SilkCardSurface
)

private val DampDarkColorScheme = darkColorScheme(
    primary = SicklyMossPrimary,
    onPrimary = MoldCharcoalBg,
    primaryContainer = DampMossContainer,
    onPrimaryContainer = DampMistText,
    secondary = DampHighlightWash,
    onSecondary = DampMistText,
    secondaryContainer = DampSurfaceVariant,
    onSecondaryContainer = DampMistText,
    tertiary = DampRustAlert,
    onTertiary = MoldCharcoalBg,
    tertiaryContainer = DampRustContainer,
    onTertiaryContainer = DampMistText,
    background = MoldCharcoalBg,
    onBackground = DampMistText,
    surface = DampMossSurface,
    onSurface = DampMistText,
    surfaceVariant = DampSurfaceVariant,
    onSurfaceVariant = DampMutedText,
    outline = MoldStainBorder,
    error = DampRustAlert,
    onError = MoldCharcoalBg
)

val QiFeiShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun QiFeiTheme(
    themeState: ThemeState = ThemeState.SCHOLAR_PAPER,
    content: @Composable () -> Unit
) {
    val isDamp = themeState == ThemeState.DAMP_DARK
    val colorScheme = if (isDamp) DampDarkColorScheme else ScholarPaperColorScheme
    val semantic = if (isDamp) DampSemantic else ScholarSemantic

    CompositionLocalProvider(LocalQiFeiColors provides semantic) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = QiFeiShapes,
            content = content
        )
    }
}
