package com.pinvoice.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Paleta unificada com o shader 3D `GradientWaves` da Web (PWA):
 * Horizonte Azul Profundo (#1E3A8A) -> Azul Oceano (#0284C7) -> Celeste (#38BDF8) -> Crista Gelo (#E0F2FE).
 */
object WaveColors {
    val Indigo = Color(0xFF1E3A8A)     // horizonColor da Web
    val Blue = Color(0xFF0284C7)       // waveColor (light) / botões com texto branco
    val Sky = Color(0xFF0EA5E9)        // meio luminoso
    val Cyan = Color(0xFF38BDF8)       // waveColor (dark) / acentos luminosos
    val IceCrest = Color(0xFFE0F2FE)   // crestColor da Web
    val Emerald = Color(0xFF10B981)    // estados semânticos de sucesso/sync e detalhe do logo PV
    val Crimson = Color(0xFFEF4444)
    val Amber = Color(0xFFF59E0B)

    val BrandGradient = Brush.horizontalGradient(
        colors = listOf(Indigo, Blue, Cyan, IceCrest),
    )

    val PrimaryButtonGradient = Brush.horizontalGradient(
        colors = listOf(Indigo, Blue, Sky),
    )
}

data class PinVoicePalette(
    val isDark: Boolean,
    val bgBase: Color,
    val glassSurface: Color,
    val glassStrong: Color,
    val inputBg: Color,
    val pillBg: Color,
    val border: Color,
    val borderAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
)

fun pinVoicePalette(isDark: Boolean): PinVoicePalette = if (isDark) {
    PinVoicePalette(
        isDark = true,
        bgBase = Color(0xFF050914),
        // Mesma transparência frosted de web/src/index.css sobre o shader 3D GradientWaves
        glassSurface = Color(0x660F172A),
        glassStrong = Color(0x8A0B1222),
        inputBg = Color(0x80060B17),
        pillBg = Color(0x940F172A),
        border = Color(0x2494A3B8),
        borderAccent = Color(0x4738BDF8),
        textPrimary = Color(0xFFF8FAFC),
        textSecondary = Color(0xFFCBD5E1),
        textMuted = Color(0xFF94A3B8),
    )
} else {
    PinVoicePalette(
        isDark = false,
        bgBase = Color(0xFFEEF4FA),
        glassSurface = Color(0x6BFFFFFF),
        glassStrong = Color(0x8FFFFFFF),
        inputBg = Color(0x9EF8FAFC),
        pillBg = Color(0xC2F1F5F9),
        border = Color(0x1A0F172A),
        borderAccent = Color(0x520284C7),
        textPrimary = Color(0xFF0F172A),
        textSecondary = Color(0xFF334155),
        textMuted = Color(0xFF64748B),
    )
}

/**
 * Delega para o shader nativo OpenGL ES 3.0 `GradientWavesBackground` (idêntico à Web),
 * pausando automaticamente durante gravação/processamento para 0% de impacto no áudio.
 */
@Composable
fun AnimatedAuroraBackground(
    palette: PinVoicePalette,
    paused: Boolean = false,
    modifier: Modifier = Modifier,
) {
    GradientWavesBackground(
        isLight = !palette.isDark,
        paused = paused,
        modifier = modifier,
    )
}
