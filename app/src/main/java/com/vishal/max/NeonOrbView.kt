package com.vishal.max

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class NeonOrbView(context: Context) : View(context) {

    var stateMode: Int = 0 // 0 = idle, 1 = listening, 2 = thinking/speaking

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val sphereFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val coreRibbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(220, 255, 255, 255)
    }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val clipPath = Path()
    private val ribbonPath = Path()

    private val neonColors = intArrayOf(
        Color.parseColor("#00E5FF"),
        Color.parseColor("#7C4DFF"),
        Color.parseColor("#FF4081"),
        Color.parseColor("#536DFE"),
        Color.parseColor("#00E5FF")
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val cx = w * 0.5f
        val cy = h * 0.5f
        val t = (System.currentTimeMillis() % 100000L) / 1000f

        val pulse = when (stateMode) {
            1 -> 1.0f + 0.06f * sin(t * 6.5f)
            2 -> 1.0f + 0.08f * sin(t * 8.5f)
            else -> 1.0f + 0.025f * sin(t * 2.5f)
        }
        val baseRadius = (minOf(w, h) * 0.34f) * pulse

        // Outer cosmic purple-cyan halo
        outerGlowPaint.shader = RadialGradient(
            cx,
            cy,
            baseRadius * 1.48f,
            intArrayOf(
                Color.argb(135, 124, 77, 255),
                Color.argb(75, 0, 229, 255),
                Color.argb(0, 10, 8, 24)
            ),
            floatArrayOf(0.45f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseRadius * 1.48f, outerGlowPaint)

        // Deep glass sphere base
        sphereFillPaint.shader = RadialGradient(
            cx - baseRadius * 0.25f,
            cy - baseRadius * 0.25f,
            baseRadius * 1.2f,
            intArrayOf(
                Color.parseColor("#2A1859"),
                Color.parseColor("#130B2E"),
                Color.parseColor("#080514")
            ),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, baseRadius, sphereFillPaint)

        // Clip inside orb for swirling 3D Siri energy waves
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, baseRadius * 0.96f, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val sweep = SweepGradient(cx, cy, neonColors, null)
        val speed = when (stateMode) {
            1 -> 4.6f
            2 -> 6.4f
            else -> 2.4f
        }
        val ampFactor = when (stateMode) {
            1 -> 0.44f
            2 -> 0.52f
            else -> 0.32f
        }

        for (layer in 0 until 4) {
            ribbonPath.reset()
            val tiltAngle = (layer * 38f) + (t * 22f * if (layer % 2 == 0) 1f else -1f)
            canvas.save()
            canvas.rotate(tiltAngle, cx, cy)

            val span = baseRadius * 2.1f
            val startX = cx - span * 0.5f
            val freq = 1.6f + layer * 0.35f
            val phase = t * speed + layer * 1.3f
            val maxAmp = baseRadius * ampFactor * (1f - layer * 0.14f)

            var i = 0
            while (i <= 56) {
                val r = i / 56f
                val x = startX + r * span
                val env = sin(r * PI).toFloat()
                val y = cy + sin(r * freq * 2f * PI + phase).toFloat() * maxAmp * env
                if (i == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
                i++
            }

            ribbonPaint.shader = sweep
            ribbonPaint.strokeWidth = (10f - layer * 1.8f) * d
            ribbonPaint.alpha = 165 - layer * 25
            canvas.drawPath(ribbonPath, ribbonPaint)

            if (layer < 2) {
                coreRibbonPaint.strokeWidth = (2.2f - layer * 0.7f) * d
                canvas.drawPath(ribbonPath, coreRibbonPaint)
            }
            canvas.restore()
        }

        // Inner top-left specular highlight
        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx - baseRadius * 0.32f,
                cy - baseRadius * 0.35f,
                baseRadius * 0.55f,
                intArrayOf(Color.argb(120, 255, 255, 255), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx - baseRadius * 0.32f, cy - baseRadius * 0.35f, baseRadius * 0.55f, highlightPaint)
        canvas.restore()

        // Glowing rotating neon rim
        canvas.save()
        canvas.rotate((t * 60f) % 360f, cx, cy)
        rimPaint.shader = sweep
        rimPaint.strokeWidth = 3.0f * d
        rimPaint.alpha = 235
        canvas.drawCircle(cx, cy, baseRadius, rimPaint)
        canvas.restore()

        postInvalidateOnAnimation()
    }
}
