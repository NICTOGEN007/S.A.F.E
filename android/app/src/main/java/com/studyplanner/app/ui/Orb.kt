package com.studyplanner.app.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** What the orb is doing, which sets its colour and motion. The same five states as the desktop app's orb. */
enum class OrbMode { Idle, Listening, Thinking, Speaking, Error }

/** Colours of the core, rim and highlights, how much the voice moves the orb, and which way ripples travel. */
private class Look(val a: Int, val b: Int, val c: Int, val gain: Float, val rest: Float, val swirl: Float, val rings: Int)

// Straight from ui/qml/Orb.qml in the desktop app.
private fun look(mode: OrbMode) = when (mode) {
    OrbMode.Idle -> Look(0x2b3b60, 0x4d628c, 0x8aa1cf, 0f, 0f, 0f, 0)
    OrbMode.Listening -> Look(0x00d0ff, 0x1f6bff, 0xa6ecff, 1f, 0.05f, 0f, -1)
    OrbMode.Thinking -> Look(0x8a45f0, 0x4a2a9c, 0xd2b3ff, 0f, 0.12f, 1f, 0)
    OrbMode.Speaking -> Look(0xffa03c, 0xff5b36, 0xffdc8a, 1f, 0.06f, 0f, 1)
    OrbMode.Error -> Look(0x8d3f49, 0x5b262d, 0xa8626b, 0f, 0f, 0f, 0)
}

/**
 * The orb's motion, frame by frame: the loudness as drawn (quick to rise, slow to fall), the kick on a sudden
 * loud sound, ripples, and colours that ease between modes. Time-based, so it looks the same at any frame rate.
 * A plain class so it can be tested without a screen.
 */
class OrbSim {
    var time = 0f; private set
    var shown = 0f; private set
    var punch = 0f; private set
    var swirl = 0f; private set
    val a = floatArrayOf(0.17f, 0.23f, 0.38f)
    val b = floatArrayOf(0.30f, 0.38f, 0.55f)
    val c = floatArrayOf(0.54f, 0.63f, 0.81f)

    /** Seconds since each of four ripples began (negative = free) and how strong each is (negative closes in). */
    val ringAge = floatArrayOf(-1f, -1f, -1f, -1f)
    val ringPower = floatArrayOf(0f, 0f, 0f, 0f)
    private var lastRing = -10f
    private var nextRing = 0

    fun step(dt: Float, mode: OrbMode, level: Float) {
        val look = look(mode)
        time += dt

        // Quiet sounds count for more than a straight line would give them, so ordinary speech moves it.
        val boosted = min(1f, min(1f, level).pow(0.8f) * 1.25f)
        val target = max(look.rest, boosted * look.gain)
        val before = shown
        shown += (target - before) * (1f - exp(-dt / (if (target > before) 0.04f else 0.20f)))
        val rise = max(0f, shown - before) / max(dt, 0.001f)
        punch += (min(1f, rise * 0.25f) - punch) * (1f - exp(-dt / 0.10f))

        val ease = 1f - exp(-dt / 0.15f)
        ease(a, look.a, ease); ease(b, look.b, ease); ease(c, look.c, ease)
        swirl += (look.swirl - swirl) * (1f - exp(-dt / 0.23f))

        for (i in 0 until RINGS) {
            if (ringAge[i] >= 0f) {
                ringAge[i] += dt
                if (ringAge[i] > RING_LIFE) ringAge[i] = -1f
            }
        }
        // A new ripple starts on a sudden rise in loudness, and steadily while the voice stays loud.
        val since = time - lastRing
        val steady = shown > 0.3f && since > 1.1f - 0.7f * shown
        if (look.rings != 0 && since > 0.28f && (punch > 0.3f || steady)) {
            ringAge[nextRing] = 0f
            ringPower[nextRing] = look.rings * (0.45f + 0.55f * min(1f, shown * 1.4f))
            nextRing = (nextRing + 1) % RINGS
            lastRing = time
        }
    }

    private fun ease(now: FloatArray, to: Int, k: Float) {
        now[0] += ((to shr 16 and 0xFF) / 255f - now[0]) * k
        now[1] += ((to shr 8 and 0xFF) / 255f - now[1]) * k
        now[2] += ((to and 0xFF) / 255f - now[2]) * k
    }

    companion object {
        const val RINGS = 4
        const val RING_LIFE = 1.6f // keep in sync with the shader
        const val IDLE_FRAME_S = 1f / 31f
    }
}

/**
 * The assistant's orb: a glowing sphere that breathes when idle and moves with the voice, with ripples, a halo
 * and sparks around it. Same look as the desktop app. [level] is 0..1 loudness: the microphone while listening,
 * the assistant's own voice while it speaks.
 */
@Composable
fun Orb(mode: OrbMode, level: Float, modifier: Modifier = Modifier) {
    val sim = remember { OrbSim() }
    val liveMode by rememberUpdatedState(mode)
    val liveLevel by rememberUpdatedState(level)
    var frame by remember { mutableLongStateOf(0L) }

    LaunchedEffect(sim) {
        var last = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
                // Breathing at rest looks the same at 30 fps, and skipping the other frames spares the GPU its shader
                // pass. Anything moving with a voice, or any change of mode, runs at the full refresh rate.
                if (last != 0L && liveMode == OrbMode.Idle && liveLevel < 0.02f && dt < OrbSim.IDLE_FRAME_S) return@withFrameNanos
                last = now
                sim.step(dt, liveMode, liveLevel)
                frame++
            }
        }
    }

    if (Build.VERSION.SDK_INT >= 33) ShaderOrb(sim, frame, modifier) else PlainOrb(sim, frame, modifier)
}

@RequiresApi(33)
@Composable
private fun ShaderOrb(sim: OrbSim, frame: Long, modifier: Modifier) {
    val shader = remember { RuntimeShader(ORB_SHADER) }
    Canvas(modifier) {
        frame // redraw on every step
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("time", sim.time)
        shader.setFloatUniform("level", sim.shown)
        shader.setFloatUniform("swirl", sim.swirl)
        shader.setFloatUniform("punch", sim.punch)
        shader.setFloatUniform("ringAge", sim.ringAge[0], sim.ringAge[1], sim.ringAge[2], sim.ringAge[3])
        shader.setFloatUniform("ringPower", sim.ringPower[0], sim.ringPower[1], sim.ringPower[2], sim.ringPower[3])
        shader.setFloatUniform("colorA", sim.a[0], sim.a[1], sim.a[2], 1f)
        shader.setFloatUniform("colorB", sim.b[0], sim.b[1], sim.b[2], 1f)
        shader.setFloatUniform("colorC", sim.c[0], sim.c[1], sim.c[2], 1f)
        drawRect(ShaderBrush(shader))
    }
}

/** Android 10 to 12 cannot run the shader, so they get the orb without the ripples, halo and sparks. */
@Composable
private fun PlainOrb(sim: OrbSim, frame: Long, modifier: Modifier) {
    Canvas(modifier) {
        frame
        val middle = Offset(size.width / 2, size.height / 2)
        val radius = min(size.width, size.height) / 2 * 0.40f * (1f + 0.34f * sim.shown + 0.12f * sim.punch - 0.08f * sim.swirl)
        val core = Color(sim.a[0], sim.a[1], sim.a[2])
        val rim = Color(sim.b[0], sim.b[1], sim.b[2])
        val light = Color(sim.c[0], sim.c[1], sim.c[2])
        drawCircle(
            Brush.radialGradient(
                listOf(rim.copy(alpha = 0.30f + 0.5f * sim.shown), Color.Transparent),
                center = middle, radius = radius * 2.2f,
            ),
            radius * 2.2f, middle,
        )
        drawCircle(
            Brush.radialGradient(listOf(light, core, rim), center = middle - Offset(radius * 0.25f, radius * 0.25f), radius = radius * 1.3f),
            radius, middle,
        )
    }
}

// The desktop orb's fragment shader (ui/qml/orb.frag), written for Android's shading language. The drawing is
// the same; only the way it receives its values and returns its colour differs.
private const val ORB_SHADER = """
uniform float2 size;
uniform float time;
uniform float level;
uniform float swirl;
uniform float punch;
uniform float4 ringAge;
uniform float4 ringPower;
uniform float4 colorA;
uniform float4 colorB;
uniform float4 colorC;

const float RING_LIFE = 1.6;
const int SPARKS = 28;

float2x2 rot(float a) {
    float c = cos(a);
    float s = sin(a);
    return float2x2(c, -s, s, c);
}

float hash(float n) {
    return fract(sin(n * 12.9898) * 43758.5453);
}

float ripple(float dist, float age, float power, float radius) {
    if (age < 0.0) return 0.0;
    float u = age / RING_LIFE;
    float r = power > 0.0 ? radius * 1.10 + u * 0.46 : radius * 1.80 - u * 0.62;
    float k = (dist - r) / (0.012 + 0.03 * u);
    return exp(-k * k) * abs(power) * smoothstep(0.0, 0.08, u) * (1.0 - smoothstep(0.3, 1.0, u));
}

half4 main(float2 fragCoord) {
    float2 p = (fragCoord / size - 0.5) * 2.0;
    float dist = length(p);
    float ang = atan(p.y, p.x);
    float t = time;

    float breath = 0.010 * sin(t * 1.3);
    float radius = 0.40 * (1.0 + 0.34 * level + 0.12 * punch - 0.08 * swirl) + breath;

    float wobble = level * (0.085 * sin(3.0 * ang + t * 2.1)
                          + 0.060 * sin(5.0 * ang - t * 2.9)
                          + 0.040 * sin(7.0 * ang + t * 3.7))
                 + (0.016 + 0.018 * level) * sin(2.0 * ang + t * 0.9);
    float edge = radius * (1.0 + wobble);

    float body = 1.0 - smoothstep(edge - 0.010, edge + 0.010, dist);

    float gr = mix(radius, edge, smoothstep(0.0, 0.6, dist / radius));
    float g = clamp(dist / max(gr, 0.001), 0.0, 1.0);
    float3 inner = mix(colorA.rgb, colorB.rgb, pow(g, 1.35));

    float2 q = rot(t * (0.25 + 1.1 * swirl)) * p;
    float flow = 0.5 + 0.5 * sin(q.x * 5.0 + sin(q.y * 3.6 + t * 1.2) * 1.6 + t * 0.7);
    float2 h1 = rot(t * (0.55 + 1.6 * swirl)) * float2(0.48 * radius, 0.0);
    float2 h2 = rot(-t * (0.40 + 1.3 * swirl) + 2.1) * float2(0.36 * radius, 0.0);
    float blob = exp(-dot(p - h1, p - h1) / (0.020 + 0.02 * level))
               + 0.8 * exp(-dot(p - h2, p - h2) / (0.016 + 0.02 * level));
    inner += colorC.rgb * (blob * (0.50 + 0.45 * level) + flow * 0.16 * (1.0 - g));
    inner += colorC.rgb * smoothstep(0.55, 1.0, g) * 0.16;
    inner *= 1.0 + 0.40 * level + 0.25 * punch;

    float outside = max(dist - edge, 0.0);
    float glow = exp(-outside * 6.5) * (0.26 + 0.85 * level + 0.3 * punch) * (1.0 - body);

    float auraR = radius * (1.22 + 0.10 * level);
    float flowRing = 0.5 + 0.5 * sin(ang * 5.0 + t * (1.1 + 2.0 * swirl) + sin(dist * 11.0 - t * 2.0) * 2.2);
    float auraK = (dist - auraR) / (0.045 + 0.05 * level);
    float aura = exp(-auraK * auraK) * (0.10 + 0.60 * level) * flowRing;

    float haloR = radius * (1.42 + 0.14 * level) + 0.01 * sin(t * 2.0);
    float dashes = 0.55 + 0.45 * sin(ang * 14.0 - t * 1.4);
    float comet = pow(0.5 + 0.5 * cos(ang - t * 2.6), 5.0);
    float haloShape = mix(dashes, comet, swirl);
    float haloK = (dist - haloR) / (0.007 + 0.010 * level);
    float halo = exp(-haloK * haloK) * haloShape * (0.22 + 0.60 * level + 0.55 * swirl);

    float sparks = 0.0;
    for (int i = 0; i < SPARKS; i++) {
        float fi = float(i);
        float dir = (mod(fi, 2.0) < 1.0) ? 1.0 : -1.0;
        float speed = (0.12 + 0.35 * hash(fi + 3.0)) * (1.0 + 2.8 * level + 3.0 * swirl) * dir;
        float a = hash(fi) * 6.2831853 + t * speed;
        float spread = 1.22 + 0.75 * hash(fi + 7.0) * (1.0 - 0.45 * swirl) + 0.30 * level * sin(t * 2.5 + fi);
        float2 sp = float2(cos(a), sin(a)) * radius * spread;
        float sz = 0.005 + 0.007 * hash(fi + 11.0) + 0.004 * level;
        float twinkle = 0.55 + 0.45 * sin(t * (1.5 + 2.0 * hash(fi + 5.0)) + fi * 2.7);
        float2 d = p - sp;
        sparks += exp(-dot(d, d) / (sz * sz)) * twinkle * (0.20 + 0.95 * level + 0.45 * swirl);
    }

    float rings = ripple(dist, ringAge.x, ringPower.x, radius)
                + ripple(dist, ringAge.y, ringPower.y, radius)
                + ripple(dist, ringAge.z, ringPower.z, radius)
                + ripple(dist, ringAge.w, ringPower.w, radius);

    float outsideMask = 1.0 - body;
    float3 extraRgb = (colorC.rgb * (rings + sparks) + mix(colorB.rgb, colorC.rgb, 0.5) * halo + colorB.rgb * aura) * outsideMask;
    float extraA = clamp(rings + sparks + halo + aura, 0.0, 1.0) * outsideMask;

    float fade = 1.0 - smoothstep(0.86, 1.0, dist);

    float3 rgb = inner * body + colorB.rgb * glow + extraRgb;
    float alpha = clamp(body + glow + extraA, 0.0, 1.0);
    return half4(half3(rgb * fade), half(alpha * fade));
}
"""
