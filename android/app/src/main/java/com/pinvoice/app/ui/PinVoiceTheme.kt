package com.pinvoice.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Paleta unificada com as ondas 3D `GradientWaves` da Web (PWA):
 * Horizonte Azul Profundo (#1E3A8A) -> Azul Oceano (#0284C7) -> Celeste (#38BDF8) -> Crista Gelo (#E0F2FE).
 */
object WaveColors {
    val Indigo = Color(0xFF1E3A8A)     // horizonColor da Web
    val Blue = Color(0xFF0284C7)       // waveColor (light) / botões com texto branco
    val Sky = Color(0xFF0EA5E9)        // meio luminoso
    val Cyan = Color(0xFF38BDF8)       // waveColor (dark) / acentos luminosos
    val IceCrest = Color(0xFFE0F2FE)   // crestColor da Web
    val Emerald = Color(0xFF10B981)    // estados semânticos de sucesso/sync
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
        // Transparência calibrada como web/src/index.css para as ondas brilharem atrás dos cards
        glassSurface = Color(0x780F172A),
        glassStrong = Color(0xA60B1222),
        inputBg = Color(0x88060B17),
        pillBg = Color(0x990F172A),
        border = Color(0x2B94A3B8),
        borderAccent = Color(0x5238BDF8),
        textPrimary = Color(0xFFF8FAFC),
        textSecondary = Color(0xFFCBD5E1),
        textMuted = Color(0xFF94A3B8),
    )
} else {
    PinVoicePalette(
        isDark = false,
        bgBase = Color(0xFFEEF4FA),
        glassSurface = Color(0x85FFFFFF),
        glassStrong = Color(0xA8FFFFFF),
        inputBg = Color(0xB3F8FAFC),
        pillBg = Color(0xC2F1F5F9),
        border = Color(0x1F0F172A),
        borderAccent = Color(0x660284C7),
        textPrimary = Color(0xFF0F172A),
        textSecondary = Color(0xFF334155),
        textMuted = Color(0xFF64748B),
    )
}

private data class WaveLayerSpec(
    val baseY: Float,
    val amp: Float,
    val freq1: Float,
    val freq2: Float,
    val speed1: Float,
    val speed2: Float,
    val phase: Float,
    val fillTop: Color,
    val fillBottom: Color,
    val crestColor: Color,
    val crestWidthDp: Float,
)

// Mesmas 5 camadas e cores de web/src/components/WaveFallbackCanvas.tsx (espelho de GradientWaves)
private val DarkWaveLayers = listOf(
    WaveLayerSpec(0.44f, 0.055f, 2.1f, 4.3f, 0.42f, -0.28f, 0.2f, Color(0x8C1E3A8A), Color(0x260F172A), Color(0x5938BDF8), 1.5f),
    WaveLayerSpec(0.54f, 0.065f, 1.8f, 3.6f, -0.35f, 0.50f, 1.4f, Color(0x6B0284C7), Color(0x471E3A8A), Color(0x7A7DD3FC), 2.0f),
    WaveLayerSpec(0.65f, 0.070f, 2.4f, 5.1f, 0.52f, 0.32f, 2.7f, Color(0x6138BDF8), Color(0x6B1E3A8A), Color(0xA6E0F2FE), 2.4f),
    WaveLayerSpec(0.76f, 0.060f, 2.9f, 4.7f, -0.46f, 0.38f, 4.1f, Color(0x7A38BDF8), Color(0x590E7490), Color(0xC7E0F2FE), 2.6f),
    WaveLayerSpec(0.87f, 0.050f, 2.2f, 5.5f, 0.60f, -0.42f, 5.3f, Color(0x850EA5E9), Color(0x991E3A8A), Color(0xD9E0F2FE), 2.2f),
)

private val LightWaveLayers = listOf(
    WaveLayerSpec(0.42f, 0.055f, 2.1f, 4.3f, 0.42f, -0.28f, 0.2f, Color(0x3838BDF8), Color(0x140284C7), Color(0x590284C7), 1.5f),
    WaveLayerSpec(0.53f, 0.065f, 1.8f, 3.6f, -0.35f, 0.50f, 1.4f, Color(0x470284C7), Color(0x241E3A8A), Color(0x800EA5E9), 2.0f),
    WaveLayerSpec(0.64f, 0.070f, 2.4f, 5.1f, 0.52f, 0.32f, 2.7f, Color(0x5738BDF8), Color(0x380284C7), Color(0xE6E0F2FE), 2.4f),
    WaveLayerSpec(0.76f, 0.060f, 2.9f, 4.7f, -0.46f, 0.38f, 4.1f, Color(0x610EA5E9), Color(0x471E3A8A), Color(0xEBFFFFFF), 2.6f),
    WaveLayerSpec(0.87f, 0.050f, 2.2f, 5.5f, 0.60f, -0.42f, 5.3f, Color(0x700284C7), Color(0x5C1E3A8A), Color(0xF2E0F2FE), 2.2f),
)

/**
 * Fundo contínuo animado espelhando o `GradientWaves` da Web (5 camadas fluidas
 * em azul profundo -> azul oceano -> celeste luminoso -> crista azul gelo).
 */
@Composable
fun AnimatedAuroraBackground(
    palette: PinVoicePalette,
    modifier: Modifier = Modifier,
) {
    var timeSeconds by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    timeSeconds += dt
                }
                lastNanos = nanos
            }
        }
    }

    val layers = if (palette.isDark) DarkWaveLayers else LightWaveLayers
    val glowTopColor = if (palette.isDark) Color(0x3838BDF8) else Color(0x3D38BDF8)
    val glowMidColor = if (palette.isDark) Color(0x571E3A8A) else Color(0x241E3A8A)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.bgBase),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val pi = PI.toFloat()

            // Glow de horizonte (idêntico ao gradiente base de AuroraBackground.tsx)
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(glowTopColor, glowMidColor, Color.Transparent),
                    center = Offset(w * 0.5f, h * 1.0f),
                    radius = maxOf(w, h) * 0.92f,
                ),
            )

            val steps = 48
            for (layer in layers) {
                val fillPath = Path()
                val crestPath = Path()

                for (i in 0..steps) {
                    val t = i.toFloat() / steps
                    val x = t * w
                    val w1 = sin(t * pi * layer.freq1 + timeSeconds * layer.speed1 + layer.phase)
                    val w2 = sin(t * pi * layer.freq2 + timeSeconds * layer.speed2 + layer.phase * 1.7f) * 0.45f
                    val y = (layer.baseY + (w1 + w2) * layer.amp) * h

                    if (i == 0) {
                        fillPath.moveTo(0f, h)
                        fillPath.lineTo(x, y)
                        crestPath.moveTo(x, y)
                    } else {
                        fillPath.lineTo(x, y)
                        crestPath.lineTo(x, y)
                    }
                }
                fillPath.lineTo(w, h)
                fillPath.close()

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(layer.fillTop, layer.fillBottom),
                        startY = (layer.baseY - layer.amp * 1.5f) * h,
                        endY = h,
                    ),
                )

                drawPath(
                    path = crestPath,
                    color = layer.crestColor,
                    style = Stroke(width = layer.crestWidthDp.dp.toPx()),
                )
            }
        }
    }
}
