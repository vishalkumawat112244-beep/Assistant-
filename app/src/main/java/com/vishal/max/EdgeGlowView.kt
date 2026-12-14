package com.vishal.max

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.sin

class EdgeGlowView(context: Context) : View(context) {

    var isThinking: Boolean = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(248, 8, 10, 16)
    }

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val coreWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(235, 255, 255, 255)
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(200, 220, 245, 255)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val capsuleRect = RectF()
    private val clipPath = Path()
    private val wavePath = Path()

    private val rainbowColors = intArrayOf(
        Color.parseColor("#00E5FF"),
        Color.parseColor("#7C4DFF"),
        Color.parseColor("#FF4081"),
        Color.parseColor("#FFAB40"),
        Color.parseColor("#00E5FF")
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val t = (System.currentTimeMillis() % 100000L) / 1000f

        // Bilkul top edge se chipka hua black Dynamic Island pill (punch-hole camera iske andar sama jayega)
        val capW = w * 0.66f
        val capH = 44f * d
        val left = (w - capW) * 0.5f
        val top = 4f * d
        val radius = capH * 0.5f
        capsuleRect.set(left, top, left + capW, top + capH)

        val borderShader = LinearGradient(
            capsuleRect.left,
            capsuleRect.top,
            capsuleRect.right,
            capsuleRect.bottom,
            rainbowColors,
            null,
            Shader.TileMode.CLAMP
        )

        auraPaint.shader = borderShader
        auraPaint.strokeWidth = 7f * d
        auraPaint.alpha = 75
        canvas.drawRoundRect(capsuleRect, radius, radius, auraPaint)

        // Peeche poora Black background
        canvas.drawRoundRect(capsuleRect, radius, radius, bgPaint)

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(capsuleRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Andar chalti hui rainbow voice waves
        val cy = capsuleRect.centerY() + (4f * d)
        val usableW = capsuleRect.width() - (16f * d)
        val startX = capsuleRect.left + (8f * d)
        val speed = if (isThinking) 5.8f else 3.8f
        val ampScale = if (isThinking) 1.25f else 1.0f

        val layers = 3
        for (layer in 0 until layers) {
            wavePath.reset()
            val freq = 2.0f + layer * 0.65f
            val phase = t * speed + layer * 1.4f
            val maxAmp = (capH * 0.22f) * ampScale * (1f - layer * 0.16f)

            var step = 0
            while (step <= 48) {
                val ratio = step / 48f
                val x = startX + ratio * usableW
                val envelope = sin(ratio * PI).toFloat()
                val y = cy + sin(ratio * freq * 2f * PI + phase).toFloat() * maxAmp * envelope
                if (step == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                step++
            }

            wavePaint.shader = borderShader
            wavePaint.strokeWidth = (3.3f - layer * 0.65f) * d
            wavePaint.alpha = 220 - layer * 45
            canvas.drawPath(wavePath, wavePaint)

            if (layer == 0) {
                coreWavePaint.strokeWidth = 1.15f * d
                canvas.drawPath(wavePath, coreWavePaint)
            }
        }

        val dot1X = capsuleRect.left + capW * (0.28f + 0.08f * sin(t * 2.1f))
        val dot1Y = cy - (6f * d) * sin(t * 3.0f)
        canvas.drawCircle(dot1X, dot1Y, 1.3f * d, dotPaint)

        val dot2X = capsuleRect.left + capW * (0.72f + 0.08f * sin(t * 1.7f + 1.2f))
        val dot2Y = cy + (6f * d) * sin(t * 2.6f + 0.8f)
        canvas.drawCircle(dot2X, dot2Y, 1.2f * d, dotPaint)

        canvas.restore()

        borderPaint.shader = borderShader
        borderPaint.strokeWidth = 1.5f * d
        borderPaint.alpha = 230
        canvas.drawRoundRect(capsuleRect, radius, radius, borderPaint)

        postInvalidateOnAnimation()
    }
}
