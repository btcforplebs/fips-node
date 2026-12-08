package com.havenapp.fipsnode.ui

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The backdrop behind the switch, in the style of the FIPS logo: pale cyan
 * nodes and links glowing on navy. On: a 3D mesh turning slowly, with a few
 * bright packets running along the links. Off: dim and still.
 *
 * The same mesh, motion and limits as the iOS app (MeshBackground.swift):
 * one Canvas, at most 30 frames a second, glow is a radial gradient per node
 * (no blur), and the clock stops when the node is off, the app is not in
 * front, or animations are off in Android's settings.
 */
@Composable
fun MeshBackdrop(on: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val motionOff = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val animating = on && resumed && !motionOff

    // Seconds on the clock; frozen (not reset) while paused, so it resumes where it stopped.
    var t by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(animating) {
        if (!animating) return@LaunchedEffect
        var last = withFrameNanos { it }
        var sinceDraw = 0L
        while (true) {
            val now = withFrameNanos { it }
            sinceDraw += now - last
            last = now
            if (sinceDraw >= FRAME_NS) {
                t += sinceDraw / 1e9
                sinceDraw = 0
            }
        }
    }
    val dim by animateFloatAsState(if (on) 1f else 0.35f, tween(400), label = "mesh-dim")

    Canvas(modifier.alpha(dim).clearAndSetSemantics {}) {
        Mesh3D.shared.draw(this, t, on)
    }
}

private const val FRAME_NS = 1_000_000_000L / 30

/** A seeded, logo-like blob of points, each linked to its nearest neighbours. Same mesh every launch. */
internal class Mesh3D private constructor(
    private val xs: DoubleArray, private val ys: DoubleArray, private val zs: DoubleArray,
    private val edges: List<Pair<Int, Int>>,
) {
    private val n = xs.size
    internal val edgeCount get() = edges.size
    private val sx = FloatArray(n)
    private val sy = FloatArray(n)
    private val depth = DoubleArray(n)
    private val order = Array(n) { it }

    fun draw(scope: DrawScope, t: Double, on: Boolean) = with(scope) {
        // A slow turn about the vertical axis, plus a gentle nod.
        val a = t * 0.16 + 0.6
        val tilt = 0.32 + sin(t * 0.21) * 0.10
        val sa = sin(a); val ca = cos(a); val st = sin(tilt); val ct = cos(tilt)
        val scale = min(size.width, size.height) * 0.36
        val cx = size.width / 2; val cy = size.height / 2
        val camera = 3.2

        for (i in 0 until n) {
            val x1 = xs[i] * ca + zs[i] * sa
            val z1 = -xs[i] * sa + zs[i] * ca
            val y2 = ys[i] * ct - z1 * st
            val z2 = ys[i] * st + z1 * ct
            val k = camera / (camera - z2)
            sx[i] = (cx + x1 * k * scale).toFloat()
            sy[i] = (cy + y2 * k * scale).toFloat()
            depth[i] = (z2 + 1.2) / 2.4 // 0 far .. 1 near
        }

        // Links, fainter at the back.
        for ((i, j) in edges) {
            val d = (depth[i] + depth[j]) / 2
            drawLine(
                Look.cyan.copy(alpha = (0.10 + 0.40 * d).toFloat().coerceIn(0f, 1f)),
                Offset(sx[i], sy[i]), Offset(sx[j], sy[j]),
                strokeWidth = ((0.6 + 0.6 * d) * density).toFloat(),
            )
        }

        // Packets: a few bright dots running along links, only while on.
        if (on && t > 0) {
            for (k in 0 until 7) {
                val phase = t / 1.6 + k * 0.3
                val (i, j) = edges[((k * 37) + phase.toInt()) % edges.size]
                val f = (phase % 1.0).toFloat()
                val p = Offset(sx[i] + (sx[j] - sx[i]) * f, sy[i] + (sy[j] - sy[i]) * f)
                glow(p, 9 * density, Look.cyanBright, 0.55f)
                drawCircle(Color.White.copy(alpha = 0.9f), 1.6f * density, p)
            }
        }

        // Nodes back to front: soft halo, bright core.
        order.sortBy { depth[it] }
        for (i in order) {
            val d = depth[i]
            val r = ((1.4 + 2.4 * d) * density).toFloat()
            val p = Offset(sx[i], sy[i])
            glow(p, r * 4.5f, Look.cyan, if (on) (0.18 + 0.30 * d).toFloat() else 0.12f)
            drawCircle(Look.cyanBright.copy(alpha = (0.45 + 0.55 * d).toFloat().coerceIn(0f, 1f)), r, p)
        }
    }

    private fun DrawScope.glow(c: Offset, radius: Float, color: Color, alpha: Float) {
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = alpha.coerceIn(0f, 1f)), color.copy(alpha = 0f)), c, radius),
            radius, c,
        )
    }

    companion object {
        val shared: Mesh3D by lazy { make(78, 0xF195L) }

        fun make(count: Int, seed: Long): Mesh3D {
            val rng = SplitMix(seed)
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val zs = ArrayList<Double>()
            while (xs.size < count) {
                val x = rng.next() * 2 - 1; val y = rng.next() * 2 - 1; val z = rng.next() * 2 - 1
                val r2 = x * x + y * y + z * z
                if (r2 <= 1 && r2 > 0.04) { xs += x; ys += y * 1.1; zs += z }
            }
            fun d2(a: Int, b: Int): Double {
                val dx = xs[a] - xs[b]; val dy = ys[a] - ys[b]; val dz = zs[a] - zs[b]
                return dx * dx + dy * dy + dz * dz
            }
            val seen = HashSet<Int>()
            val edges = ArrayList<Pair<Int, Int>>()
            for (i in 0 until count) {
                (0 until count).filter { it != i }.sortedBy { d2(i, it) }.take(3).forEach { j ->
                    val lo = min(i, j); val hi = maxOf(i, j)
                    if (seen.add(lo * count + hi)) edges += lo to hi
                }
            }
            return Mesh3D(xs.toDoubleArray(), ys.toDoubleArray(), zs.toDoubleArray(), edges)
        }
    }
}

/** SplitMix64, so the mesh is the same on every launch (and matches iOS for the same seed). */
internal class SplitMix(seed: Long) {
    private var state = seed
    fun next(): Double {
        state += -0x61c8864680b583ebL // 0x9E3779B97F4A7C15
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L // 0xBF58476D1CE4E5B9
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L // 0x94D049BB133111EB
        z = z xor (z ushr 31)
        return (z ushr 11).toDouble() / (1L shl 53).toDouble()
    }
}
