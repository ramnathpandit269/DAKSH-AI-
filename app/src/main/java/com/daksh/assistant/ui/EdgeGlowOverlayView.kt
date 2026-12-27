package com.daksh.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import kotlin.math.sin

class EdgeGlowOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var persona: PersonaConfig = PersonaRegistry.getActivePersona(context)
    private var glowActive: Boolean = false
    private var targetAlphaFactor: Float = 0f
    private var currentAlphaFactor: Float = 0f
    private var targetAmplitude: Float = 0f
    private var smoothedAmplitude: Float = 0f

    private var rotationDeg: Float = 0f
    private var timeSec: Double = 0.0
    private var lastFrameMs: Long = 0L
    private var isAnimating: Boolean = false

    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0
    private var sweepShader: SweepGradient? = null
    private val shaderMatrix = Matrix()
    private val drawRect = RectF()

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isAnimating) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(1L, 48L) / 1000f)
            lastFrameMs = now
            timeSec += dt

            val fadeSpeed = if (glowActive) 5.5f else 4.2f
            currentAlphaFactor += (targetAlphaFactor - currentAlphaFactor) * (dt * fadeSpeed).coerceAtMost(1f)

            val idleBreath = (0.14 + 0.08 * sin(timeSec * 2.8)).toFloat()
            val desiredAmp = maxOf(targetAmplitude, if (glowActive) idleBreath else 0f)
            smoothedAmplitude += (desiredAmp - smoothedAmplitude) * (dt * 12f).coerceAtMost(1f)

            // Smooth continuous multi-color perimeter rotation accelerating with audio amplitude
            rotationDeg = (rotationDeg + dt * (82f + smoothedAmplitude * 96f)) % 360f

            if (!glowActive && currentAlphaFactor < 0.015f) {
                currentAlphaFactor = 0f
                stopLoop()
                invalidate()
                onFadeOutComplete?.invoke()
                return
            }

            invalidate()
            postOnAnimation(this)
        }
    }

    var onFadeOutComplete: (() -> Unit)? = null

    init {
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setPersona(newPersona: PersonaConfig) {
        if (persona != newPersona) {
            persona = newPersona
            rebuildSweepShader(cachedWidth, cachedHeight)
            invalidate()
        }
    }

    fun setGlowVisible(visible: Boolean) {
        glowActive = visible
        targetAlphaFactor = if (visible) 1f else 0f
        if (visible) {
            visibility = VISIBLE
            if (isAttachedToWindow) {
                startLoop()
            }
        } else if (currentAlphaFactor <= 0.015f) {
            stopLoop()
            invalidate()
            onFadeOutComplete?.invoke()
        } else if (isAttachedToWindow) {
            startLoop()
        }
    }

    fun setAmplitude(value: Float) {
        targetAmplitude = value.coerceIn(0f, 1f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (glowActive || currentAlphaFactor > 0.015f) {
            startLoop()
        }
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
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
        rebuildSweepShader(w, h)
    }

    private fun rebuildSweepShader(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val shader = SweepGradient(
            w * 0.5f,
            h * 0.5f,
            intArrayOf(
                persona.primaryColorHex,
                persona.secondaryColorHex,
                persona.accentColorHex,
                persona.secondaryColorHex,
                persona.primaryColorHex,
            ),
            floatArrayOf(0f, 0.25f, 0.52f, 0.78f, 1f),
        )
        sweepShader = shader
        glowPaint.shader = shader
        rimPaint.shader = shader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (currentAlphaFactor <= 0.005f) return
        val w = cachedWidth.takeIf { it > 0 } ?: width
        val h = cachedHeight.takeIf { it > 0 } ?: height
        val shader = sweepShader ?: return
        if (w <= 0 || h <= 0) return

        val density = resources.displayMetrics.density
        val amp = smoothedAmplitude
        val fade = currentAlphaFactor

        shaderMatrix.setRotate(rotationDeg, w * 0.5f, h * 0.5f)
        shader.setLocalMatrix(shaderMatrix)

        val cornerRadius = 30f * density
        val maxSpread = (28f + amp * 20f) * density

        // Multi-pass feathered neon aura rotating continuously around all 4 edges
        for (i in 0 until GLOW_PASSES) {
            val t = i.toFloat() / (GLOW_PASSES - 1).coerceAtLeast(1)
            val strokeWidth = maxSpread * (1f - t * 0.82f)
            val inset = strokeWidth * 0.30f
            val baseAlpha = (16f + t * t * 106f) * (0.76f + amp * 0.44f) * fade
            glowPaint.strokeWidth = strokeWidth
            glowPaint.alpha = baseAlpha.toInt().coerceIn(0, 235)
            drawRect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, glowPaint)
        }

        // Crisp glowing inner border rim wrapping all 4 screen edges
        val rimWidth = (3.0f + amp * 2.1f) * density
        val rimInset = rimWidth * 0.5f
        rimPaint.strokeWidth = rimWidth
        rimPaint.alpha = ((195f + amp * 60f) * fade).toInt().coerceIn(0, 255)
        drawRect.set(rimInset, rimInset, w - rimInset, h - rimInset)
        canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, rimPaint)
    }

    companion object {
        private const val GLOW_PASSES = 6

        fun createOverlayLayoutParams(overlayType: Int): WindowManager.LayoutParams =
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    fitInsetsTypes = 0
                }
            }
    }
}

@Composable
fun DakshEdgeGlowFrame(
    active: Boolean,
    amplitude: Float,
    persona: PersonaConfig = PersonaRegistry.getActivePersona(),
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx ->
            EdgeGlowOverlayView(ctx).apply {
                setPersona(persona)
            }
        },
        update = { view ->
            view.setPersona(persona)
            view.setGlowVisible(active)
            view.setAmplitude(amplitude)
        },
        modifier = modifier,
    )
}
