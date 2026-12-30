package com.pinvoice.app.ui

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Port nativo OpenGL ES 3.0 do shader `GradientWaves.jsx` da Web (pixel-for-pixel idêntico):
 * Ondas 3D raymarched suaves em azul profundo (#1E3A8A) -> azul celeste (#38BDF8 / #0284C7) -> gelo (#E0F2FE).
 */
@Composable
fun GradientWavesBackground(
    isLight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val supportsGles3 = remember(context) {
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            (am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30000
        }.getOrDefault(false)
    }

    if (!supportsGles3) {
        SoftVolumetricWavesFallback(isLight = isLight, paused = paused, modifier = modifier)
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val renderer = remember { GradientWavesRenderer(isLight = isLight, paused = paused) }
    val glView = remember(context) {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = if (paused) {
                GLSurfaceView.RENDERMODE_WHEN_DIRTY
            } else {
                GLSurfaceView.RENDERMODE_CONTINUOUSLY
            }
            var lastScaledW = 0
            var lastScaledH = 0
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val w = v.width
                val h = v.height
                if (w > 0 && h > 0) {
                    // Renderiza a ~55% da resolução nativa: ondas aveludadas idênticas + 60fps leves
                    val sw = max(1, (w * 0.55f).toInt())
                    val sh = max(1, (h * 0.55f).toInt())
                    if (sw != lastScaledW || sh != lastScaledH) {
                        lastScaledW = sw
                        lastScaledH = sh
                        holder.setFixedSize(sw, sh)
                    }
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, glView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView.onResume()
                Lifecycle.Event.ON_PAUSE -> glView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView.onPause()
        }
    }

    AndroidView(
        factory = { glView },
        update = { view ->
            renderer.isLight = isLight
            renderer.paused = paused
            view.renderMode = if (paused) {
                GLSurfaceView.RENDERMODE_WHEN_DIRTY
            } else {
                GLSurfaceView.RENDERMODE_CONTINUOUSLY
            }
            if (paused) view.requestRender()
        },
        modifier = modifier.fillMaxSize(),
    )
}

/**
 * Fallback suave (sem WebGL/GLES3): reproduz o clima volumétrico azul-oceano/celeste da captura
 * usando apenas gradientes radiais suaves em movimento (sem contornos finos/cartoon).
 */
@Composable
private fun SoftVolumetricWavesFallback(
    isLight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier,
) {
    var time by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(paused) {
        if (paused) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (last != 0L) {
                    time += ((nanos - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                }
                last = nanos
            }
        }
    }

    val base = if (isLight) Color(0xFFEEF4FA) else Color(0xFF050914)
    val deep = if (isLight) Color(0xFF0284C7) else Color(0xFF1E3A8A)
    val sky = if (isLight) Color(0xFF38BDF8) else Color(0xFF0E7490)
    val glow = Color(0xFF38BDF8)

    Box(modifier = modifier.fillMaxSize().background(base)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        glow.copy(alpha = if (isLight) 0.30f else 0.32f),
                        deep.copy(alpha = if (isLight) 0.22f else 0.45f),
                        Color.Transparent,
                    ),
                    center = Offset(w * (0.5f + 0.14f * sin(time * 0.25f)), h * 0.92f),
                    radius = max(w, h) * 0.95f,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        sky.copy(alpha = if (isLight) 0.22f else 0.38f),
                        Color.Transparent,
                    ),
                    center = Offset(w * (0.28f + 0.18f * cos(time * 0.21f)), h * (0.48f + 0.10f * sin(time * 0.18f))),
                    radius = max(w, h) * 0.72f,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        deep.copy(alpha = if (isLight) 0.18f else 0.42f),
                        Color.Transparent,
                    ),
                    center = Offset(w * (0.78f + 0.14f * sin(time * 0.19f)), h * (0.34f + 0.08f * cos(time * 0.22f))),
                    radius = max(w, h) * 0.68f,
                ),
            )
        }
    }
}

private class GradientWavesRenderer(
    @Volatile var isLight: Boolean,
    @Volatile var paused: Boolean,
) : GLSurfaceView.Renderer {

    private var program = 0
    private var width = 1
    private var height = 1
    private var lastFrameMs = 0L
    private var simTime = 0f
    private var clock = 0f

    private var uResolution = -1
    private var uTime = -1
    private var uClock = -1
    private var uAmplitude = -1
    private var uWaveScale = -1
    private var uWaveRatio = -1
    private var uSwell = -1
    private var uTurbulence = -1
    private var uHeight = -1
    private var uTilt = -1
    private var uZoom = -1
    private var uFogDepth = -1
    private var uBrightness = -1
    private var uHorizon = -1
    private var uWave = -1
    private var uCrest = -1
    private var uBgBase = -1
    private var uGlowTop = -1
    private var uGlowMid = -1
    private var uLight = -1
    private var uSun = -1
    private var uSteps = -1
    private var uStride = -1

    private val triangleBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(6 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
            position(0)
        }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vs == 0 || fs == 0) return

        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glBindAttribLocation(prog, 0, "aPosition")
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        val linked = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return
        }

        program = prog
        GLES30.glUseProgram(program)
        uResolution = GLES30.glGetUniformLocation(program, "uResolution")
        uTime = GLES30.glGetUniformLocation(program, "uTime")
        uClock = GLES30.glGetUniformLocation(program, "uClock")
        uAmplitude = GLES30.glGetUniformLocation(program, "uAmplitude")
        uWaveScale = GLES30.glGetUniformLocation(program, "uWaveScale")
        uWaveRatio = GLES30.glGetUniformLocation(program, "uWaveRatio")
        uSwell = GLES30.glGetUniformLocation(program, "uSwell")
        uTurbulence = GLES30.glGetUniformLocation(program, "uTurbulence")
        uHeight = GLES30.glGetUniformLocation(program, "uHeight")
        uTilt = GLES30.glGetUniformLocation(program, "uTilt")
        uZoom = GLES30.glGetUniformLocation(program, "uZoom")
        uFogDepth = GLES30.glGetUniformLocation(program, "uFogDepth")
        uBrightness = GLES30.glGetUniformLocation(program, "uBrightness")
        uHorizon = GLES30.glGetUniformLocation(program, "uHorizon")
        uWave = GLES30.glGetUniformLocation(program, "uWave")
        uCrest = GLES30.glGetUniformLocation(program, "uCrest")
        uBgBase = GLES30.glGetUniformLocation(program, "uBgBase")
        uGlowTop = GLES30.glGetUniformLocation(program, "uGlowTop")
        uGlowMid = GLES30.glGetUniformLocation(program, "uGlowMid")
        uLight = GLES30.glGetUniformLocation(program, "uLight")
        uSun = GLES30.glGetUniformLocation(program, "uSun")
        uSteps = GLES30.glGetUniformLocation(program, "uSteps")
        uStride = GLES30.glGetUniformLocation(program, "uStride")

        lastFrameMs = SystemClock.elapsedRealtime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = max(1, width)
        this.height = max(1, height)
        GLES30.glViewport(0, 0, this.width, this.height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) {
            GLES30.glClearColor(0.02f, 0.035f, 0.078f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        val dt = if (lastFrameMs > 0L) ((nowMs - lastFrameMs) / 1000f).coerceIn(0f, 0.1f) else 0.016f
        lastFrameMs = nowMs
        clock += dt
        if (!paused) {
            simTime += dt * SPEED
        }

        val light = isLight
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(program)

        GLES30.glUniform2f(uResolution, width.toFloat(), height.toFloat())
        GLES30.glUniform1f(uTime, simTime)
        GLES30.glUniform1f(uClock, clock)
        GLES30.glUniform1f(uAmplitude, AMPLITUDE)
        GLES30.glUniform1f(uWaveScale, WAVE_SCALE)
        GLES30.glUniform1f(uWaveRatio, WAVE_RATIO)
        GLES30.glUniform1f(uSwell, SWELL)
        GLES30.glUniform1f(uTurbulence, TURBULENCE)
        GLES30.glUniform1f(uHeight, HEIGHT)
        GLES30.glUniform1f(uTilt, TILT_RAD)
        GLES30.glUniform1f(uZoom, ZOOM)
        GLES30.glUniform1f(uFogDepth, FOG_DEPTH)
        GLES30.glUniform1f(uBrightness, if (light) 1.55f else 1.15f)

        // Exact palette from web/src/components/AuroraBackground.tsx
        GLES30.glUniform3f(uHorizon, 0.1176f, 0.2275f, 0.5412f) // #1e3a8a
        if (light) {
            GLES30.glUniform3f(uWave, 0.0078f, 0.5176f, 0.7804f)   // #0284c7
            GLES30.glUniform3f(uCrest, 0.2196f, 0.7412f, 0.9725f)  // #38bdf8
            GLES30.glUniform3f(uBgBase, 0.9333f, 0.9569f, 0.9804f) // #eef4fa
            GLES30.glUniform3f(uGlowTop, 0.2196f, 0.7412f, 0.9725f)
            GLES30.glUniform3f(uGlowMid, 0.1176f, 0.2275f, 0.5412f)
            GLES30.glUniform1f(uLight, 1f)
        } else {
            GLES30.glUniform3f(uWave, 0.2196f, 0.7412f, 0.9725f)   // #38bdf8
            GLES30.glUniform3f(uCrest, 0.8784f, 0.9490f, 0.9961f)  // #e0f2fe
            GLES30.glUniform3f(uBgBase, 0.0196f, 0.0353f, 0.0784f) // #050914
            GLES30.glUniform3f(uGlowTop, 0.2196f, 0.7412f, 0.9725f)
            GLES30.glUniform3f(uGlowMid, 0.1176f, 0.2275f, 0.5412f)
            GLES30.glUniform1f(uLight, 0f)
        }

        val altitude = 0.52f
        val angle = (150.0 * PI / 180.0).toFloat()
        GLES30.glUniform3f(
            uSun,
            cos(altitude) * cos(angle),
            cos(altitude) * sin(angle),
            sin(altitude),
        )
        GLES30.glUniform1f(uSteps, 56f)

        val slope = AMPLITUDE * (
            (WAVE_SCALE / 7f) * (1f + SWELL / 20f) +
                ((WAVE_SCALE * WAVE_RATIO) / 3f) * (1f + TURBULENCE / 23f)
            )
        val stride = 0.9f / max(1f, slope / 1.5f)
        GLES30.glUniform1f(uStride, stride)

        triangleBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, triangleBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        // Exatos mesmos parâmetros mobile de web/src/components/AuroraBackground.tsx
        private const val SPEED = 0.5f
        private const val AMPLITUDE = 2.3f
        private const val WAVE_SCALE = 0.5f
        private const val WAVE_RATIO = 0.9f
        private const val SWELL = 25f
        private const val TURBULENCE = 20f
        private const val HEIGHT = 5.5f
        private val TILT_RAD = (60.0 * PI / 180.0).toFloat()
        private const val ZOOM = 1.1f
        private const val FOG_DEPTH = 18f

        private const val VERTEX_SHADER = """#version 300 es
in vec2 aPosition;
void main() {
  gl_Position = vec4(aPosition, 0.0, 1.0);
}"""

        private const val FRAGMENT_SHADER = """#version 300 es
precision highp float;
uniform vec2 uResolution;
uniform float uTime;
uniform float uClock;
uniform float uAmplitude;
uniform float uWaveScale;
uniform float uWaveRatio;
uniform float uSwell;
uniform float uTurbulence;
uniform float uHeight;
uniform float uTilt;
uniform float uZoom;
uniform float uFogDepth;
uniform float uBrightness;
uniform vec3 uHorizon;
uniform vec3 uWave;
uniform vec3 uCrest;
uniform vec3 uBgBase;
uniform vec3 uGlowTop;
uniform vec3 uGlowMid;
uniform float uLight;
uniform vec3 uSun;
uniform float uSteps;
uniform float uStride;
out vec4 outColor;

const float FAR = 4000.0;
const float CAMERA_HEIGHT = 30.0;

float hash(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

vec3 surface(vec2 xy) {
  vec2 freq = vec2(uWaveScale / 7.0, (uWaveScale * uWaveRatio) / 3.0);
  vec4 tc = vec4(uTime / 0.130, uTime / 0.810, uTime / 0.200, uTime / 0.710);
  float a = xy.x + tc.x;
  float swellPhase = (xy.y + a) / 20.0 + tc.y;
  float bend = uSwell * cos(swellPhase) / 20.0;
  float mx = a + uSwell * sin(swellPhase);
  float crossPhase = xy.x / 23.0 + tc.w;
  float my = xy.y - tc.z + uTurbulence * cos(crossPhase);
  float twist = -uTurbulence * sin(crossPhase) / 23.0;
  float cx = cos(mx * freq.x);
  float cy = cos(my * freq.y);
  float h = (sin(mx * freq.x) + sin(my * freq.y)) * uAmplitude + uHeight;
  float dx = uAmplitude * (freq.x * cx * (1.0 + bend) + freq.y * cy * twist);
  float dy = uAmplitude * (freq.x * cx * bend + freq.y * cy);
  return vec3(h, dx, dy);
}

float march(vec3 origin, vec3 dir) {
  float dist = 0.0;
  for (int i = 0; i < 64; i++) {
    if (float(i) >= uSteps) break;
    float gap = origin.z + dist * dir.z - surface(origin.xy + dist * dir.xy).x;
    if (abs(gap) < 0.002 * dist + 0.01) break;
    dist += uStride * gap;
    if (!(abs(dist) < FAR)) return FAR;
  }
  return dist;
}

void main() {
  float c;
  float s;
  vec2 screenUv = gl_FragCoord.xy / uResolution;
  float vfov = (3.14159 / 2.3) / max(uZoom, 0.05);
  vec3 cam = vec3(0.0, 0.0, CAMERA_HEIGHT);
  vec2 uv = screenUv - 0.5;
  uv.x *= uResolution.x / uResolution.y;
  uv.y *= -1.0;

  vec3 dir = vec3(0.0, 0.0, -1.0);
  float ulen = length(uv);
  float xrot = vfov * ulen;
  c = cos(xrot);
  s = sin(xrot);
  dir = mat3(1.0, 0.0, 0.0, 0.0, c, -s, 0.0, s, c) * dir;
  vec2 nuv = ulen > 1e-5 ? uv / ulen : vec2(1.0, 0.0);
  dir = mat3(nuv.x, -nuv.y, 0.0, nuv.y, nuv.x, 0.0, 0.0, 0.0, 1.0) * dir;
  c = cos(uTilt);
  s = sin(uTilt);
  dir = mat3(c, 0.0, s, 0.0, 1.0, 0.0, -s, 0.0, c) * dir;

  float dist = march(cam, dir);
  vec3 pos = cam + dist * dir;
  vec3 field = surface(pos.xy);
  vec3 view = -dir;

  float crest = clamp((field.x - uHeight) / max(2.0 * uAmplitude, 0.001) * 0.5 + 0.5, 0.0, 1.0);
  vec3 body = mix(uWave, uCrest, smoothstep(0.45, 1.0, crest) * 0.5);
  vec3 normal = normalize(vec3(-field.yz * 2.5, 1.0));
  float diffuse = clamp(dot(normal, uSun) * 0.5 + 0.5, 0.0, 1.0);
  float lightness = diffuse * diffuse * (3.0 - 2.0 * diffuse);
  float rim = pow(1.0 - clamp(dot(normal, view), 0.0, 1.0), 3.0);

  vec3 col;
  float alpha;
  float haze = 1.0 - exp(-dist / (uFogDepth * 5.0));
  float fade = 1.0 - smoothstep(0.35, 1.0, haze);
  if (uLight < 0.5) {
    vec3 lit = mix(uHorizon * 0.18, body, lightness);
    lit = mix(lit, uHorizon, rim * 0.15);
    col = mix(lit, uHorizon, smoothstep(0.0, 1.0, haze)) * 0.85 * uBrightness;
    alpha = fade;
  } else {
    vec3 hue = mix(uHorizon, body, 0.35 + 0.65 * lightness);
    float density = mix(0.16, 0.9, 1.0 - lightness);
    density *= 1.0 - 0.5 * smoothstep(0.0, 1.0, haze);
    col = hue;
    alpha = fade * clamp(density * uBrightness, 0.0, 1.0);
  }

  col = clamp(col, 0.0, 1.0);
  float grain = (hash(gl_FragCoord.xy + fract(uClock) * 64.0) - 0.5) * 0.05;
  alpha = clamp(alpha * (1.0 + grain), 0.0, 1.0);

  // Compõe exatamente o radial-gradient de fundo de AuroraBackground.tsx
  vec2 gUv = vec2((screenUv.x - 0.5) / 1.2, screenUv.y / 0.8);
  float gDist = length(gUv);
  float gTop = (1.0 - smoothstep(0.0, 0.45, gDist)) * (uLight > 0.5 ? 0.24 : 0.22);
  float gMid = (1.0 - smoothstep(0.0, 0.80, gDist)) * (uLight > 0.5 ? 0.14 : 0.34);
  vec3 bg = mix(uBgBase, uGlowMid, gMid);
  bg = mix(bg, uGlowTop, gTop);

  outColor = vec4(mix(bg, col, alpha), 1.0);
}"""
    }
}
