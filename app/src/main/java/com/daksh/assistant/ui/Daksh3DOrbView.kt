package com.daksh.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class OrbMode {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    LIVE,
    ERROR,
}

class Daksh3DOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var orbMode: OrbMode = OrbMode.IDLE
    private var targetAmplitude: Float = 0f
    private var smoothedAmplitude: Float = 0f

    private var yawRad: Double = 0.0
    private var pitchRad: Double = 0.34
    private var lastFrameMs: Long = 0L
    private var timeSec: Double = 0.0
    private var isAnimating: Boolean = false

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shimmerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    // Cached shaders updated only when view dimensions change
    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0
    private var sweepShader: SweepGradient? = null

    // Precomputed 3D unit sphere particle lattice (zero per-frame allocation)
    private val particles: Array<SpherePoint> = buildFibonacciSphere(count = 132)
    private val projectedBuffer = FloatArray(particles.size * 3) // x, y, z per particle
    private val sortedIndices = IntArray(particles.size) { it }

    // Precomputed latitude/longitude ring unit coords
    private val ringSegments = 56
    private val latAnglesDeg = doubleArrayOf(-60.0, -32.0, 0.0, 32.0, 60.0)
    private val lonAnglesDeg = doubleArrayOf(0.0, 45.0, 90.0, 135.0)
    private val ringXs = FloatArray(ringSegments + 1)
    private val ringYs = FloatArray(ringSegments + 1)
    private val ringZs = FloatArray(ringSegments + 1)

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAnimating) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0.016 else ((now - lastFrameMs).coerceIn(1L, 48L) / 1000.0)
            lastFrameMs = now
            timeSec += dt

            val speedMultiplier = when (orbMode) {
                OrbMode.IDLE -> 0.42
                OrbMode.LISTENING -> 1.15
                OrbMode.THINKING -> 1.55
                OrbMode.SPEAKING -> 1.25
                OrbMode.LIVE -> 1.38
                OrbMode.ERROR -> 0.65
            }
            yawRad += dt * speedMultiplier
            pitchRad = 0.30 + sin(timeSec * 0.55) * 0.16

            // Synthetic audio-envelope fallback when active without external RMS
            val syntheticWave = when (orbMode) {
                OrbMode.IDLE -> (0.04 + 0.03 * sin(timeSec * 1.9)).toFloat()
                OrbMode.LISTENING -> (0.34 + 0.24 * sin(timeSec * 9.5) + 0.12 * cos(timeSec * 14.3)).toFloat()
                OrbMode.THINKING -> (0.24 + 0.16 * sin(timeSec * 6.2)).toFloat()
                OrbMode.SPEAKING -> (0.42 + 0.28 * sin(timeSec * 11.4) + 0.15 * sin(timeSec * 17.8)).toFloat()
                OrbMode.LIVE -> (0.36 + 0.22 * sin(timeSec * 7.8) + 0.14 * cos(timeSec * 12.6)).toFloat()
                OrbMode.ERROR -> (0.12 + 0.08 * sin(timeSec * 8.0)).toFloat()
            }.coerceIn(0f, 1f)

            val desiredAmp = maxOf(targetAmplitude, syntheticWave)
            smoothedAmplitude += (desiredAmp - smoothedAmplitude) * (dt.toFloat() * 11f).coerceAtMost(1f)

            invalidate()
            postOnAnimation(this)
        }
    }

    fun setMode(mode: OrbMode) {
        if (orbMode != mode) {
            orbMode = mode
            invalidate()
        }
    }

    fun setAmplitude(value: Float) {
        targetAmplitude = value.coerceIn(0f, 1f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) {
            startLoop()
        } else {
            stopLoop()
        }
    }

    private fun startLoop() {
        if (isAnimating) return
        isAnimating = true
        lastFrameMs = 0L
        postOnAnimation(frameRunnable)
    }

    private fun stopLoop() {
        isAnimating = false
        removeCallbacks(frameRunnable)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedWidth = w
        cachedHeight = h
        if (w > 0 && h > 0) {
            val cx = w / 2f
            val cy = h / 2f
            sweepShader = SweepGradient(
                cx,
                cy,
                intArrayOf(
                    COLOR_EMERALD,
                    COLOR_MINT,
                    COLOR_TEAL,
                    Color.TRANSPARENT,
                    COLOR_EMERALD,
                ),
                floatArrayOf(0f, 0.25f, 0.5f, 0.78f, 1f),
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = cachedWidth.takeIf { it > 0 } ?: width
        val h = cachedHeight.takeIf { it > 0 } ?: height
        if (w <= 0 || h <= 0) return

        val cx = w / 2f
        val cy = h / 2f
        val baseRadius = minOf(w, h) * 0.34f
        val amp = smoothedAmplitude
        val dynamicRadius = baseRadius * (1f + amp * 0.14f)

        val primaryColor = accentColorForMode(orbMode)
        val secondaryColor = secondaryColorForMode(orbMode)
        val density = resources.displayMetrics.density

        // 1. Ambient outer emerald-mint radial halo shader
        val haloRadius = (minOf(w, h) * 0.5f) * (0.92f + amp * 0.08f)
        haloPaint.shader = RadialGradient(
            cx,
            cy,
            haloRadius,
            intArrayOf(
                withAlpha(primaryColor, (52 + amp * 65).toInt().coerceAtMost(140)),
                withAlpha(secondaryColor, (22 + amp * 35).toInt().coerceAtMost(75)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, haloRadius, haloPaint)

        // 2. Subtle rotating sweep orbital ring around sphere
        val sweepR = baseRadius * (1.28f + amp * 0.08f)
        shimmerRingPaint.shader = if (orbMode == OrbMode.ERROR) null else sweepShader
        shimmerRingPaint.color = if (orbMode == OrbMode.ERROR) withAlpha(COLOR_DANGER, 150) else Color.WHITE
        shimmerRingPaint.alpha = (110 + amp * 95).toInt().coerceAtMost(220)
        shimmerRingPaint.strokeWidth = (1.6f + amp * 1.1f) * density
        canvas.save()
        canvas.rotate((timeSec * 36.0 * if (orbMode == OrbMode.THINKING) 2.2 else 1.0).toFloat(), cx, cy)
        canvas.drawCircle(cx, cy, sweepR, shimmerRingPaint)
        canvas.restore()

        // 3. Secondary counter-tilted thin ring
        outerRingPaint.color = withAlpha(COLOR_TEAL, (70 + amp * 80).toInt().coerceAtMost(175))
        outerRingPaint.strokeWidth = 1.1f * density
        canvas.save()
        canvas.rotate(-(timeSec * 22.0).toFloat(), cx, cy)
        canvas.scale(1.0f, 0.42f + amp * 0.14f, cx, cy)
        canvas.drawCircle(cx, cy, baseRadius * 1.38f, outerRingPaint)
        canvas.restore()

        // 4. Inner translucent 3D glowing core sphere
        val coreR = dynamicRadius * (0.48f + amp * 0.12f)
        corePaint.shader = RadialGradient(
            cx - coreR * 0.25f,
            cy - coreR * 0.25f,
            coreR * 1.2f,
            intArrayOf(
                withAlpha(Color.WHITE, (90 + amp * 85).toInt().coerceAtMost(190)),
                withAlpha(secondaryColor, (115 + amp * 75).toInt().coerceAtMost(210)),
                withAlpha(primaryColor, (45 + amp * 50).toInt().coerceAtMost(120)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.34f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, coreR, corePaint)

        // 5. Rotating 3D latitude & longitude rings
        val cosY = cos(yawRad)
        val sinY = sin(yawRad)
        val cosP = cos(pitchRad)
        val sinP = sin(pitchRad)

        drawLatitudeRings(canvas, cx, cy, dynamicRadius, amp, cosY, sinY, cosP, sinP, primaryColor, density)
        drawLongitudeRings(canvas, cx, cy, dynamicRadius, amp, cosY, sinY, cosP, sinP, secondaryColor, density)

        // 6. Depth-sorted 3D glowing particle lattice
        val focal = baseRadius * 3.6f
        for (i in particles.indices) {
            val pt = particles[i]
            val ripple = 1.0 + amp * 0.18 * sin(timeSec * 8.5 + pt.phase)
            val rx = pt.x * ripple
            val ry = pt.y * ripple
            val rz = pt.z * ripple

            val x1 = rx * cosY + rz * sinY
            val z1 = -rx * sinY + rz * cosY
            val y2 = ry * cosP - z1 * sinP
            val z2 = ry * sinP + z1 * cosP

            val depthScale = focal / (focal - (z2.toFloat() * dynamicRadius))
            val sx = cx + (x1.toFloat() * dynamicRadius) * depthScale
            val sy = cy + (y2.toFloat() * dynamicRadius) * depthScale

            val offset = i * 3
            projectedBuffer[offset] = sx
            projectedBuffer[offset + 1] = sy
            projectedBuffer[offset + 2] = z2.toFloat()
            sortedIndices[i] = i
        }

        // Insertion sort by Z depth (fast & zero allocation for 132 elements)
        for (i in 1 until sortedIndices.size) {
            val key = sortedIndices[i]
            val keyZ = projectedBuffer[key * 3 + 2]
            var j = i - 1
            while (j >= 0 && projectedBuffer[sortedIndices[j] * 3 + 2] > keyZ) {
                sortedIndices[j + 1] = sortedIndices[j]
                j -= 1
            }
            sortedIndices[j + 1] = key
        }

        for (k in sortedIndices.indices) {
            val idx = sortedIndices[k]
            val offset = idx * 3
            val sx = projectedBuffer[offset]
            val sy = projectedBuffer[offset + 1]
            val zNorm = ((projectedBuffer[offset + 2] + 1f) * 0.5f).coerceIn(0f, 1f)

            val alpha = (42 + zNorm * 195 + amp * 30).toInt().coerceIn(30, 255)
            val radiusPx = (1.15f + zNorm * 2.4f + amp * 1.15f) * density
            val blendColor = when {
                idx % 3 == 0 -> primaryColor
                idx % 3 == 1 -> secondaryColor
                else -> COLOR_TEAL
            }

            particlePaint.color = withAlpha(blendColor, alpha)
            canvas.drawCircle(sx, sy, radiusPx, particlePaint)
        }
    }

    private fun drawLatitudeRings(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        amp: Float,
        cosY: Double,
        sinY: Double,
        cosP: Double,
        sinP: Double,
        color: Int,
        density: Float,
    ) {
        val focal = radius * 3.6f
        meshPaint.strokeWidth = (1.05f + amp * 0.6f) * density
        for (latDeg in latAnglesDeg) {
            val lat = latDeg * PI / 180.0
            val ringR = cos(lat)
            val yBase = sin(lat)

            for (s in 0..ringSegments) {
                val theta = (s.toDouble() / ringSegments) * 2.0 * PI
                val wobble = 1.0 + amp * 0.11 * sin(theta * 4.0 + timeSec * 7.5 + lat)
                val rx = ringR * cos(theta) * wobble
                val ry = yBase * wobble
                val rz = ringR * sin(theta) * wobble

                val x1 = rx * cosY + rz * sinY
                val z1 = -rx * sinY + rz * cosY
                val y2 = ry * cosP - z1 * sinP
                val z2 = ry * sinP + z1 * cosP

                val scale = focal / (focal - z2.toFloat() * radius)
                ringXs[s] = cx + x1.toFloat() * radius * scale
                ringYs[s] = cy + y2.toFloat() * radius * scale
                ringZs[s] = z2.toFloat()
            }

            for (s in 0 until ringSegments) {
                val avgZ = (ringZs[s] + ringZs[s + 1]) * 0.5f
                val depthFactor = ((avgZ + 1f) * 0.5f).coerceIn(0f, 1f)
                meshPaint.color = withAlpha(color, (26 + depthFactor * 120 + amp * 35).toInt().coerceAtMost(215))
                canvas.drawLine(ringXs[s], ringYs[s], ringXs[s + 1], ringYs[s + 1], meshPaint)
            }
        }
    }

    private fun drawLongitudeRings(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        amp: Float,
        cosY: Double,
        sinY: Double,
        cosP: Double,
        sinP: Double,
        color: Int,
        density: Float,
    ) {
        val focal = radius * 3.6f
        meshPaint.strokeWidth = (0.95f + amp * 0.55f) * density
        for (lonDeg in lonAnglesDeg) {
            val lon = lonDeg * PI / 180.0
            val cosL = cos(lon)
            val sinL = sin(lon)

            for (s in 0..ringSegments) {
                val phi = (s.toDouble() / ringSegments) * 2.0 * PI
                val wobble = 1.0 + amp * 0.09 * cos(phi * 5.0 - timeSec * 8.0 + lon)
                val x0 = sin(phi) * cosL * wobble
                val y0 = cos(phi) * wobble
                val z0 = sin(phi) * sinL * wobble

                val x1 = x0 * cosY + z0 * sinY
                val z1 = -x0 * sinY + z0 * cosY
                val y2 = y0 * cosP - z1 * sinP
                val z2 = y0 * sinP + z1 * cosP

                val scale = focal / (focal - z2.toFloat() * radius)
                ringXs[s] = cx + x1.toFloat() * radius * scale
                ringYs[s] = cy + y2.toFloat() * radius * scale
                ringZs[s] = z2.toFloat()
            }

            for (s in 0 until ringSegments) {
                val avgZ = (ringZs[s] + ringZs[s + 1]) * 0.5f
                val depthFactor = ((avgZ + 1f) * 0.5f).coerceIn(0f, 1f)
                meshPaint.color = withAlpha(color, (20 + depthFactor * 100 + amp * 30).toInt().coerceAtMost(195))
                canvas.drawLine(ringXs[s], ringYs[s], ringXs[s + 1], ringYs[s + 1], meshPaint)
            }
        }
    }

    private fun accentColorForMode(mode: OrbMode): Int = when (mode) {
        OrbMode.IDLE -> COLOR_EMERALD
        OrbMode.LISTENING -> COLOR_MINT
        OrbMode.THINKING -> COLOR_TEAL
        OrbMode.SPEAKING -> COLOR_EMERALD
        OrbMode.LIVE -> COLOR_MINT
        OrbMode.ERROR -> COLOR_DANGER
    }

    private fun secondaryColorForMode(mode: OrbMode): Int = when (mode) {
        OrbMode.IDLE -> COLOR_MINT
        OrbMode.LISTENING -> COLOR_AMBER
        OrbMode.THINKING -> COLOR_EMERALD
        OrbMode.SPEAKING -> COLOR_MINT
        OrbMode.LIVE -> COLOR_EMERALD
        OrbMode.ERROR -> COLOR_AMBER
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun buildFibonacciSphere(count: Int): Array<SpherePoint> {
        val goldenAngle = PI * (3.0 - kotlin.math.sqrt(5.0))
        return Array(count) { i ->
            val y = 1.0 - (i.toDouble() / (count - 1).coerceAtLeast(1)) * 2.0
            val r = kotlin.math.sqrt((1.0 - y * y).coerceAtLeast(0.0))
            val theta = goldenAngle * i
            SpherePoint(
                x = cos(theta) * r,
                y = y,
                z = sin(theta) * r,
                phase = i * 0.27,
            )
        }
    }

    private data class SpherePoint(
        val x: Double,
        val y: Double,
        val z: Double,
        val phase: Double,
    )

    companion object {
        private val COLOR_EMERALD = Color.parseColor("#00E676")
        private val COLOR_MINT = Color.parseColor("#1DE9B6")
        private val COLOR_TEAL = Color.parseColor("#00BFA5")
        private val COLOR_AMBER = Color.parseColor("#FFB74D")
        private val COLOR_DANGER = Color.parseColor("#FF5252")
    }
}

@Composable
fun Daksh3DOrb(
    mode: OrbMode,
    amplitude: Float,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx -> Daksh3DOrbView(ctx) },
        update = { view ->
            view.setMode(mode)
            view.setAmplitude(amplitude)
        },
        modifier = modifier,
    )
}
