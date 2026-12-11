package com.vishal.max

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.View
import android.view.animation.LinearInterpolator

class EdgeGlowView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val strokePx = 10f * density
    private val blurPx = 18f * density
    private val cornerRadius = 36f * density

    // Orange -> Red-Pink -> Magenta -> Purple -> Cyan Blue -> Orange (smooth loop)
    private val colors = intArrayOf(
        0xFFFF6D00.toInt(), // Orange (top-left)
        0xFFFF1744.toInt(), // Red-Pink (top-right)
        0xFFD500F9.toInt(), // Purple-Magenta (right)
        0xFF00B0FF.toInt(), // Cyan Blue (bottom)
        0xFF651FFF.toInt(), // Deep Violet (left)
        0xFFFF6D00.toInt()  // Back to Orange
    )

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx * 1.8f
        maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
    }

    private val crispPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx * 0.75f
        maskFilter = BlurMaskFilter(4f * density, BlurMaskFilter.Blur.NORMAL)
    }

    private val rect = RectF()
    private val matrix = Matrix()
    private var gradient: SweepGradient? = null
    private var angle = 0f

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 3200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            gradient = SweepGradient(w / 2f, h / 2f, colors, null)
            val inset = strokePx * 0.6f
            rect.set(inset, inset, w - inset, h - inset)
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
        val g = gradient ?: return
        matrix.setRotate(angle, width / 2f, height / 2f)
        g.setLocalMatrix(matrix)
        glowPaint.shader = g
        crispPaint.shader = g

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, glowPaint)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, crispPaint)
    }
}
