package com.pinvoice.wear

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.material.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// Paleta aveludada idêntica ao GradientWaves 3D da Web e Celular (sem contornos cartoon)
private val PureOledBlack = Color(0xFF000000)
private val DeepNavy = Color(0xFF071327)
private val StealthDimText = Color(0xFF94A3B8)
private val StealthClockText = Color(0xFFE0F2FE)
private val WaveHorizon = Color(0xFF1E3A8A)
private val WaveDeepBlue = Color(0xFF0284C7)
private val WaveSky = Color(0xFF38BDF8)
private val WaveCrest = Color(0xFFE0F2FE)
private val WaveEmerald = Color(0xFF10B981)
private val SubtleAmber = Color(0xFFF59E0B)

private enum class WearPhase { RECORDING, SENDING, SENT, QUEUED, IDLE }

/**
 * PinVoice Wear OS v2.3.2 — Modo Ultra-Discreto + Relay Bluetooth p/ Celular:
 * - Zero login, zero senha e zero chaves de API no relógio.
 * - Logo oficial PinVoice (PV) + ondas volumétricas suaves (idênticas ao GradientWaves).
 * - Toque em qualquer ponto da tela ou aperte 2x o botão lateral para finalizar e enviar ao celular.
 */
class MainActivity : ComponentActivity() {
    private lateinit var recorder: WearAudioRecorder
    private val relayClient by lazy { WatchPhoneRelayClient(applicationContext) }

    private var phase by mutableStateOf(WearPhase.IDLE)
    private var voiceLevel by mutableFloatStateOf(0.12f)
    private var statusHint by mutableStateOf("")

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startCapture() else statusHint = "Microfone negado"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        recorder = WearAudioRecorder(this)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startCapture()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        setContent {
            StealthWearScreen(
                phase = phase,
                voiceLevel = voiceLevel,
                statusHint = statusHint,
                onSampleAmplitude = {
                    val raw = if (phase == WearPhase.RECORDING) recorder.getVoiceAmplitude() else 0f
                    voiceLevel = (voiceLevel * 0.55f) + (raw * 0.45f)
                },
                onTapScreen = {
                    when (phase) {
                        WearPhase.RECORDING -> stopAndSendDirect()
                        WearPhase.IDLE -> startCapture()
                        WearPhase.SENDING, WearPhase.SENT, WearPhase.QUEUED -> Unit
                    }
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (phase == WearPhase.RECORDING) {
            stopAndSendDirect()
        } else if (phase == WearPhase.IDLE) {
            startCapture()
        }
    }

    private fun startCapture() {
        runCatching {
            recorder.startRecording()
            phase = WearPhase.RECORDING
            statusHint = ""
        }.onFailure {
            phase = WearPhase.IDLE
            statusHint = "Erro mic"
        }
    }

    private fun stopAndSendDirect() {
        val file = recorder.stopRecording()
        voiceLevel = 0f
        if (file == null || !file.exists() || file.length() == 0L) {
            phase = WearPhase.IDLE
            statusHint = "Vazio"
            return
        }

        phase = WearPhase.SENDING
        statusHint = "Enviando..."
        lifecycleScope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PinVoice::WearRelay")
            wl.acquire(25_000L)
            val result = try {
                withContext(Dispatchers.IO) {
                    runCatching { relayClient.sendAudioToPhone(file) }
                }
            } finally {
                if (wl.isHeld) wl.release()
            }

            result.onSuccess { outcome ->
                when (outcome) {
                    RelayOutcome.SENT_TO_PHONE -> {
                        phase = WearPhase.SENT
                        statusHint = "✓"
                        delay(800)
                        finish()
                    }
                    RelayOutcome.DISCARDED_EMPTY -> {
                        phase = WearPhase.IDLE
                        statusHint = "Vazio"
                        delay(1200)
                        finish()
                    }
                    RelayOutcome.NO_PHONE_CONNECTED -> {
                        WearUploadWorker.enqueue(this@MainActivity, file)
                        phase = WearPhase.QUEUED
                        statusHint = "Sem celular"
                        delay(2000)
                        finish()
                    }
                }
            }.onFailure {
                WearUploadWorker.enqueue(this@MainActivity, file)
                phase = WearPhase.QUEUED
                statusHint = "Na fila"
                delay(2000)
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (phase == WearPhase.RECORDING) recorder.stopSilently()
    }
}

@Composable
private fun StealthWearScreen(
    phase: WearPhase,
    voiceLevel: Float,
    statusHint: String,
    onSampleAmplitude: () -> Unit,
    onTapScreen: () -> Unit,
) {
    var seconds by remember { mutableIntStateOf(0) }
    var animPhase by remember { mutableFloatStateOf(0f) }
    var clockText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(5000)
        }
    }

    LaunchedEffect(phase) {
        if (phase == WearPhase.RECORDING) {
            seconds = 0
            while (true) {
                delay(1000)
                seconds++
            }
        }
    }

    LaunchedEffect(phase) {
        when (phase) {
            WearPhase.RECORDING, WearPhase.SENDING -> {
                while (true) {
                    if (phase == WearPhase.RECORDING) onSampleAmplitude()
                    animPhase = (animPhase + 0.10f) % (2f * PI.toFloat())
                    delay(33)
                }
            }
            WearPhase.IDLE -> {
                while (true) {
                    animPhase = (animPhase + 0.04f) % (2f * PI.toFloat())
                    delay(80)
                }
            }
            else -> Unit
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureOledBlack)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapScreen,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val center = Offset(w / 2f, h / 2f)
            val outerRadius = (size.minDimension / 2f) - 2.dp.toPx()
            val pi = PI.toFloat()

            // Ondas volumétricas suaves (espelho do GradientWaves 3D — zero contornos cartoon)
            val drawVolumetricGlow = { intensity: Float ->
                val boost = 0.72f + 0.48f * voiceLevel
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            WaveSky.copy(alpha = 0.24f * intensity * boost),
                            WaveHorizon.copy(alpha = 0.44f * intensity),
                            PureOledBlack,
                        ),
                        center = Offset(w * (0.50f + 0.18f * sin(animPhase)), h * 0.92f),
                        radius = w * 0.92f,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            WaveDeepBlue.copy(alpha = 0.30f * intensity * boost),
                            DeepNavy.copy(alpha = 0.28f * intensity),
                            Color.Transparent,
                        ),
                        center = Offset(w * (0.20f + 0.16f * cos(animPhase * 0.8f)), h * (0.52f + 0.12f * sin(animPhase * 0.7f))),
                        radius = w * 0.68f,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            WaveHorizon.copy(alpha = 0.36f * intensity),
                            Color.Transparent,
                        ),
                        center = Offset(w * (0.82f + 0.14f * sin(animPhase * 0.6f)), h * (0.36f + 0.10f * cos(animPhase * 0.9f))),
                        radius = w * 0.62f,
                    ),
                )
            }

            when (phase) {
                WearPhase.RECORDING -> {
                    drawVolumetricGlow(1.0f)
                    val waveBrush = Brush.sweepGradient(
                        colors = listOf(
                            WaveHorizon,
                            WaveDeepBlue,
                            WaveSky,
                            WaveCrest,
                            WaveSky,
                            WaveDeepBlue,
                            WaveHorizon,
                        ),
                        center = center,
                    )
                    rotate(degrees = (animPhase / (2f * pi)) * 360f, pivot = center) {
                        drawCircle(
                            brush = waveBrush,
                            radius = outerRadius,
                            center = center,
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                    val barCount = 52
                    val minLen = 1.4.dp.toPx()
                    val maxLen = 5.2.dp.toPx()
                    val strokeW = 1.3.dp.toPx()
                    for (i in 0 until barCount) {
                        val angle = (i.toFloat() / barCount) * 2f * pi
                        val mod = 0.45f + 0.55f * sin(angle * 4f + animPhase * 2f)
                        val len = minLen + (maxLen - minLen) * mod * (0.28f + 0.72f * voiceLevel)
                        val startR = outerRadius - len
                        drawLine(
                            brush = waveBrush,
                            start = Offset(center.x + startR * cos(angle), center.y + startR * sin(angle)),
                            end = Offset(center.x + outerRadius * cos(angle), center.y + outerRadius * sin(angle)),
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round,
                        )
                    }
                }
                WearPhase.SENDING -> {
                    drawVolumetricGlow(0.65f)
                    drawCircle(
                        color = WaveHorizon.copy(alpha = 0.50f),
                        radius = outerRadius,
                        center = center,
                        style = Stroke(width = 1.6.dp.toPx()),
                    )
                    val sweepDeg = (animPhase / (2f * pi)) * 360f
                    val arcInset = 2.dp.toPx()
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(WaveDeepBlue, WaveSky, WaveCrest, WaveSky),
                            center = center,
                        ),
                        startAngle = sweepDeg,
                        sweepAngle = 115f,
                        useCenter = false,
                        topLeft = Offset(arcInset, arcInset),
                        size = Size(w - arcInset * 2f, h - arcInset * 2f),
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
                WearPhase.SENT -> {
                    drawVolumetricGlow(0.40f)
                    drawCircle(
                        color = WaveEmerald,
                        radius = outerRadius,
                        center = center,
                        style = Stroke(width = 2.2.dp.toPx()),
                    )
                }
                WearPhase.QUEUED -> {
                    drawVolumetricGlow(0.35f)
                    drawCircle(
                        color = SubtleAmber,
                        radius = outerRadius,
                        center = center,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
                WearPhase.IDLE -> {
                    val breath = 0.34f + 0.14f * sin(animPhase)
                    drawVolumetricGlow(breath)
                }
            }
        }

        // Centro discreto: logo oficial PinVoice (PV) + relógio + status
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = "PinVoice",
                modifier = Modifier
                    .size(28.dp)
                    .alpha(if (phase == WearPhase.IDLE) 0.72f else 0.90f),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = clockText,
                color = StealthClockText.copy(alpha = 0.88f),
                fontSize = 28.sp,
                fontWeight = FontWeight.Light,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = when (phase) {
                    WearPhase.RECORDING -> "%02d:%02d".format(seconds / 60, seconds % 60)
                    WearPhase.SENDING -> statusHint
                    WearPhase.SENT -> "✓"
                    WearPhase.QUEUED -> statusHint
                    WearPhase.IDLE -> statusHint.ifBlank { "Toque" }
                },
                color = when (phase) {
                    WearPhase.RECORDING -> WaveSky
                    WearPhase.SENDING -> WaveCrest.copy(alpha = 0.85f)
                    WearPhase.SENT -> WaveEmerald
                    WearPhase.QUEUED -> SubtleAmber
                    else -> StealthDimText
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }
    }
}
