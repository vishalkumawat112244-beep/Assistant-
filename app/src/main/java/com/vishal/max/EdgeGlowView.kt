package com.vishal.max

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

class EdgeGlowView(context: Context) : View(context) {

    @Volatile
    var isThinking: Boolean = false

    private var phase = 0f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xE6080B14.toInt()
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w <= 0f) return

        val d = resources.displayMetrics.density
        val pillW = 148f * d
        val pillH = 68f * d
        val topY = 10f * d
        val leftX = (w - pillW) / 2f
        val rect = RectF(leftX, topY, leftX + pillW, topY + pillH)
        val radius = pillH / 2f

        // 1. Dark translucent glass capsule (Dynamic Island style)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // 2. Clip inside capsule for plasma wave / spinner
        canvas.save()
        val clipPath = Path().apply {
            addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
        canvas.clipPath(clipPath)

        if (!isThinking) {
            // Video 2 jaisi multi-color glowing plasma wave
            val cx = rect.centerX() + sin(phase * Math.PI * 2).toFloat() * (18f * d)
            val cy = rect.centerY() - (4f * d)
            val glowRadius = pillW * 0.55f

            val colors = intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFFF5252.toInt(),
                0xFF40C4FF.toInt(),
                0xFF7C4DFF.toInt(),
                0x00000000
            )
            val stops = floatArrayOf(0f, 0.25f, 0.55f, 0.8f, 1f)
            wavePaint.shader = RadialGradient(cx, cy, glowRadius, colors, stops, Shader.TileMode.CLAMP)
            canvas.drawOval(
                RectF(rect.left - 10f * d, rect.top + 8f * d, rect.right + 10f * d, rect.bottom + 14f * d),
                wavePaint
            )
        } else {
            // Thinking state: Video 2 ke end jaisa rotating white dot spinner
            val cx = rect.left + 36f * d
            val cy = rect.centerY()
            val orbitR = 10f * d
            val dotCount = 8
            for (i in 0 until dotCount) {
                val angle = (i.toDouble() / dotCount) * Math.PI * 2.0
                val dx = cx + (cos(angle) * orbitR).toFloat()
                val dy = cy + (sin(angle) * orbitR).toFloat()
                val diff = ((i - (phase * dotCount).toInt()) + dotCount) % dotCount
                dotPaint.alpha = (255 - diff * 26).coerceIn(45, 255)
                val dotR = if (diff == 0) 2.6f * d else 1.9f * d
                canvas.drawCircle(dx, dy, dotR, dotPaint)
            }
        }
        canvas.restore()

        // 3. Glass rim highlight border
        borderPaint.strokeWidth = 2f * d
        borderPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(0xAAFFFFFF.toInt(), 0x4480D8FF.toInt(), 0xAAFFFFFF.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radius, radius, borderPaint)
    }
}
