package com.vishal.max

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.cos
import kotlin.math.sin

class EdgeGlowView(context: Context) : View(context) {

    @Volatile
    var isThinking: Boolean = false

    @Volatile
    var voiceLevel: Float = 0.35f

    private var phase = 0f
    private var expandFraction = 0f

    private val outerAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val glassBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val waveStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }

    private val waveGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    }

    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }

    private val waveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    private val expandAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 420L
        interpolator = OvershootInterpolator(1.15f)
        addUpdateListener {
            expandFraction = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        expandFraction = 0f
        if (!expandAnimator.isStarted) expandAnimator.start()
        if (!waveAnimator.isStarted) waveAnimator.start()
    }

    override fun onDetachedFromWindow() {
        expandAnimator.cancel()
        waveAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        if (w <= 0f) return

        val d = resources.displayMetrics.density
        val scale = expandFraction.coerceIn(0.05f, 1.05f)

        val targetW = (w * 0.74f).coerceAtMost(290f * d)
        val targetH = 92f * d
        val pillW = targetW * scale
        val pillH = targetH * scale

        val topY = 12f * d
        val leftX = (w - pillW) / 2f
        val rect = RectF(leftX, topY, leftX + pillW, topY + pillH)
        val cornerR = 28f * d * scale

        // 1. Soft multi-color outer ambient aura behind glass
        outerAuraPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(0x5500E5FF, 0x55AA00FF, 0x55FF6D00),
            null,
            Shader.TileMode.CLAMP
        )
        outerAuraPaint.maskFilter = BlurMaskFilter(14f * d, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(
            RectF(rect.left - 3f * d, rect.top - 2f * d, rect.right + 3f * d, rect.bottom + 5f * d),
            cornerR,
            cornerR,
            outerAuraPaint
        )

        // 2. Translucent smoky 3D glass capsule base
        glassBasePaint.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            intArrayOf(0xDD141926.toInt(), 0xCC090D16.toInt(), 0xDD1A1424.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, cornerR, cornerR, glassBasePaint)

        // 3. Clip inside glass capsule
        canvas.save()
        val clipPath = Path().apply {
            addRoundRect(rect, cornerR, cornerR, Path.Direction.CW)
        }
        canvas.clipPath(clipPath)

        if (!isThinking) {
            // 3A. Flowing multi-color liquid plasma waves (Cyan -> Violet -> Magenta -> Orange)
            val waveGradient = LinearGradient(
                rect.left, rect.centerY(), rect.right, rect.centerY(),
                intArrayOf(
                    0xFF00F0FF.toInt(),
                    0xFF536DFE.toInt(),
                    0xFFE040FB.toInt(),
                    0xFFFF6D00.toInt(),
                    0xFFFFD740.toInt()
                ),
                floatArrayOf(0f, 0.28f, 0.56f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
            waveGlowPaint.shader = waveGradient
            waveGlowPaint.maskFilter = BlurMaskFilter(8f * d, BlurMaskFilter.Blur.NORMAL)
            waveStrokePaint.shader = waveGradient

            val ampBoost = (0.75f + voiceLevel * 0.65f) * scale
            drawLiquidWave(canvas, rect, d, phase * 2.0 * Math.PI, 15f * d * ampBoost, 2.2, 4.5f * d, 12f * d)
            drawLiquidWave(canvas, rect, d, -phase * 2.0 * Math.PI + 1.4, 12f * d * ampBoost, 2.8, 3.2f * d, 9f * d)
            drawLiquidWave(canvas, rect, d, phase * 4.0 * Math.PI + 2.6, 8f * d * ampBoost, 3.4, 2.2f * d, 6f * d)

            // 3B. Subtle floating light sparkles inside plasma
            val sparkOffsets = floatArrayOf(0.18f, 0.36f, 0.54f, 0.72f, 0.85f)
            for (i in sparkOffsets.indices) {
                val sx = rect.left + rect.width() * sparkOffsets[i]
                val sy = rect.centerY() + sin(phase * Math.PI * 2 + i * 1.3).toFloat() * (14f * d * scale)
                sparkPaint.alpha = (130 + (sin(phase * Math.PI * 2 + i) * 100).toInt()).coerceIn(60, 235)
                canvas.drawCircle(sx, sy, 1.5f * d * scale, sparkPaint)
            }
        } else {
            // Thinking state: Glowing rotating spinner + soft center aura
            val cx = rect.centerX()
            val cy = rect.centerY()
            val aura = RadialGradient(
                cx, cy, 42f * d * scale,
                intArrayOf(0x667C4DFF, 0x3300E5FF, 0x00000000),
                null,
                Shader.TileMode.CLAMP
            )
            val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = aura }
            canvas.drawCircle(cx, cy, 42f * d * scale, auraPaint)

            val orbitR = 14f * d * scale
            val dotCount = 10
            for (i in 0 until dotCount) {
                val angle = (i.toDouble() / dotCount) * Math.PI * 2.0
                val dx = cx + (cos(angle) * orbitR).toFloat()
                val dy = cy + (sin(angle) * orbitR).toFloat()
                val diff = ((i - (phase * dotCount).toInt()) + dotCount) % dotCount
                dotPaint.alpha = (255 - diff * 22).coerceIn(45, 255)
                val dotR = if (diff == 0) 3.0f * d * scale else 2.0f * d * scale
                canvas.drawCircle(dx, dy, dotR, dotPaint)
            }
        }

        // 4. Curved top glass reflection highlight (3D glass look)
        val glossRect = RectF(
            rect.left + 8f * d,
            rect.top - rect.height() * 0.35f,
            rect.right - 8f * d,
            rect.top + rect.height() * 0.52f
        )
        glossPaint.shader = LinearGradient(
            rect.left, rect.top, rect.left, glossRect.bottom,
            intArrayOf(0x38FFFFFF, 0x05FFFFFF),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(glossRect, glossPaint)

        canvas.restore()

        // 5. Thin crisp iridescent glass rim border
        rimPaint.strokeWidth = 1.6f * d
        rimPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(0xCC80D8FF.toInt(), 0x88FFFFFF.toInt(), 0xCCFF80AB.toInt(), 0xCCFFD180.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, cornerR, cornerR, rimPaint)
    }

    private fun drawLiquidWave(
        canvas: Canvas,
        rect: RectF,
        d: Float,
        phaseRad: Double,
        amplitude: Float,
        frequency: Double,
        coreWidth: Float,
        glowWidth: Float
    ) {
        val path = Path()
        val startX = rect.left + 6f * d
        val endX = rect.right - 6f * d
        val widthSpan = endX - startX
        if (widthSpan <= 0f) return

        val steps = 48
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = startX + t * widthSpan
            // Edges par wave smooth taper hogi (envelope)
            val envelope = sin(t * Math.PI).toFloat()
            val y = rect.centerY() +
                sin(t * Math.PI * 2.0 * frequency + phaseRad).toFloat() * amplitude * envelope
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        waveGlowPaint.strokeWidth = glowWidth
        canvas.drawPath(path, waveGlowPaint)

        waveStrokePaint.strokeWidth = coreWidth
        canvas.drawPath(path, waveStrokePaint)
    }
}
