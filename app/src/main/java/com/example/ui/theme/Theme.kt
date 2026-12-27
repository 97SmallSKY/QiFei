package com.example.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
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
    danmakuText = DampMistText.copy(alpha = 0.55f)
)

val LocalQiFeiColors = compositionLocalOf { ScholarSemantic }

private val ScholarPaperColorScheme = lightColorScheme(
    primary = CeladonJade,
    onPrimary = SilkCardSurface,
    primaryContainer = CeladonSoftBg,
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
    surfaceContainerLowest = SilkCardSurface,
    surfaceContainerLow = SilkCardSurface,
    surfaceContainer = XuanPaperBg,
    surfaceContainerHigh = XuanPaperBg,
    surfaceContainerHighest = WarmParchmentVariant,
    surfaceTint = CeladonJade,
    outlineVariant = SilkBorder,
    onSurface = PineInkPrimary,
    surfaceVariant = WarmParchmentVariant,
    onSurfaceVariant = FadedInkSecondary,
    outline = FadedInkSecondary,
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
    surfaceContainerLowest = MoldCharcoalBg,
    surfaceContainerLow = DampMossSurface,
    surfaceContainer = DampMossSurface,
    surfaceContainerHigh = DampSurfaceVariant,
    surfaceContainerHighest = DampHighlightWash,
    surfaceTint = SicklyMossPrimary,
    outlineVariant = MoldStainBorder,
    onSurface = DampMistText,
    surfaceVariant = DampSurfaceVariant,
    onSurfaceVariant = DampMutedText,
    outline = DampMutedText,
    error = DampRustAlert,
    onError = MoldCharcoalBg
)

val QiFeiShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

@Composable
fun QiFeiTheme(
    themeState: ThemeState = ThemeState.SCHOLAR_PAPER,
    content: @Composable () -> Unit
) {
    val isDamp = themeState == ThemeState.DAMP_DARK
    val palette = if (isDamp) DampDarkColorScheme else ScholarPaperColorScheme
    val accents = if (isDamp) DampSemantic else ScholarSemantic

    @Composable
    fun fade(target: Color) = animateColorAsState(target, tween(550), label = "纸墨色过渡").value

    val colorScheme = palette.copy(
        primary = fade(palette.primary),
        onPrimary = fade(palette.onPrimary),
        primaryContainer = fade(palette.primaryContainer),
        onPrimaryContainer = fade(palette.onPrimaryContainer),
        secondary = fade(palette.secondary),
        onSecondary = fade(palette.onSecondary),
        secondaryContainer = fade(palette.secondaryContainer),
        onSecondaryContainer = fade(palette.onSecondaryContainer),
        tertiary = fade(palette.tertiary),
        onTertiary = fade(palette.onTertiary),
        tertiaryContainer = fade(palette.tertiaryContainer),
        onTertiaryContainer = fade(palette.onTertiaryContainer),
        background = fade(palette.background),
        onBackground = fade(palette.onBackground),
        surface = fade(palette.surface),
        onSurface = fade(palette.onSurface),
        surfaceVariant = fade(palette.surfaceVariant),
        onSurfaceVariant = fade(palette.onSurfaceVariant),
        outline = fade(palette.outline),
        outlineVariant = fade(palette.outlineVariant),
        surfaceTint = fade(palette.surfaceTint),
        error = fade(palette.error),
        onError = fade(palette.onError),
        surfaceContainer = fade(palette.surfaceContainer),
        surfaceContainerHigh = fade(palette.surfaceContainerHigh),
        surfaceContainerHighest = fade(palette.surfaceContainerHighest),
        surfaceContainerLow = fade(palette.surfaceContainerLow),
        surfaceContainerLowest = fade(palette.surfaceContainerLowest)
    )
    val semantic = accents.copy(
        sealAccent = fade(accents.sealAccent),
        sealContainer = fade(accents.sealContainer),
        emberGold = fade(accents.emberGold),
        jadePositive = fade(accents.jadePositive),
        jadeContainer = fade(accents.jadeContainer),
        borderSubtle = fade(accents.borderSubtle),
        moldOverlayTint = fade(accents.moldOverlayTint),
        danmakuText = fade(accents.danmakuText)
    )

    CompositionLocalProvider(LocalQiFeiColors provides semantic) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = QiFeiShapes,
            content = content
        )
    }
}
