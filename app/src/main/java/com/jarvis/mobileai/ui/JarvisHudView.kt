package com.jarvis.mobileai.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Custom Futuristic Iron Man JARVIS-inspired Glowing Circular Core & Animated HUD Rings.
 */
class JarvisHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class HudState {
        IDLE, LISTENING, PROCESSING, EXECUTING, AWAITING_CONFIRMATION, COMPLETED, ERROR
    }

    private var currentState: HudState = HudState.IDLE
    private var outerAngle = 0f
    private var innerAngle = 0f
    private var pulseScale = 1f
    private var audioLevel = 0f

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F7FF")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        letterSpacing = 0.2f
    }

    private val outerRect = RectF()
    private val middleRect = RectF()
    private val innerRect = RectF()

    private val rotationAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 9000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { anim ->
            val value = anim.animatedValue as Float
            val speedFactor = when (currentState) {
                HudState.PROCESSING, HudState.EXECUTING -> 2.5f
                HudState.LISTENING -> 1.8f
                else -> 1f
            }
            outerAngle = (value * speedFactor) % 360f
            innerAngle = (360f - (value * speedFactor * 1.4f)) % 360f
            invalidate()
        }
    }

    private val pulseAnimator = ValueAnimator.ofFloat(0.95f, 1.07f).apply {
        duration = 1200L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        addUpdateListener { anim ->
            pulseScale = anim.animatedValue as Float
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rotationAnimator.start()
        pulseAnimator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        rotationAnimator.cancel()
        pulseAnimator.cancel()
    }

    fun setState(state: HudState) {
        currentState = state
        if (state != HudState.LISTENING) audioLevel = 0f
        invalidate()
    }

    fun updateAudioLevel(rmsDb: Float) {
        audioLevel = (rmsDb.coerceIn(0f, 12f)) / 12f
        invalidate()
    }

    private fun activeColor(): Int {
        return when (currentState) {
            HudState.IDLE -> Color.parseColor("#00E5FF")
            HudState.LISTENING -> Color.parseColor("#18FFFF")
            HudState.PROCESSING -> Color.parseColor("#40C4FF")
            HudState.EXECUTING -> Color.parseColor("#00E676")
            HudState.AWAITING_CONFIRMATION -> Color.parseColor("#FFB300")
            HudState.COMPLETED -> Color.parseColor("#00E676")
            HudState.ERROR -> Color.parseColor("#FF1744")
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxRadius = (minOf(width, height) / 2f) * 0.90f
        val accent = activeColor()

        // 1. Glowing Radial Core
        val coreRadius = maxRadius * 0.48f * pulseScale + (audioLevel * 22f)
        corePaint.shader = RadialGradient(
            cx, cy, coreRadius,
            intArrayOf(
                Color.argb(145, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.argb(35, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreRadius, corePaint)

        // 2. Outer Segmented HUD Ring (Clockwise)
        ringPaint.color = accent
        ringPaint.alpha = 210
        ringPaint.strokeWidth = 7f
        val r1 = maxRadius * 0.92f
        outerRect.set(cx - r1, cy - r1, cx + r1, cy + r1)
        for (i in 0 until 4) {
            canvas.drawArc(outerRect, outerAngle + i * 90f, 52f, false, ringPaint)
        }

        // 3. Middle Dashed Technical Ring (Counter-Clockwise)
        ringPaint.alpha = 140
        ringPaint.strokeWidth = 4f
        val r2 = maxRadius * 0.75f
        middleRect.set(cx - r2, cy - r2, cx + r2, cy + r2)
        for (i in 0 until 12) {
            canvas.drawArc(middleRect, innerAngle + i * 30f, 14f, false, ringPaint)
        }

        // 4. Inner Core Stabilizer Ring
        ringPaint.alpha = 240
        ringPaint.strokeWidth = 5f
        val r3 = maxRadius * 0.56f
        innerRect.set(cx - r3, cy - r3, cx + r3, cy + r3)
        canvas.drawArc(innerRect, outerAngle * 1.5f, 220f, false, ringPaint)

        // 5. Central "J.A.R.V.I.S" Text
        textPaint.textSize = maxRadius * 0.17f
        val baseline = cy - ((textPaint.descent() + textPaint.ascent()) / 2f)
        canvas.drawText("J.A.R.V.I.S", cx, baseline, textPaint)
    }
}
