package com.daksh.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaPulseStyle
import com.daksh.assistant.data.PersonaRegistry
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class OrbMode {
    IDLE,
    WAKE_BURST,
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
    private var persona: PersonaConfig = PersonaRegistry.getActivePersona(context)
    private var cinematicDanceEnabled: Boolean = PersonaRegistry.isCinematicOrbDanceEnabled(context)
    private var lowBatteryMode: Boolean = false
    private var targetAmplitude: Float = 0f
    private var smoothedAmplitude: Float = 0f

    private var yawRad: Double = 0.0
    private var pitchRad: Double = 0.34
    private var lastFrameMs: Long = 0L
    private var timeSec: Double = 0.0
    private var wakeBurstStartSec: Double = 0.0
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
    private val specialEffectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.MITER
    }
    private val stardustPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val hudBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
    }
    private val hudArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val eqWingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val coreLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    // Reusable geometry & dash effects (zero per-frame allocation)
    private val jaggedOuterPath = Path()
    private val jaggedInnerPath = Path()
    private val thunderArcPath = Path()
    private val arcRect = RectF()
    private val radarDashEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    private val burstDashEffect = DashPathEffect(floatArrayOf(18f, 10f), 0f)
    private val turbineDashEffect = DashPathEffect(floatArrayOf(28f, 12f, 8f, 12f), 0f)

    // Precomputed warp streak angles for WAKE_BURST
    private val warpStreakAngles = DoubleArray(24) { i -> (i * 15.0 + (i % 3) * 3.5) * PI / 180.0 }
    private val warpStreakPhase = FloatArray(24) { i -> (i % 5) * 0.12f }

    // Cached shaders rebuilt only on size/persona/mode-color change
    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0
    private var cachedShaderModeIsError: Boolean = false
    private var sweepShader: SweepGradient? = null
    private var thinkingSweepShader: SweepGradient? = null
    private var haloGradient: RadialGradient? = null
    private var coreGradient: RadialGradient? = null

    // Precomputed 3D unit sphere particle lattice
    private val particles: Array<SpherePoint> = buildFibonacciSphere(count = 132)
    private val projectedBuffer = FloatArray(particles.size * 3)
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

            val baseSpeed = when (orbMode) {
                OrbMode.IDLE -> 0.42
                OrbMode.WAKE_BURST -> 2.85
                OrbMode.LISTENING -> 1.25
                OrbMode.THINKING -> if (cinematicDanceEnabled) 2.25 else 1.55
                OrbMode.SPEAKING -> 1.35
                OrbMode.LIVE -> 1.38
                OrbMode.ERROR -> 0.65
            }
            val styleSpeedFactor = when (persona.pulseStyle) {
                PersonaPulseStyle.CALM_SMOOTH -> 1.0
                PersonaPulseStyle.TECH_RADAR -> 1.22
                PersonaPulseStyle.FLUID_WAVE -> 0.92
                PersonaPulseStyle.AGGRESSIVE_JAGGED -> 1.48
                PersonaPulseStyle.COSMIC_STARDUST -> 1.08
                PersonaPulseStyle.EXTREME_THUNDER -> 1.62
            }
            yawRad += dt * baseSpeed * styleSpeedFactor
            pitchRad = 0.30 + sin(timeSec * 0.55) * 0.16

            // Voice-Only Amplitude: strictly follow real audio amplitude while LISTENING/SPEAKING.
            // Zero synthetic jitter/pulsing when IDLE, silent LIVE, THINKING, or ERROR.
            val desiredAmp = when (orbMode) {
                OrbMode.LISTENING,
                OrbMode.SPEAKING,
                -> targetAmplitude.coerceIn(0f, 1f)
                OrbMode.WAKE_BURST -> if (cinematicDanceEnabled) targetAmplitude.coerceAtLeast(0.35f) else 0f
                OrbMode.IDLE,
                OrbMode.LIVE,
                OrbMode.THINKING,
                OrbMode.ERROR,
                -> 0f
            }
            smoothedAmplitude += (desiredAmp - smoothedAmplitude) * (dt.toFloat() * 12f).coerceAtMost(1f)
            if (smoothedAmplitude < 0.004f && desiredAmp == 0f) {
                smoothedAmplitude = 0f
            }

            invalidate()
            postOnAnimation(this)
        }
    }

    fun setMode(mode: OrbMode) {
        if (orbMode != mode) {
            val wasError = orbMode == OrbMode.ERROR
            val nowError = mode == OrbMode.ERROR
            orbMode = mode
            if (mode == OrbMode.WAKE_BURST) {
                wakeBurstStartSec = timeSec
            }
            if (wasError != nowError) {
                rebuildCachedShaders(cachedWidth, cachedHeight)
            }
            invalidate()
        }
    }

    fun triggerWakeBurst() {
        wakeBurstStartSec = timeSec
        if (orbMode != OrbMode.WAKE_BURST) {
            setMode(OrbMode.WAKE_BURST)
        } else {
            invalidate()
        }
    }

    fun setPersona(newPersona: PersonaConfig) {
        if (persona != newPersona) {
            persona = newPersona
            rebuildCachedShaders(cachedWidth, cachedHeight)
            invalidate()
        }
    }

    fun setCinematicDanceEnabled(enabled: Boolean) {
        if (cinematicDanceEnabled != enabled) {
            cinematicDanceEnabled = enabled
            invalidate()
        }
    }

    fun setLowBatteryMode(lowBattery: Boolean) {
        if (lowBatteryMode != lowBattery) {
            lowBatteryMode = lowBattery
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
        rebuildCachedShaders(w, h)
    }

    private fun rebuildCachedShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val isError = orbMode == OrbMode.ERROR
        cachedShaderModeIsError = isError
        val primary = if (isError) COLOR_DANGER else persona.primaryColorHex
        val secondary = if (isError) COLOR_AMBER else persona.secondaryColorHex
        val accent = if (isError) COLOR_DANGER else persona.accentColorHex

        // Centered at (0,0) so we can translate(cx, cy) with zero per-frame allocations
        sweepShader = SweepGradient(
            0f,
            0f,
            intArrayOf(primary, secondary, accent, Color.TRANSPARENT, primary),
            floatArrayOf(0f, 0.26f, 0.52f, 0.80f, 1f),
        )
        thinkingSweepShader = SweepGradient(
            0f,
            0f,
            intArrayOf(
                Color.TRANSPARENT,
                withAlpha(primary, 35),
                withAlpha(secondary, 165),
                withAlpha(accent, 235),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.55f, 0.78f, 0.94f, 1f),
        )
        val halfMin = minOf(w, h) * 0.5f
        haloGradient = RadialGradient(
            0f,
            0f,
            halfMin.coerceAtLeast(1f),
            intArrayOf(
                withAlpha(primary, 130),
                withAlpha(secondary, 58),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        val coreBaseR = (minOf(w, h) * 0.19f).coerceAtLeast(1f)
        coreGradient = RadialGradient(
            -coreBaseR * 0.24f,
            -coreBaseR * 0.24f,
            coreBaseR * 1.25f,
            intArrayOf(
                withAlpha(Color.WHITE, 195),
                withAlpha(secondary, 210),
                withAlpha(primary, 118),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.34f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = cachedWidth.takeIf { it > 0 } ?: width
        val h = cachedHeight.takeIf { it > 0 } ?: height
        if (w <= 0 || h <= 0) return

        val currentIsError = orbMode == OrbMode.ERROR
        if (cachedShaderModeIsError != currentIsError || haloGradient == null) {
            rebuildCachedShaders(w, h)
        }

        val density = resources.displayMetrics.density
        val amp = smoothedAmplitude

        // Voice-Only Vibration: NEVER jitter while IDLE/silent — only vibrate on real audio amplitude
        // during LISTENING (mic input) or SPEAKING (active TTS playback beat).
        var jitterX = 0f
        var jitterY = 0f
        val isVoiceActive = (orbMode == OrbMode.LISTENING || orbMode == OrbMode.SPEAKING) && amp > 0.04f
        if (isVoiceActive && !lowBatteryMode) {
            when (persona.pulseStyle) {
                PersonaPulseStyle.AGGRESSIVE_JAGGED -> {
                    val vibStrength = (amp * 3.2f) * density
                    jitterX = (sin(timeSec * 43.0) * vibStrength).toFloat()
                    jitterY = (cos(timeSec * 51.0) * vibStrength).toFloat()
                }
                PersonaPulseStyle.EXTREME_THUNDER -> {
                    val surge = if (sin(timeSec * 14.0) > 0.65) 1.55f else 0.75f
                    val vibStrength = (amp * 2.3f) * surge * density
                    jitterX = (sin(timeSec * 39.0) * vibStrength).toFloat()
                    jitterY = (cos(timeSec * 47.0) * vibStrength).toFloat()
                }
                else -> {
                    val vibStrength = (amp * 1.1f) * density
                    jitterX = (sin(timeSec * 32.0) * vibStrength).toFloat()
                    jitterY = (cos(timeSec * 38.0) * vibStrength).toFloat()
                }
            }
        }

        val cx = w / 2f + jitterX
        val cy = h / 2f + jitterY
        val baseRadius = minOf(w, h) * 0.34f
        val effectiveMode = if (!cinematicDanceEnabled && orbMode == OrbMode.WAKE_BURST) {
            OrbMode.THINKING
        } else {
            orbMode
        }
        val dynamicRadius = baseRadius * (1f + amp * 0.14f)

        val primaryColor = accentColorForMode(effectiveMode)
        val secondaryColor = secondaryColorForMode(effectiveMode)
        val accentColor = if (effectiveMode == OrbMode.ERROR) COLOR_DANGER else persona.accentColorHex

        // 1. Ambient outer radial halo shader (zero per-frame allocation)
        val haloScale = 0.90f + amp * 0.10f
        val dimIdleFactor = if (cinematicDanceEnabled && effectiveMode == OrbMode.IDLE) 0.58f else 1f
        haloPaint.shader = haloGradient
        haloPaint.alpha = ((140 + amp * 110) * dimIdleFactor).toInt().coerceIn(45, 255)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(haloScale, haloScale)
        canvas.drawCircle(0f, 0f, minOf(w, h) * 0.5f, haloPaint)
        canvas.restore()

        // 2. Classic persona outer accents (or lighter set in low-battery mode)
        drawPersonaOuterAccents(
            canvas = canvas,
            cx = cx,
            cy = cy,
            baseRadius = baseRadius,
            amp = amp,
            primaryColor = primaryColor,
            secondaryColor = secondaryColor,
            accentColor = accentColor,
            density = density,
        )

        // 3. Rotating sweep orbital ring around sphere (classic layer)
        val sweepR = baseRadius * (1.28f + amp * 0.08f)
        shimmerRingPaint.shader = if (effectiveMode == OrbMode.ERROR) null else sweepShader
        shimmerRingPaint.color = if (effectiveMode == OrbMode.ERROR) withAlpha(COLOR_DANGER, 150) else Color.WHITE
        shimmerRingPaint.alpha = ((112 + amp * 95) * dimIdleFactor).toInt().coerceIn(40, 225)
        shimmerRingPaint.strokeWidth = (1.6f + amp * 1.1f) * density
        canvas.save()
        canvas.translate(cx, cy)
        val spinSpeed = when (persona.pulseStyle) {
            PersonaPulseStyle.TECH_RADAR -> 56.0
            PersonaPulseStyle.AGGRESSIVE_JAGGED -> 64.0
            PersonaPulseStyle.EXTREME_THUNDER -> 72.0
            else -> 36.0
        }
        canvas.rotate((timeSec * spinSpeed * if (effectiveMode == OrbMode.THINKING) 2.1 else 1.0).toFloat())
        canvas.drawCircle(0f, 0f, sweepR, shimmerRingPaint)
        canvas.restore()

        // 4. Secondary counter-tilted thin orbital ring
        outerRingPaint.color = withAlpha(
            accentColor,
            ((72 + amp * 82) * dimIdleFactor).toInt().coerceIn(32, 185),
        )
        outerRingPaint.strokeWidth = 1.1f * density
        canvas.save()
        canvas.rotate(-(timeSec * 24.0).toFloat(), cx, cy)
        canvas.scale(1.0f, 0.42f + amp * 0.14f, cx, cy)
        canvas.drawCircle(cx, cy, baseRadius * 1.38f, outerRingPaint)
        canvas.restore()

        // 5. Inner translucent 3D glowing core sphere (zero per-frame allocation)
        val coreR = dynamicRadius * (0.48f + amp * 0.12f)
        val coreBaseRef = (minOf(w, h) * 0.19f).coerceAtLeast(1f)
        val coreScale = (coreR / coreBaseRef).coerceAtLeast(0.2f)
        corePaint.shader = coreGradient
        corePaint.alpha = if (cinematicDanceEnabled && effectiveMode == OrbMode.IDLE) {
            (135 + amp * 65).toInt().coerceIn(90, 200)
        } else {
            (185 + amp * 70).toInt().coerceIn(120, 255)
        }
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(coreScale, coreScale)
        canvas.drawCircle(0f, 0f, coreBaseRef, corePaint)
        canvas.restore()

        // 6. Rotating 3D latitude & longitude rings
        val cosY = cos(yawRad)
        val sinY = sin(yawRad)
        val cosP = cos(pitchRad)
        val sinP = sin(pitchRad)

        val showSignatureArt = persona.id in SIGNATURE_PERSONA_IDS
        if ((!lowBatteryMode && !showSignatureArt) || (persona.id == "daksh" || persona.id == "jarvis" || persona.id == "nova")) {
            if (!lowBatteryMode || !cinematicDanceEnabled || effectiveMode == OrbMode.IDLE) {
                drawLatitudeRings(canvas, cx, cy, dynamicRadius, amp, cosY, sinY, cosP, sinP, primaryColor, density)
                drawLongitudeRings(canvas, cx, cy, dynamicRadius, amp, cosY, sinY, cosP, sinP, secondaryColor, density)
            }
        }

        // 7. Depth-sorted 3D glowing particle lattice (toned down for sharp icon-like mini bubble personas)
        val focal = baseRadius * 3.6f
        val fluidStyle = persona.pulseStyle == PersonaPulseStyle.FLUID_WAVE
        val particleStep = when {
            lowBatteryMode && showSignatureArt -> 6
            lowBatteryMode -> 2
            showSignatureArt -> 2
            else -> 1
        }
        var activeCount = 0
        var i = 0
        while (i < particles.size) {
            val pt = particles[i]
            val ripple = if (fluidStyle) {
                1.0 + (0.06 + amp * 0.20) * sin(timeSec * 5.2 + pt.y * 4.0 + pt.phase)
            } else {
                1.0 + amp * 0.18 * sin(timeSec * 8.5 + pt.phase)
            }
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

            val offset = activeCount * 3
            projectedBuffer[offset] = sx
            projectedBuffer[offset + 1] = sy
            projectedBuffer[offset + 2] = z2.toFloat()
            sortedIndices[activeCount] = activeCount
            activeCount += 1
            i += particleStep
        }

        for (pIdx in 1 until activeCount) {
            val key = sortedIndices[pIdx]
            val keyZ = projectedBuffer[key * 3 + 2]
            var j = pIdx - 1
            while (j >= 0 && projectedBuffer[sortedIndices[j] * 3 + 2] > keyZ) {
                sortedIndices[j + 1] = sortedIndices[j]
                j -= 1
            }
            sortedIndices[j + 1] = key
        }

        val particleAlphaScale = when {
            showSignatureArt && lowBatteryMode -> 0.42f
            showSignatureArt -> 0.56f
            cinematicDanceEnabled && effectiveMode == OrbMode.IDLE -> 0.72f
            else -> 1f
        }
        for (k in 0 until activeCount) {
            val idx = sortedIndices[k]
            val offset = idx * 3
            val sx = projectedBuffer[offset]
            val sy = projectedBuffer[offset + 1]
            val zNorm = ((projectedBuffer[offset + 2] + 1f) * 0.5f).coerceIn(0f, 1f)

            val alpha = ((42 + zNorm * 195 + amp * 30) * particleAlphaScale).toInt().coerceIn(22, 255)
            val radiusPx = (1.15f + zNorm * 2.4f + amp * 1.15f) * density
            val blendColor = when {
                idx % 3 == 0 -> primaryColor
                idx % 3 == 1 -> secondaryColor
                else -> accentColor
            }

            particlePaint.color = withAlpha(blendColor, alpha)
            canvas.drawCircle(sx, sy, radiusPx, particlePaint)
        }

        // 8. Persona Signature Art (Ultron plasma, Rudra Trishul/Mandala, Venom tendrils, Maya heart, Friday HUD)
        drawPersonaSignatureArt(
            canvas = canvas,
            cx = cx,
            cy = cy,
            baseRadius = baseRadius,
            coreR = coreR,
            amp = amp,
            mode = effectiveMode,
            primaryColor = primaryColor,
            secondaryColor = secondaryColor,
            accentColor = accentColor,
            density = density,
        )

        // 9. Cinematic HUD Orb Dance layer (only when cinematic_orb_dance is ON)
        if (cinematicDanceEnabled) {
            drawCinematicHudLayer(
                canvas = canvas,
                mode = effectiveMode,
                cx = cx,
                cy = cy,
                baseRadius = baseRadius,
                coreR = coreR,
                amp = amp,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                density = density,
            )
        }
    }

    private fun drawCinematicHudLayer(
        canvas: Canvas,
        mode: OrbMode,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        when (mode) {
            OrbMode.IDLE -> {
                drawIdleEclipseAndBrackets(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    baseRadius = baseRadius,
                    amp = amp,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    density = density,
                )
            }

            OrbMode.WAKE_BURST -> {
                drawWakeBurstHud(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    baseRadius = baseRadius,
                    coreR = coreR,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    accentColor = accentColor,
                    density = density,
                )
            }

            OrbMode.THINKING -> {
                drawThinkingTurbineShowtime(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    baseRadius = baseRadius,
                    amp = amp,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    accentColor = accentColor,
                    density = density,
                )
            }

            OrbMode.LISTENING -> {
                drawListeningArcReactor(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    baseRadius = baseRadius,
                    amp = amp,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    accentColor = accentColor,
                    density = density,
                )
            }

            OrbMode.SPEAKING -> {
                drawSpeakingEqualizerWingsAndLabel(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    baseRadius = baseRadius,
                    coreR = coreR,
                    amp = amp,
                    primaryColor = primaryColor,
                    secondaryColor = secondaryColor,
                    accentColor = accentColor,
                    density = density,
                )
            }

            OrbMode.LIVE -> {
                drawCornerHudBrackets(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    extent = baseRadius * (1.36f + amp * 0.08f),
                    bracketLen = baseRadius * 0.24f,
                    color = primaryColor,
                    alpha = (125 + amp * 75).toInt().coerceIn(70, 210),
                    strokeWidth = 1.6f * density,
                )
                drawArcSegments(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    radius = baseRadius * (1.32f + amp * 0.06f),
                    startDeg = (timeSec * 65.0).toFloat(),
                    sweepDeg = 70f,
                    count = 3,
                    color = secondaryColor,
                    alpha = 155,
                    strokeWidth = 1.8f * density,
                )
            }

            OrbMode.ERROR -> {
                drawCornerHudBrackets(
                    canvas = canvas,
                    cx = cx,
                    cy = cy,
                    extent = baseRadius * 1.38f,
                    bracketLen = baseRadius * 0.25f,
                    color = COLOR_DANGER,
                    alpha = (145 + 90 * sin(timeSec * 10.0)).toInt().coerceIn(90, 240),
                    strokeWidth = 1.9f * density,
                )
            }
        }
    }

    private fun drawIdleEclipseAndBrackets(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        density: Float,
    ) {
        // 4 subtle corner HUD brackets "[ ]"
        val breathe = (0.5f + 0.5f * sin(timeSec * 1.7)).toFloat()
        drawCornerHudBrackets(
            canvas = canvas,
            cx = cx,
            cy = cy,
            extent = baseRadius * (1.34f + breathe * 0.04f),
            bracketLen = baseRadius * 0.22f,
            color = primaryColor,
            alpha = (75 + breathe * 65).toInt().coerceIn(60, 155),
            strokeWidth = 1.4f * density,
        )

        // Slow rotating eclipse ring (crescent highlight + faint opposing arc)
        val eclipseR = baseRadius * (1.16f + amp * 0.04f)
        val eclipseStart = (timeSec * 22.0).toFloat()
        hudArcPaint.pathEffect = null
        hudArcPaint.strokeWidth = 2.0f * density
        hudArcPaint.color = withAlpha(secondaryColor, 140)
        arcRect.set(cx - eclipseR, cy - eclipseR, cx + eclipseR, cy + eclipseR)
        canvas.drawArc(arcRect, eclipseStart, 138f, false, hudArcPaint)

        hudArcPaint.strokeWidth = 1.1f * density
        hudArcPaint.color = withAlpha(primaryColor, 55)
        canvas.drawArc(arcRect, eclipseStart + 185f, 95f, false, hudArcPaint)
    }

    private fun drawWakeBurstHud(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        // Normalized 1.0s burst progress (loops gently if held past 1s)
        val elapsed = (timeSec - wakeBurstStartSec).coerceAtLeast(0.0)
        val rawCycle = (elapsed % 1.0).toFloat()
        val burstProgress = if (elapsed <= 1.0) elapsed.toFloat() else rawCycle
        val fadeAlpha = (1f - burstProgress * 0.55f).coerceIn(0.25f, 1f)

        // Radial warp-speed light streaks shooting outward
        val streakCount = if (lowBatteryMode) 14 else warpStreakAngles.size
        val step = if (lowBatteryMode) 2 else 1
        var idx = 0
        while (idx < warpStreakAngles.size && idx / step < streakCount) {
            val angle = warpStreakAngles[idx]
            val localP = ((burstProgress + warpStreakPhase[idx]) % 1.0f)
            val innerR = coreR * 0.85f + baseRadius * (0.72f * localP)
            val len = baseRadius * (0.28f + 0.44f * (1f - localP * 0.45f))
            val outerR = (innerR + len).coerceAtMost(baseRadius * 1.56f)
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            val color = when {
                idx % 3 == 0 -> Color.WHITE
                idx % 3 == 1 -> secondaryColor
                else -> primaryColor
            }
            streakPaint.strokeWidth = (1.3f + (1f - localP) * 1.7f) * density
            streakPaint.color = withAlpha(color, (235 * (1f - localP * 0.65f) * fadeAlpha).toInt().coerceIn(30, 255))
            canvas.drawLine(
                cx + cosA * innerR,
                cy + sinA * innerR,
                cx + cosA * outerR,
                cy + sinA * outerR,
                streakPaint,
            )
            idx += step
        }

        // Expanding dashed/segmented HUD arcs
        val ring1R = baseRadius * (0.68f + burstProgress * 0.84f)
        hudArcPaint.pathEffect = burstDashEffect
        hudArcPaint.strokeWidth = (2.2f * (1.15f - burstProgress * 0.5f)) * density
        hudArcPaint.color = withAlpha(secondaryColor, (230 * (1f - burstProgress * 0.6f)).toInt().coerceIn(40, 245))
        canvas.save()
        canvas.rotate((timeSec * 120.0).toFloat(), cx, cy)
        canvas.drawCircle(cx, cy, ring1R, hudArcPaint)
        canvas.restore()

        val ring2R = baseRadius * (0.52f + ((burstProgress + 0.35f) % 1.0f) * 0.92f)
        hudArcPaint.pathEffect = null
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = ring2R,
            startDeg = -(timeSec * 145.0).toFloat(),
            sweepDeg = 52f,
            count = 4,
            color = accentColor,
            alpha = (215 * fadeAlpha).toInt().coerceIn(45, 235),
            strokeWidth = 2.0f * density,
        )
    }

    private fun drawThinkingTurbineShowtime(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        // 1. Brief rotating HUD sweep cone
        shimmerRingPaint.shader = thinkingSweepShader
        shimmerRingPaint.color = Color.WHITE
        shimmerRingPaint.alpha = 180
        shimmerRingPaint.strokeWidth = (3.2f + amp * 1.4f) * density
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate((timeSec * 165.0).toFloat())
        canvas.drawCircle(0f, 0f, baseRadius * 1.42f, shimmerRingPaint)
        canvas.restore()
        shimmerRingPaint.shader = null

        // 2. Dynamic spinning 3D tilted perspective ellipse coils + orbiting energy sparks
        val coilCount = if (lowBatteryMode) 2 else 3
        val coilAngles = floatArrayOf(28f, -34f, 84f)
        val coilSpeeds = doubleArrayOf(96.0, -118.0, 142.0)
        val coilSquash = floatArrayOf(0.40f, 0.36f, 0.44f)
        val coilRadii = floatArrayOf(1.38f, 1.32f, 1.26f)
        val coilColors = intArrayOf(primaryColor, secondaryColor, accentColor)

        for (c in 0 until coilCount) {
            val tiltDeg = coilAngles[c] + (timeSec * coilSpeeds[c] * 0.28).toFloat()
            val rx = baseRadius * (coilRadii[c] + amp * 0.06f)
            val squash = coilSquash[c] + (0.06f * sin(timeSec * 3.5 + c)).toFloat()
            val ry = rx * squash
            val coilColor = coilColors[c]

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(tiltDeg)

            // Outer turbine ellipse coil
            hudArcPaint.pathEffect = if (c == 1) turbineDashEffect else null
            hudArcPaint.strokeWidth = (1.7f + amp * 0.6f) * density
            hudArcPaint.color = withAlpha(coilColor, (155 + amp * 65).toInt().coerceAtMost(235))
            arcRect.set(-rx, -ry, rx, ry)
            canvas.drawOval(arcRect, hudArcPaint)

            // Inner glowing turbine counter-arc on the same tilted plane
            hudArcPaint.pathEffect = null
            hudArcPaint.strokeWidth = 2.1f * density
            hudArcPaint.color = withAlpha(Color.WHITE, 145)
            val arcSpin = (timeSec * coilSpeeds[c] * 1.4).toFloat()
            canvas.drawArc(arcRect, arcSpin, 64f, false, hudArcPaint)
            canvas.drawArc(arcRect, arcSpin + 180f, 64f, false, hudArcPaint)

            // Orbiting energy sparks along this 3D tilted ellipse
            val sparksPerCoil = if (lowBatteryMode) 2 else 3
            for (s in 0 until sparksPerCoil) {
                val sparkTheta = timeSec * (2.6 + c * 0.65) * (if (c % 2 == 0) 1.0 else -1.0) +
                    s * (2.0 * PI / sparksPerCoil)
                val sx = (cos(sparkTheta) * rx).toFloat()
                val sy = (sin(sparkTheta) * ry).toFloat()

                if (!lowBatteryMode) {
                    val tailTheta = sparkTheta - (if (c % 2 == 0) 0.22 else -0.22)
                    val tx = (cos(tailTheta) * rx).toFloat()
                    val ty = (sin(tailTheta) * ry).toFloat()
                    stardustPaint.color = withAlpha(coilColor, 145)
                    canvas.drawCircle(tx, ty, 2.2f * density, stardustPaint)
                }

                stardustPaint.color = withAlpha(coilColor, 225)
                canvas.drawCircle(sx, sy, (3.4f + amp * 1.1f) * density, stardustPaint)
                stardustPaint.color = Color.WHITE
                canvas.drawCircle(sx, sy, 1.6f * density, stardustPaint)
            }

            canvas.restore()
        }
        hudArcPaint.pathEffect = null

        // 3. Inner turbine blades rotating rapidly
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = baseRadius * 0.84f,
            startDeg = -(timeSec * 195.0).toFloat(),
            sweepDeg = 28f,
            count = 6,
            color = accentColor,
            alpha = 195,
            strokeWidth = 2.0f * density,
        )
    }

    private fun drawListeningArcReactor(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        // Inward pulse compression with live mic amplitude
        val inwardScale = 1f - amp * 0.14f
        val outerReactorR = baseRadius * 1.40f * inwardScale
        val innerReactorR = baseRadius * 1.14f * (1f - amp * 0.08f)

        // Outer CW counter-rotating arc-reactor ring
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = outerReactorR,
            startDeg = (timeSec * 82.0).toFloat(),
            sweepDeg = 64f,
            count = 4,
            color = secondaryColor,
            alpha = (175 + amp * 75).toInt().coerceIn(130, 250),
            strokeWidth = (2.3f + amp * 1.1f) * density,
        )

        // Inner CCW arc-reactor ring
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = innerReactorR,
            startDeg = -(timeSec * 112.0).toFloat(),
            sweepDeg = 38f,
            count = 6,
            color = primaryColor,
            alpha = (165 + amp * 80).toInt().coerceIn(120, 245),
            strokeWidth = (1.8f + amp * 0.8f) * density,
        )

        // Inward energy tick lines pulsing with mic amplitude
        if (!lowBatteryMode) {
            hudBracketPaint.strokeWidth = 1.4f * density
            hudBracketPaint.color = withAlpha(accentColor, (130 + amp * 105).toInt().coerceAtMost(235))
            for (t in 0 until 8) {
                val angle = (t * 45.0 - timeSec * 36.0) * PI / 180.0
                val rOut = outerReactorR + 4f * density
                val rIn = outerReactorR - (5f + amp * 10f) * density
                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()
                canvas.drawLine(cx + cosA * rIn, cy + sinA * rIn, cx + cosA * rOut, cy + sinA * rOut, hudBracketPaint)
            }
        }
    }

    private fun drawSpeakingEqualizerWingsAndLabel(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        // Symmetrical left/right sci-fi equalizer wing arcs fanning outward with speech beat
        val wingCount = if (lowBatteryMode) 3 else 5
        for (wIdx in 0 until wingCount) {
            val beat = (0.5f + 0.5f * sin(timeSec * 13.5 - wIdx * 0.9)).toFloat()
            val dynamicLift = amp * (0.45f + 0.55f * beat)
            val r = baseRadius * (1.10f + wIdx * 0.115f + dynamicLift * 0.14f)
            val span = (56f - wIdx * 7.5f + amp * 14f).coerceIn(18f, 74f)
            val wingColor = when (wIdx % 3) {
                0 -> secondaryColor
                1 -> primaryColor
                else -> accentColor
            }
            val alpha = ((215 - wIdx * 24) * (0.55f + 0.45f * dynamicLift)).toInt().coerceIn(70, 245)
            eqWingPaint.strokeWidth = (2.8f - wIdx * 0.35f + amp * 1.1f).coerceAtLeast(1.1f) * density
            eqWingPaint.color = withAlpha(wingColor, alpha)
            arcRect.set(cx - r, cy - r, cx + r, cy + r)

            // Right wing (centered at 0 deg)
            canvas.drawArc(arcRect, -span * 0.5f, span, false, eqWingPaint)
            // Left wing (centered at 180 deg)
            canvas.drawArc(arcRect, 180f - span * 0.5f, span, false, eqWingPaint)
        }

        // Subtle active persona label inside the core ("DAKSH", "JARVIS", "MAYA", "ULTRON", "NOVA", "RUDRA")
        val label = persona.codeName
        if (label.isNotBlank() && coreR >= 16f) {
            val textSizePx = (coreR * 0.40f).coerceIn(9f * density, 18f * density)
            coreLabelPaint.textSize = textSizePx
            val textWidth = coreLabelPaint.measureText(label)
            val maxCoreWidth = coreR * 1.62f
            if (textWidth > maxCoreWidth && textWidth > 0f) {
                coreLabelPaint.textSize = textSizePx * (maxCoreWidth / textWidth)
            }
            val fm = coreLabelPaint.fontMetrics
            val textY = cy - (fm.ascent + fm.descent) * 0.5f

            // Subtle glow backdrop for readability over 3D sphere lattice
            coreLabelPaint.setShadowLayer(6f * density, 0f, 0f, withAlpha(primaryColor, 210))
            coreLabelPaint.color = withAlpha(Color.WHITE, (205 + amp * 40).toInt().coerceIn(185, 248))
            canvas.drawText(label, cx, textY, coreLabelPaint)
            coreLabelPaint.clearShadowLayer()
        }
    }

    private fun drawCornerHudBrackets(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        extent: Float,
        bracketLen: Float,
        color: Int,
        alpha: Int,
        strokeWidth: Float,
    ) {
        hudBracketPaint.strokeWidth = strokeWidth
        hudBracketPaint.color = withAlpha(color, alpha)

        val left = cx - extent
        val right = cx + extent
        val top = cy - extent
        val bottom = cy + extent

        // Top-Left
        canvas.drawLine(left, top, left + bracketLen, top, hudBracketPaint)
        canvas.drawLine(left, top, left, top + bracketLen, hudBracketPaint)
        // Top-Right
        canvas.drawLine(right, top, right - bracketLen, top, hudBracketPaint)
        canvas.drawLine(right, top, right, top + bracketLen, hudBracketPaint)
        // Bottom-Left
        canvas.drawLine(left, bottom, left + bracketLen, bottom, hudBracketPaint)
        canvas.drawLine(left, bottom, left, bottom - bracketLen, hudBracketPaint)
        // Bottom-Right
        canvas.drawLine(right, bottom, right - bracketLen, bottom, hudBracketPaint)
        canvas.drawLine(right, bottom, right, bottom - bracketLen, hudBracketPaint)
    }

    private fun drawArcSegments(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        startDeg: Float,
        sweepDeg: Float,
        count: Int,
        color: Int,
        alpha: Int,
        strokeWidth: Float,
    ) {
        hudArcPaint.pathEffect = null
        hudArcPaint.strokeWidth = strokeWidth
        hudArcPaint.color = withAlpha(color, alpha)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val stepDeg = 360f / count.coerceAtLeast(1)
        for (i in 0 until count) {
            canvas.drawArc(arcRect, startDeg + i * stepDeg, sweepDeg, false, hudArcPaint)
        }
    }

    private fun drawPersonaOuterAccents(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        when (persona.pulseStyle) {
            PersonaPulseStyle.CALM_SMOOTH -> Unit

            PersonaPulseStyle.TECH_RADAR -> {
                specialEffectPaint.pathEffect = radarDashEffect
                specialEffectPaint.strokeWidth = 1.5f * density
                specialEffectPaint.color = withAlpha(primaryColor, (120 + amp * 90).toInt().coerceAtMost(230))
                canvas.save()
                canvas.rotate((timeSec * 48.0).toFloat(), cx, cy)
                canvas.drawCircle(cx, cy, baseRadius * 1.44f, specialEffectPaint)
                canvas.restore()

                specialEffectPaint.pathEffect = null
                specialEffectPaint.strokeWidth = 1.1f * density
                specialEffectPaint.color = withAlpha(secondaryColor, (90 + amp * 70).toInt().coerceAtMost(195))
                val tickCount = if (lowBatteryMode) 4 else 8
                val angleStep = 360.0 / tickCount
                for (i in 0 until tickCount) {
                    val angle = (i * angleStep + timeSec * 18.0) * PI / 180.0
                    val r1 = baseRadius * 1.35f
                    val r2 = baseRadius * (1.49f + amp * 0.08f)
                    canvas.drawLine(
                        cx + (cos(angle) * r1).toFloat(),
                        cy + (sin(angle) * r1).toFloat(),
                        cx + (cos(angle) * r2).toFloat(),
                        cy + (sin(angle) * r2).toFloat(),
                        specialEffectPaint,
                    )
                }
            }

            PersonaPulseStyle.FLUID_WAVE -> {
                specialEffectPaint.pathEffect = null
                specialEffectPaint.strokeWidth = (1.6f + amp * 0.9f) * density
                jaggedOuterPath.reset()
                val steps = if (lowBatteryMode) 28 else 48
                val baseWaveR = baseRadius * (1.35f + amp * 0.09f)
                val waveHeight = (amp * 7.5f) * density
                for (i in 0..steps) {
                    val a = (i.toDouble() / steps) * 2.0 * PI
                    val waveOffset = if (amp > 0.01f) sin(a * 4.0 - timeSec * 4.8) * waveHeight else 0.0
                    val r = baseWaveR + waveOffset.toFloat()
                    val px = cx + (cos(a) * r).toFloat()
                    val py = cy + (sin(a) * r).toFloat()
                    if (i == 0) jaggedOuterPath.moveTo(px, py) else jaggedOuterPath.lineTo(px, py)
                }
                jaggedOuterPath.close()
                specialEffectPaint.color = withAlpha(secondaryColor, (105 + amp * 95).toInt().coerceAtMost(220))
                canvas.drawPath(jaggedOuterPath, specialEffectPaint)
            }

            PersonaPulseStyle.AGGRESSIVE_JAGGED -> {
                specialEffectPaint.pathEffect = null
                val teeth = if (lowBatteryMode) 16 else 24
                val outerR = baseRadius * (1.44f + amp * 0.14f)
                val spikeAmp = (2.8f + amp * 9.0f) * density

                jaggedOuterPath.reset()
                for (i in 0 until teeth) {
                    val a = (i.toDouble() / teeth) * 2.0 * PI + (if (amp > 0.01f) timeSec * 1.4 else 0.0)
                    val spike = if (i % 2 == 0) spikeAmp else -spikeAmp * 0.55f
                    val r = outerR + spike
                    val px = cx + (cos(a) * r).toFloat()
                    val py = cy + (sin(a) * r).toFloat()
                    if (i == 0) jaggedOuterPath.moveTo(px, py) else jaggedOuterPath.lineTo(px, py)
                }
                jaggedOuterPath.close()
                specialEffectPaint.strokeWidth = (1.4f + amp * 1.1f) * density
                specialEffectPaint.color = withAlpha(primaryColor, (115 + amp * 125).toInt().coerceAtMost(245))
                canvas.drawPath(jaggedOuterPath, specialEffectPaint)

                if (!lowBatteryMode) {
                    jaggedInnerPath.reset()
                    val innerR = baseRadius * (1.26f + amp * 0.08f)
                    val innerSpike = (1.8f + amp * 6.0f) * density
                    for (i in 0 until 18) {
                        val a = (i.toDouble() / 18) * 2.0 * PI - (if (amp > 0.01f) timeSec * 2.1 else 0.0)
                        val spike = if (i % 2 == 0) innerSpike else -innerSpike * 0.6f
                        val r = innerR + spike
                        val px = cx + (cos(a) * r).toFloat()
                        val py = cy + (sin(a) * r).toFloat()
                        if (i == 0) jaggedInnerPath.moveTo(px, py) else jaggedInnerPath.lineTo(px, py)
                    }
                    jaggedInnerPath.close()
                    specialEffectPaint.strokeWidth = 1.1f * density
                    specialEffectPaint.color = withAlpha(accentColor, (90 + amp * 115).toInt().coerceAtMost(230))
                    canvas.drawPath(jaggedInnerPath, specialEffectPaint)
                }
            }

            PersonaPulseStyle.COSMIC_STARDUST -> {
                val starCount = if (lowBatteryMode) 8 else 16
                for (i in 0 until starCount) {
                    val orbitSpeed = 0.25 + (i % 3) * 0.15
                    val angle = timeSec * orbitSpeed + i * (2.0 * PI / starCount)
                    val orbitRx = baseRadius * (1.30f + (i % 4) * 0.08f + amp * 0.08f)
                    val orbitRy = orbitRx * (0.42f + (i % 2) * 0.25f)
                    val tilt = (i * 27.0) * PI / 180.0

                    val lx = cos(angle) * orbitRx
                    val ly = sin(angle) * orbitRy
                    val rx = lx * cos(tilt) - ly * sin(tilt)
                    val ry = lx * sin(tilt) + ly * cos(tilt)

                    val twinkle = if (amp > 0.01f) {
                        (0.55 + 0.45 * sin(timeSec * 5.0 + i * 1.3)).toFloat()
                    } else {
                        0.8f
                    }
                    val dotColor = if (i % 2 == 0) secondaryColor else primaryColor
                    stardustPaint.color = withAlpha(dotColor, ((115 + amp * 120) * twinkle).toInt().coerceIn(50, 255))
                    canvas.drawCircle(
                        cx + rx.toFloat(),
                        cy + ry.toFloat(),
                        (1.4f + (i % 3) * 0.55f + amp * 0.7f) * density,
                        stardustPaint,
                    )
                }
            }

            PersonaPulseStyle.EXTREME_THUNDER -> {
                specialEffectPaint.pathEffect = null
                specialEffectPaint.strokeWidth = (1.5f + amp * 1.4f) * density
                val bolts = if (lowBatteryMode) 2 else 3
                val jagStrength = (amp * 10.0f) * density
                for (b in 0 until bolts) {
                    thunderArcPath.reset()
                    val startAngle = (if (amp > 0.01f) timeSec * 2.8 else timeSec * 0.35) + b * (2.0 * PI / bolts)
                    val arcSpan = 0.85 + amp * 0.45
                    val segs = 7
                    for (s in 0..segs) {
                        val frac = s.toDouble() / segs
                        val a = startAngle + frac * arcSpan
                        val jag = if (s == 0 || s == segs || amp <= 0.01f) {
                            0f
                        } else {
                            (sin(timeSec * 36.0 + s * 2.9 + b * 4.1) * jagStrength).toFloat()
                        }
                        val r = baseRadius * (1.36f + amp * 0.1f) + jag
                        val px = cx + (cos(a) * r).toFloat()
                        val py = cy + (sin(a) * r).toFloat()
                        if (s == 0) thunderArcPath.moveTo(px, py) else thunderArcPath.lineTo(px, py)
                    }
                    specialEffectPaint.color = withAlpha(
                        if (b % 2 == 0) accentColor else secondaryColor,
                        (105 + amp * 135).toInt().coerceAtMost(250),
                    )
                    canvas.drawPath(thunderArcPath, specialEffectPaint)
                }
            }
        }
    }

    private fun drawPersonaSignatureArt(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        amp: Float,
        mode: OrbMode,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        val activeBoost = when (mode) {
            OrbMode.SPEAKING -> 1f
            OrbMode.LISTENING -> 0.72f
            OrbMode.THINKING -> 0.85f
            OrbMode.WAKE_BURST -> 1f
            else -> 0.3f
        }
        val reactAmp = (amp * 0.9f + activeBoost * 0.25f).coerceIn(0f, 1.35f)
        when (persona.id) {
            "ultron" -> drawMiniUltronPlasma(canvas, cx, cy, baseRadius, coreR, reactAmp, density)
            "rudra" -> drawMiniRudraTrishul(canvas, cx, cy, baseRadius, reactAmp, density)
            "venom" -> drawMiniVenomSymbiote(canvas, cx, cy, baseRadius, coreR, reactAmp, density)
            "maya" -> drawMiniMayaHeart(canvas, cx, cy, baseRadius, reactAmp, density)
            "friday" -> drawMiniFridayArcHud(canvas, cx, cy, baseRadius, coreR, reactAmp, density)
            "jarvis", "daksh", "nova" -> drawMiniHologramRings(canvas, cx, cy, baseRadius, reactAmp, primaryColor, secondaryColor, accentColor, density)
        }
    }

    private fun drawMiniUltronPlasma(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        amp: Float,
        density: Float,
    ) {
        // Dark metallic crimson core
        stardustPaint.color = withAlpha(COLOR_ULTRON_CORE, 215)
        canvas.drawCircle(cx, cy, coreR * 0.82f, stardustPaint)

        // Heartbeat crimson pulse ring
        val pulse = 0.5f + 0.5f * kotlin.math.abs(sin(timeSec * 3.8)).toFloat()
        val pulseR = baseRadius * (0.98f + pulse * 0.14f + amp * 0.18f)
        specialEffectPaint.pathEffect = null
        specialEffectPaint.style = Paint.Style.STROKE
        specialEffectPaint.strokeWidth = (1.8f + amp * 1.1f) * density
        specialEffectPaint.color = withAlpha(COLOR_ULTRON_RED, (145 + pulse * 95).toInt().coerceIn(80, 255))
        canvas.drawCircle(cx, cy, pulseR, specialEffectPaint)

        // Sharp counter-rotating targeting crosshairs
        val rCross = baseRadius * (1.20f + amp * 0.08f)
        val rot1 = (timeSec * 46.0).toFloat()
        specialEffectPaint.strokeWidth = 1.6f * density
        specialEffectPaint.color = withAlpha(COLOR_ULTRON_BRIGHT, 215)
        canvas.save()
        canvas.rotate(rot1, cx, cy)
        for (i in 0 until 4) {
            val a = i * (PI / 2.0)
            val cosA = cos(a).toFloat()
            val sinA = sin(a).toFloat()
            canvas.drawLine(
                cx + cosA * (rCross * 0.68f),
                cy + sinA * (rCross * 0.68f),
                cx + cosA * (rCross * 1.04f),
                cy + sinA * (rCross * 1.04f),
                specialEffectPaint,
            )
        }
        canvas.restore()

        // Counter-rotating sharp outer arcs
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = baseRadius * 1.28f,
            startDeg = -(timeSec * 68.0).toFloat(),
            sweepDeg = 46f,
            count = 3,
            color = COLOR_ULTRON_RED,
            alpha = 210,
            strokeWidth = 1.8f * density,
        )

        // Jagged electric plasma arcs
        val boltCount = if (lowBatteryMode) 3 else 5
        specialEffectPaint.strokeWidth = (1.25f + amp * 0.8f) * density
        for (b in 0 until boltCount) {
            thunderArcPath.reset()
            val baseA = timeSec * 1.9 + b * (2.0 * PI / boltCount)
            val segs = 6
            for (s in 0..segs) {
                val frac = s.toFloat() / segs
                val r = baseRadius * (0.38f + frac * (0.86f + amp * 0.14f))
                val jitter = if (s == 0 || s == segs) 0.0 else sin(timeSec * 42.0 + s * 3.7 + b * 2.9) * (0.22 + amp * 0.18)
                val a = baseA + jitter
                val px = cx + (cos(a) * r).toFloat()
                val py = cy + (sin(a) * r).toFloat()
                if (s == 0) thunderArcPath.moveTo(px, py) else thunderArcPath.lineTo(px, py)
            }
            specialEffectPaint.color = withAlpha(
                if (b % 2 == 0) COLOR_ULTRON_BRIGHT else COLOR_ULTRON_HOT,
                (170 + amp * 80).toInt().coerceIn(90, 255),
            )
            canvas.drawPath(thunderArcPath, specialEffectPaint)
        }

        // Red ember sparks
        val sparkCount = if (lowBatteryMode) 5 else 10
        for (s in 0 until sparkCount) {
            val phase = ((timeSec * 0.8 + s * 0.19) % 1.0).toFloat()
            val ang = s * 1.31 + timeSec * 0.9
            val r = baseRadius * (0.55f + phase * 0.88f)
            stardustPaint.color = withAlpha(COLOR_ULTRON_HOT, ((1f - phase) * 240).toInt().coerceIn(0, 240))
            canvas.drawCircle(cx + (cos(ang) * r).toFloat(), cy + (sin(ang) * r).toFloat(), (1.1f + (1f - phase) * 1.1f) * density, stardustPaint)
        }

        // Glowing hot crimson eye dot in center
        stardustPaint.color = withAlpha(COLOR_ULTRON_HOT, 245)
        canvas.drawCircle(cx, cy, (3.2f + amp * 2.2f) * density, stardustPaint)
    }

    private fun drawMiniRudraTrishul(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        density: Float,
    ) {
        // Expanding sacred fire energy wave
        val waveP = ((timeSec * 0.62) % 1.0).toFloat()
        specialEffectPaint.pathEffect = null
        specialEffectPaint.style = Paint.Style.STROKE
        specialEffectPaint.strokeWidth = 1.6f * density
        specialEffectPaint.color = withAlpha(COLOR_RUDRA_SAFFRON, ((1f - waveP) * 195).toInt().coerceIn(0, 210))
        canvas.drawCircle(cx, cy, baseRadius * (0.65f + waveP * 0.78f), specialEffectPaint)

        // Rotating sacred dual-triangle mandala
        val mandR = baseRadius * (1.06f + amp * 0.08f)
        canvas.save()
        canvas.rotate((timeSec * 22.0).toFloat(), cx, cy)
        jaggedOuterPath.reset()
        for (i in 0 until 3) {
            val a = -PI / 2.0 + i * (2.0 * PI / 3.0)
            val px = cx + (cos(a) * mandR).toFloat()
            val py = cy + (sin(a) * mandR).toFloat()
            if (i == 0) jaggedOuterPath.moveTo(px, py) else jaggedOuterPath.lineTo(px, py)
        }
        jaggedOuterPath.close()
        specialEffectPaint.strokeWidth = 1.3f * density
        specialEffectPaint.color = withAlpha(COLOR_RUDRA_GOLD, 185)
        canvas.drawPath(jaggedOuterPath, specialEffectPaint)

        jaggedInnerPath.reset()
        for (i in 0 until 3) {
            val a = PI / 2.0 + i * (2.0 * PI / 3.0)
            val px = cx + (cos(a) * mandR).toFloat()
            val py = cy + (sin(a) * mandR).toFloat()
            if (i == 0) jaggedInnerPath.moveTo(px, py) else jaggedInnerPath.lineTo(px, py)
        }
        jaggedInnerPath.close()
        specialEffectPaint.color = withAlpha(COLOR_RUDRA_SAFFRON, 175)
        canvas.drawPath(jaggedInnerPath, specialEffectPaint)
        canvas.restore()

        // Rising fire embers
        val embers = if (lowBatteryMode) 5 else 12
        for (e in 0 until embers) {
            val p = ((timeSec * 0.65 + e * 0.17) % 1.0).toFloat()
            val ex = cx + (sin(e * 2.1 + timeSec * 1.6) * baseRadius * 0.95).toFloat()
            val ey = cy + baseRadius * (0.95f - p * 2.0f)
            val col = if (e % 2 == 0) COLOR_RUDRA_GOLD else COLOR_RUDRA_SAFFRON
            stardustPaint.color = withAlpha(col, ((1f - p) * 235).toInt().coerceIn(0, 235))
            canvas.drawCircle(ex, ey, (1.1f + (1f - p) * 1.2f) * density, stardustPaint)
        }

        // Sharp glowing 3D-style Trishul silhouette centered
        val h = baseRadius * (1.28f + amp * 0.08f)
        val prongW = h * 0.42f
        val topY = cy - h * 0.80f
        val forkY = cy - h * 0.16f
        val botY = cy + h * 0.84f

        // Outer fiery glow pass
        specialEffectPaint.strokeWidth = (4.2f + amp * 1.4f) * density
        specialEffectPaint.color = withAlpha(COLOR_RUDRA_SAFFRON, 130)
        drawTrishulGeometry(canvas, cx, cy, topY, forkY, botY, prongW, h, specialEffectPaint)

        // Bright molten gold core pass
        specialEffectPaint.strokeWidth = (1.9f + amp * 0.6f) * density
        specialEffectPaint.color = COLOR_RUDRA_WHITE_GOLD
        drawTrishulGeometry(canvas, cx, cy, topY, forkY, botY, prongW, h, specialEffectPaint)
    }

    private fun drawTrishulGeometry(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        topY: Float,
        forkY: Float,
        botY: Float,
        prongW: Float,
        h: Float,
        paint: Paint,
    ) {
        // Central shaft & spear tip
        canvas.drawLine(cx, topY - h * 0.10f, cx, botY, paint)
        // Left & right curved trident prongs
        jaggedOuterPath.reset()
        jaggedOuterPath.moveTo(cx - prongW, topY + h * 0.12f)
        jaggedOuterPath.quadTo(cx - prongW * 1.08f, forkY + h * 0.05f, cx, forkY + h * 0.06f)
        jaggedOuterPath.quadTo(cx + prongW * 1.08f, forkY + h * 0.05f, cx + prongW, topY + h * 0.12f)
        canvas.drawPath(jaggedOuterPath, paint)
        // Mini damaru crossbar
        val damaruY = cy + h * 0.24f
        canvas.drawLine(cx - prongW * 0.34f, damaruY - h * 0.08f, cx + prongW * 0.34f, damaruY + h * 0.08f, paint)
        canvas.drawLine(cx + prongW * 0.34f, damaruY - h * 0.08f, cx - prongW * 0.34f, damaruY + h * 0.08f, paint)
    }

    private fun drawMiniVenomSymbiote(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        amp: Float,
        density: Float,
    ) {
        // Aggressive outward liquid tendrils reacting strongly to voice/amp
        val tendrilCount = if (lowBatteryMode) 8 else 14
        val stretch = (0.28f + amp * 0.56f) * baseRadius
        specialEffectPaint.pathEffect = null
        specialEffectPaint.style = Paint.Style.STROKE
        for (i in 0 until tendrilCount) {
            val baseA = i * (2.0 * PI / tendrilCount) + sin(timeSec * 1.7 + i) * 0.22
            val wave = sin(timeSec * 5.2 + i * 1.9).toFloat()
            val tipR = baseRadius * 0.92f + stretch * (0.65f + 0.35f * kotlin.math.abs(wave))
            val ctrlA = baseA + 0.26 * wave
            val ctrlR = baseRadius * 0.62f + stretch * 0.35f
            thunderArcPath.reset()
            thunderArcPath.moveTo(cx + (cos(baseA) * coreR * 0.6f).toFloat(), cy + (sin(baseA) * coreR * 0.6f).toFloat())
            thunderArcPath.quadTo(
                cx + (cos(ctrlA) * ctrlR).toFloat(),
                cy + (sin(ctrlA) * ctrlR).toFloat(),
                cx + (cos(baseA) * tipR).toFloat(),
                cy + (sin(baseA) * tipR).toFloat(),
            )
            specialEffectPaint.strokeWidth = (2.1f + amp * 1.4f) * density
            specialEffectPaint.color = withAlpha(
                if (i % 2 == 0) COLOR_VENOM_TOXIC else COLOR_VENOM_DARK,
                (155 + amp * 90).toInt().coerceIn(100, 255),
            )
            canvas.drawPath(thunderArcPath, specialEffectPaint)
        }

        // Spiky morphing liquid symbiote silhouette
        val pts = if (lowBatteryMode) 22 else 36
        jaggedOuterPath.reset()
        for (i in 0 until pts) {
            val a = i * (2.0 * PI / pts) + timeSec * 0.75
            val spike = (sin(a * 5.0 - timeSec * 4.4) * 0.5 + cos(a * 7.0 + timeSec * 3.1) * 0.5).toFloat()
            val r = baseRadius * (0.76f + spike * (0.18f + amp * 0.16f))
            val px = cx + (cos(a) * r).toFloat()
            val py = cy + (sin(a) * r).toFloat()
            if (i == 0) jaggedOuterPath.moveTo(px, py) else jaggedOuterPath.lineTo(px, py)
        }
        jaggedOuterPath.close()

        stardustPaint.color = Color.BLACK
        canvas.drawPath(jaggedOuterPath, stardustPaint)

        specialEffectPaint.strokeWidth = (2.0f + amp * 0.9f) * density
        specialEffectPaint.color = withAlpha(COLOR_VENOM_TOXIC, 235)
        canvas.drawPath(jaggedOuterPath, specialEffectPaint)

        // Sharp toxic green Venom-style eyes
        val eyeY = cy - baseRadius * 0.08f
        val eyeOffsetX = baseRadius * 0.28f
        jaggedInnerPath.reset()
        jaggedInnerPath.moveTo(cx - eyeOffsetX - baseRadius * 0.18f, eyeY - baseRadius * 0.14f)
        jaggedInnerPath.quadTo(cx - eyeOffsetX, eyeY + baseRadius * 0.06f, cx - eyeOffsetX + baseRadius * 0.20f, eyeY + baseRadius * 0.12f)
        jaggedInnerPath.quadTo(cx - eyeOffsetX - baseRadius * 0.05f, eyeY - baseRadius * 0.02f, cx - eyeOffsetX - baseRadius * 0.18f, eyeY - baseRadius * 0.14f)
        jaggedInnerPath.close()
        stardustPaint.color = COLOR_VENOM_TOXIC
        canvas.drawPath(jaggedInnerPath, stardustPaint)

        jaggedInnerPath.reset()
        jaggedInnerPath.moveTo(cx + eyeOffsetX + baseRadius * 0.18f, eyeY - baseRadius * 0.14f)
        jaggedInnerPath.quadTo(cx + eyeOffsetX, eyeY + baseRadius * 0.06f, cx + eyeOffsetX - baseRadius * 0.20f, eyeY + baseRadius * 0.12f)
        jaggedInnerPath.quadTo(cx + eyeOffsetX + baseRadius * 0.05f, eyeY - baseRadius * 0.02f, cx + eyeOffsetX + baseRadius * 0.18f, eyeY - baseRadius * 0.14f)
        jaggedInnerPath.close()
        canvas.drawPath(jaggedInnerPath, stardustPaint)
    }

    private fun drawMiniMayaHeart(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        density: Float,
    ) {
        // Dual-beat rhythmic heartbeat scale
        val cycle = (timeSec * 1.15) % 1.0
        val beat = when {
            cycle < 0.14 -> sin(cycle / 0.14 * PI).toFloat()
            cycle in 0.20..0.34 -> 0.7f * sin((cycle - 0.20) / 0.14 * PI).toFloat()
            else -> 0f
        }
        val s = baseRadius * (0.94f + beat * 0.14f + amp * 0.14f)
        val topY = cy - s * 0.18f
        val botY = cy + s * 0.78f

        jaggedOuterPath.reset()
        jaggedOuterPath.moveTo(cx, botY)
        jaggedOuterPath.cubicTo(cx - s * 1.18f, cy + s * 0.08f, cx - s * 0.85f, topY - s * 0.82f, cx, topY - s * 0.14f)
        jaggedOuterPath.cubicTo(cx + s * 0.85f, topY - s * 0.82f, cx + s * 1.18f, cy + s * 0.08f, cx, botY)
        jaggedOuterPath.close()

        // Multi-layer neon bloom
        specialEffectPaint.pathEffect = null
        specialEffectPaint.style = Paint.Style.STROKE
        specialEffectPaint.strokeWidth = (5.0f + beat * 2.0f) * density
        specialEffectPaint.color = withAlpha(COLOR_MAYA_PURPLE, 115)
        canvas.drawPath(jaggedOuterPath, specialEffectPaint)

        stardustPaint.color = withAlpha(COLOR_MAYA_PINK, (95 + beat * 70 + amp * 50).toInt().coerceIn(70, 210))
        canvas.drawPath(jaggedOuterPath, stardustPaint)

        specialEffectPaint.strokeWidth = 2.0f * density
        specialEffectPaint.color = COLOR_MAYA_WHITE_PINK
        canvas.drawPath(jaggedOuterPath, specialEffectPaint)

        // Orbiting starlight particles
        val starCount = if (lowBatteryMode) 5 else 9
        for (i in 0 until starCount) {
            val a = timeSec * 0.9 + i * (2.0 * PI / starCount)
            val r = baseRadius * (1.22f + 0.14f * sin(timeSec * 2.4 + i).toFloat())
            val alpha = (130 + 115 * kotlin.math.abs(sin(timeSec * 3.5 + i))).toInt().coerceIn(80, 250)
            stardustPaint.color = withAlpha(if (i % 2 == 0) COLOR_MAYA_WHITE_PINK else COLOR_MAYA_PINK, alpha)
            canvas.drawCircle(cx + (cos(a) * r).toFloat(), cy + (sin(a) * r).toFloat(), (1.4f + (i % 2) * 0.6f) * density, stardustPaint)
        }
    }

    private fun drawMiniFridayArcHud(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        coreR: Float,
        amp: Float,
        density: Float,
    ) {
        // Layered tactical cyan arc-reactor segments
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = baseRadius * (1.22f + amp * 0.08f),
            startDeg = (timeSec * 44.0).toFloat(),
            sweepDeg = 42f,
            count = 5,
            color = COLOR_FRIDAY_CYAN,
            alpha = 225,
            strokeWidth = 2.1f * density,
        )
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = baseRadius * 0.92f,
            startDeg = -(timeSec * 62.0).toFloat(),
            sweepDeg = 68f,
            count = 3,
            color = COLOR_FRIDAY_BLUE,
            alpha = 205,
            strokeWidth = 1.6f * density,
        )

        // Glowing inverted Stark-style arc triangle
        val triR = coreR * (1.05f + amp * 0.16f)
        jaggedOuterPath.reset()
        for (i in 0 until 3) {
            val a = PI / 2.0 + i * (2.0 * PI / 3.0)
            val px = cx + (cos(a) * triR).toFloat()
            val py = cy + (sin(a) * triR).toFloat()
            if (i == 0) jaggedOuterPath.moveTo(px, py) else jaggedOuterPath.lineTo(px, py)
        }
        jaggedOuterPath.close()
        specialEffectPaint.pathEffect = null
        specialEffectPaint.style = Paint.Style.STROKE
        specialEffectPaint.strokeWidth = (2.1f + amp * 0.8f) * density
        specialEffectPaint.color = COLOR_FRIDAY_CORE
        canvas.drawPath(jaggedOuterPath, specialEffectPaint)

        stardustPaint.color = withAlpha(COLOR_FRIDAY_CORE, (195 + amp * 60).toInt().coerceIn(140, 255))
        canvas.drawCircle(cx, cy, coreR * 0.34f, stardustPaint)
    }

    private fun drawMiniHologramRings(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        baseRadius: Float,
        amp: Float,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        density: Float,
    ) {
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = baseRadius * (1.20f + amp * 0.08f),
            startDeg = (timeSec * 40.0).toFloat(),
            sweepDeg = 68f,
            count = 3,
            color = primaryColor,
            alpha = 200,
            strokeWidth = 1.6f * density,
        )
        drawArcSegments(
            canvas = canvas,
            cx = cx,
            cy = cy,
            radius = baseRadius * 0.98f,
            startDeg = -(timeSec * 30.0).toFloat(),
            sweepDeg = 92f,
            count = 2,
            color = secondaryColor,
            alpha = 180,
            strokeWidth = 1.25f * density,
        )
        val dotA = timeSec * 1.9
        stardustPaint.color = withAlpha(accentColor, 240)
        canvas.drawCircle(
            cx + (cos(dotA) * baseRadius * 1.2f).toFloat(),
            cy + (sin(dotA) * baseRadius * 1.2f).toFloat(),
            2.4f * density,
            stardustPaint,
        )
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
        OrbMode.ERROR -> COLOR_DANGER
        OrbMode.WAKE_BURST,
        OrbMode.THINKING,
        -> persona.accentColorHex
        OrbMode.LISTENING -> persona.secondaryColorHex
        OrbMode.IDLE,
        OrbMode.SPEAKING,
        OrbMode.LIVE,
        -> persona.primaryColorHex
    }

    private fun secondaryColorForMode(mode: OrbMode): Int = when (mode) {
        OrbMode.ERROR -> COLOR_AMBER
        OrbMode.LISTENING -> persona.primaryColorHex
        OrbMode.IDLE,
        OrbMode.WAKE_BURST,
        OrbMode.THINKING,
        OrbMode.SPEAKING,
        OrbMode.LIVE,
        -> persona.secondaryColorHex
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
        private val SIGNATURE_PERSONA_IDS = setOf("ultron", "rudra", "venom", "maya", "friday", "jarvis", "daksh", "nova")
        private val COLOR_AMBER = Color.parseColor("#FFB74D")
        private val COLOR_DANGER = Color.parseColor("#FF5252")
        private val COLOR_ULTRON_CORE = Color.parseColor("#2A0408")
        private val COLOR_ULTRON_RED = Color.parseColor("#FF1744")
        private val COLOR_ULTRON_BRIGHT = Color.parseColor("#FF5252")
        private val COLOR_ULTRON_HOT = Color.parseColor("#FF8A80")
        private val COLOR_RUDRA_SAFFRON = Color.parseColor("#FF6D00")
        private val COLOR_RUDRA_GOLD = Color.parseColor("#FFD740")
        private val COLOR_RUDRA_WHITE_GOLD = Color.parseColor("#FFF8E1")
        private val COLOR_VENOM_TOXIC = Color.parseColor("#00FF66")
        private val COLOR_VENOM_DARK = Color.parseColor("#0B5D2A")
        private val COLOR_MAYA_PURPLE = Color.parseColor("#9C27B0")
        private val COLOR_MAYA_PINK = Color.parseColor("#FF4081")
        private val COLOR_MAYA_WHITE_PINK = Color.parseColor("#FCE4EC")
        private val COLOR_FRIDAY_CYAN = Color.parseColor("#00E5FF")
        private val COLOR_FRIDAY_BLUE = Color.parseColor("#2979FF")
        private val COLOR_FRIDAY_CORE = Color.parseColor("#E0F7FA")
    }
}

@Composable
fun Daksh3DOrb(
    mode: OrbMode,
    amplitude: Float,
    persona: PersonaConfig = PersonaRegistry.getActivePersona(),
    cinematicDanceEnabled: Boolean = PersonaRegistry.isCinematicOrbDanceEnabled(),
    lowBatteryMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx ->
            Daksh3DOrbView(ctx).apply {
                setPersona(persona)
                setCinematicDanceEnabled(cinematicDanceEnabled)
                setLowBatteryMode(lowBatteryMode)
            }
        },
        update = { view ->
            view.setPersona(persona)
            view.setCinematicDanceEnabled(cinematicDanceEnabled)
            view.setLowBatteryMode(lowBatteryMode)
            view.setMode(mode)
            view.setAmplitude(amplitude)
        },
        modifier = modifier,
    )
}
