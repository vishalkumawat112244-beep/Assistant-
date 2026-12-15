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

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val baseSpherePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val glassSpecPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val clipPath = Path()

    private val rimColors = intArrayOf(
        Color.parseColor("#C084FC"),
        Color.parseColor("#38BDF8"),
        Color.parseColor("#F472B6"),
        Color.parseColor("#818CF8"),
        Color.parseColor("#C084FC")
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
            1 -> 1.0f + 0.055f * sin(t * 6.0f)
            2 -> 1.0f + 0.075f * sin(t * 8.0f)
            else -> 1.0f + 0.02f * sin(t * 2.2f)
        }
        val radius = (minOf(w, h) * 0.36f) * pulse

        // Soft ambient cosmic halo behind sphere
        auraPaint.shader = RadialGradient(
            cx,
            cy,
            radius * 1.55f,
            intArrayOf(
                Color.argb(115, 168, 85, 247),
                Color.argb(55, 56, 189, 248),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.45f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius * 1.55f, auraPaint)

        // Deep obsidian-violet glass base
        baseSpherePaint.shader = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(
                Color.parseColor("#1E1238"),
                Color.parseColor("#0D081D"),
                Color.parseColor("#05030C")
            ),
            floatArrayOf(0f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, baseSpherePaint)

        // Clip inside sphere for smooth plasma clouds
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, radius * 0.97f, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val speed = when (stateMode) {
            1 -> 2.6f
            2 -> 3.8f
            else -> 1.2f
        }

        // Plasma Blob 1: Cyan-Blue energy cloud
        val b1x = cx + cos(t * speed).toFloat() * (radius * 0.32f)
        val b1y = cy + sin(t * speed * 0.9f).toFloat() * (radius * 0.28f)
        blobPaint.shader = RadialGradient(
            b1x,
            b1y,
            radius * 0.78f,
            intArrayOf(
                Color.argb(215, 56, 189, 248),
                Color.argb(95, 59, 130, 246),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(b1x, b1y, radius * 0.78f, blobPaint)

        // Plasma Blob 2: Magenta-Purple energy cloud
        val b2x = cx + cos(t * speed * 0.85f + 2.1f).toFloat() * (radius * 0.34f)
        val b2y = cy + sin(t * speed * 1.1f + 1.4f).toFloat() * (radius * 0.30f)
        blobPaint.shader = RadialGradient(
            b2x,
            b2y,
            radius * 0.82f,
            intArrayOf(
                Color.argb(220, 192, 132, 252),
                Color.argb(110, 236, 72, 153),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(b2x, b2y, radius * 0.82f, blobPaint)

        // Plasma Blob 3: Deep Indigo core swirl
        val b3x = cx + sin(t * speed * 1.2f + 4.0f).toFloat() * (radius * 0.25f)
        val b3y = cy + cos(t * speed * 0.8f + 3.2f).toFloat() * (radius * 0.25f)
        blobPaint.shader = RadialGradient(
            b3x,
            b3y,
            radius * 0.65f,
            intArrayOf(
                Color.argb(180, 244, 114, 182),
                Color.TRANSPARENT
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(b3x, b3y, radius * 0.65f, blobPaint)

        // Top glossy 3D glass reflection arc
        glassSpecPaint.shader = RadialGradient(
            cx - radius * 0.28f,
            cy - radius * 0.36f,
            radius * 0.68f,
            intArrayOf(
                Color.argb(150, 255, 255, 255),
                Color.argb(35, 255, 255, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx - radius * 0.28f, cy - radius * 0.36f, radius * 0.68f, glassSpecPaint)

        canvas.restore()

        // Thin luminous glass rim
        val sweep = SweepGradient(cx, cy, rimColors, null)
        canvas.save()
        canvas.rotate((t * 45f) % 360f, cx, cy)
        rimPaint.shader = sweep
        rimPaint.strokeWidth = 2.2f * d
        rimPaint.alpha = 215
        canvas.drawCircle(cx, cy, radius, rimPaint)
        canvas.restore()

        postInvalidateOnAnimation()
    }
}
