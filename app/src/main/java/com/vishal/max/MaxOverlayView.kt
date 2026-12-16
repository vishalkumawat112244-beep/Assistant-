package com.vishal.max

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class RobotMood {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING
}

class MaxOverlayController(
    private val context: Context,
    private val onRobotTap: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var edgeView: ScreenEdgeGlowView? = null
    private var robotView: DraggableRobotView? = null
    private var robotParams: WindowManager.LayoutParams? = null
    private var isShown = false

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (isShown) return
        if (!Settings.canDrawOverlays(context)) return

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val edge = ScreenEdgeGlowView(context)
        val edgeParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val dm = context.resources.displayMetrics
        val density = dm.density
        val boxW = (195 * density).toInt()
        val boxH = (175 * density).toInt()

        val prefs = context.getSharedPreferences(MaxBrain.PREFS_NAME, Context.MODE_PRIVATE)
        val savedX = prefs.getInt("robot_x", dm.widthPixels - boxW - (12 * density).toInt())
        val savedY = prefs.getInt("robot_y", (dm.heightPixels * 0.62f).toInt())

        val rParams = WindowManager.LayoutParams(
            boxW,
            boxH,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val robot = DraggableRobotView(context)
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        robot.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = rParams.x
                    initialY = rParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                    }
                    rParams.x = (initialX + dx).coerceIn(0, (dm.widthPixels - boxW).coerceAtLeast(0))
                    rParams.y = (initialY + dy).coerceIn(0, (dm.heightPixels - boxH).coerceAtLeast(0))
                    try {
                        wm.updateViewLayout(robot, rParams)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        prefs.edit()
                            .putInt("robot_x", rParams.x)
                            .putInt("robot_y", rParams.y)
                            .apply()
                    } else {
                        onRobotTap()
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(edge, edgeParams)
            wm.addView(robot, rParams)
            edgeView = edge
            robotView = robot
            robotParams = rParams
            isShown = true
        } catch (_: Exception) {
        }
    }

    fun updateState(mood: RobotMood, bubbleText: String = "", amplitude: Float = 0f) {
        edgeView?.setActive(mood != RobotMood.IDLE, amplitude)
        robotView?.setMood(mood, bubbleText, amplitude)
    }

    fun setPassThrough(passThrough: Boolean) {
        val robot = robotView ?: return
        val params = robotParams ?: return
        params.flags = if (passThrough) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        try {
            wm.updateViewLayout(robot, params)
        } catch (_: Exception) {
        }
    }

    fun hide() {
        try {
            edgeView?.let { wm.removeView(it) }
        } catch (_: Exception) {
        }
        try {
            robotView?.let { wm.removeView(it) }
        } catch (_: Exception) {
        }
        edgeView = null
        robotView = null
        isShown = false
    }
}

private class ScreenEdgeGlowView(context: Context) : View(context) {
    private var isGlowing = false
    private var phase = 0f
    private var voiceBoost = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val shaderMatrix = Matrix()

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            if (isGlowing) invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        animator.start()
    }

    fun setActive(active: Boolean, amplitude: Float) {
        isGlowing = active
        voiceBoost = amplitude.coerceIn(0f, 1f)
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isGlowing || width == 0 || height == 0) return

        val d = resources.displayMetrics.density
        val colors = intArrayOf(
            Color.parseColor("#00E5FF"),
            Color.parseColor("#D500F9"),
            Color.parseColor("#FF6D00"),
            Color.parseColor("#2979FF"),
            Color.parseColor("#00E5FF")
        )
        shaderMatrix.reset()
        shaderMatrix.setRotate(phase, width / 2f, height / 2f)
        val shader = SweepGradient(width / 2f, height / 2f, colors, null).apply {
            setLocalMatrix(shaderMatrix)
        }

        val outerStroke = (16f + voiceBoost * 8f) * d
        glowPaint.strokeWidth = outerStroke
        glowPaint.maskFilter = BlurMaskFilter(14f * d, BlurMaskFilter.Blur.NORMAL)
        glowPaint.shader = shader

        val outerPad = outerStroke * 0.35f
        val radius = 34f * d
        canvas.drawRoundRect(outerPad, outerPad, width - outerPad, height - outerPad, radius, radius, glowPaint)

        val innerStroke = (5.5f + voiceBoost * 2.5f) * d
        corePaint.strokeWidth = innerStroke
        corePaint.maskFilter = BlurMaskFilter(3f * d, BlurMaskFilter.Blur.NORMAL)
        corePaint.shader = shader

        val innerPad = innerStroke * 0.5f
        canvas.drawRoundRect(innerPad, innerPad, width - innerPad, height - innerPad, radius, radius, corePaint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}

private class DraggableRobotView(context: Context) : View(context) {
    @Volatile
    private var mood = RobotMood.IDLE

    @Volatile
    private var bubbleText = ""

    @Volatile
    private var amplitude = 0f

    private var tick = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyePath = Path()
    private val crownPath = Path()
    private val mouthRect = RectF()
    private val bubbleRect = RectF()

    private val loopAnimator = ValueAnimator.ofFloat(0f, 1000f).apply {
        duration = 16000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            tick += 0.06f
            invalidate()
        }
    }

    init {
        loopAnimator.start()
    }

    fun setMood(newMood: RobotMood, text: String, amp: Float) {
        mood = newMood
        bubbleText = text
        amplitude = amp.coerceIn(0f, 1f)
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val cx = width * 0.5f
        val floatY = sin(tick * 1.6f) * (3.5f * d)
        val headCy = height * 0.64f + floatY
        val headR = 35f * d

        // 1. High-contrast Dark-Glass Speech Bubble (visible on both white & dark apps!)
        val currentText = bubbleText
        if (currentText.isNotBlank()) {
            val clean = currentText.trim()
            val lines = wrapIntoTwoLines(clean, 24)
            val bh = if (lines.size > 1) 42f * d else 29f * d
            val bw = (width - 8f * d).coerceAtLeast(100f * d)
            val bLeft = (width - bw) / 2f
            val bTop = (headCy - headR - bh - 16f * d).coerceAtLeast(4f * d)
            bubbleRect.set(bLeft, bTop, bLeft + bw, bTop + bh)

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#E80F172A")
            canvas.drawRoundRect(bubbleRect, 14f * d, 14f * d, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.4f * d
            paint.color = Color.parseColor("#00E5FF")
            canvas.drawRoundRect(bubbleRect, 14f * d, 14f * d, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            paint.textSize = 10.2f * d
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = true

            if (lines.size == 1) {
                canvas.drawText(lines[0], cx, bTop + bh * 0.66f, paint)
            } else {
                canvas.drawText(lines[0], cx, bTop + 16f * d, paint)
                canvas.drawText(lines[1], cx, bTop + 31f * d, paint)
            }
        }

        val currentMood = mood
        val tiltAngle = when (currentMood) {
            RobotMood.LISTENING -> sin(tick * 2.5f) * 5f
            RobotMood.SPEAKING -> sin(tick * 4.5f) * 4f
            RobotMood.THINKING -> cos(tick * 3.0f) * 6f
            RobotMood.IDLE -> sin(tick * 1.1f) * 2f
        }

        canvas.save()
        canvas.rotate(tiltAngle, cx, headCy)

        // 2. Antenna + Glowing Cyan Orb
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.5f * d
        paint.color = Color.parseColor("#1E293B")
        val antTipX = cx - 8f * d + sin(tick * 2.2f) * 2.5f * d
        val antTipY = headCy - headR - 13f * d
        canvas.drawLine(cx - 3f * d, headCy - headR + 2f * d, antTipX, antTipY, paint)

        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#00E5FF")
        canvas.drawCircle(antTipX, antTipY, (5.2f + if (currentMood == RobotMood.THINKING) sin(tick * 8f) * 1.5f else 0f) * d, paint)

        // 3. Pink-Blue Glowing Headphones
        val earW = 11f * d
        val earH = 26f * d
        paint.color = Color.parseColor("#D500F9")
        canvas.drawRoundRect(cx - headR - earW * 0.65f, headCy - earH / 2f, cx - headR + earW * 0.35f, headCy + earH / 2f, 8f * d, 8f * d, paint)
        canvas.drawRoundRect(cx + headR - earW * 0.35f, headCy - earH / 2f, cx + headR + earW * 0.65f, headCy + earH / 2f, 8f * d, 8f * d, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.color = Color.parseColor("#00E5FF")
        canvas.drawRoundRect(cx - headR - earW * 0.65f, headCy - earH / 2f, cx - headR + earW * 0.35f, headCy + earH / 2f, 8f * d, 8f * d, paint)
        canvas.drawRoundRect(cx + headR - earW * 0.35f, headCy - earH / 2f, cx + headR + earW * 0.65f, headCy + earH / 2f, 8f * d, 8f * d, paint)

        // 4. White Glossy Robot Helmet
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            cx, headCy - headR, cx, headCy + headR,
            Color.WHITE, Color.parseColor("#CBD5E1"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(cx - headR, headCy - headR * 0.92f, cx + headR, headCy + headR * 0.92f, 28f * d, 28f * d, paint)
        paint.shader = null

        // 5. Forehead Blue Badge + White Crown
        val badgeW = 22f * d
        val badgeH = 12f * d
        paint.color = Color.parseColor("#2962FF")
        canvas.drawRoundRect(cx - badgeW / 2f, headCy - headR * 0.86f, cx + badgeW / 2f, headCy - headR * 0.86f + badgeH, 5f * d, 5f * d, paint)

        crownPath.reset()
        val crTop = headCy - headR * 0.83f
        val crBot = crTop + 8f * d
        crownPath.moveTo(cx - 6f * d, crBot)
        crownPath.lineTo(cx - 7f * d, crTop + 2f * d)
        crownPath.lineTo(cx - 3f * d, crTop + 5f * d)
        crownPath.lineTo(cx, crTop)
        crownPath.lineTo(cx + 3f * d, crTop + 5f * d)
        crownPath.lineTo(cx + 7f * d, crTop + 2f * d)
        crownPath.lineTo(cx + 6f * d, crBot)
        crownPath.close()
        paint.color = Color.WHITE
        canvas.drawPath(crownPath, paint)

        // 6. Black Glossy Face Visor
        val visorW = headR * 1.48f
        val visorH = headR * 1.08f
        val visorTop = headCy - visorH * 0.38f
        paint.color = Color.parseColor("#070B14")
        canvas.drawRoundRect(cx - visorW / 2f, visorTop, cx + visorW / 2f, visorTop + visorH, 18f * d, 18f * d, paint)

        // 7. Live Eye Movement + Blinking
        val lookOffsetX = when (currentMood) {
            RobotMood.LISTENING -> sin(tick * 2.2f) * (3.5f * d)
            RobotMood.THINKING -> cos(tick * 3.5f) * (4.5f * d)
            RobotMood.SPEAKING -> sin(tick * 1.8f) * (2.0f * d)
            RobotMood.IDLE -> sin(tick * 0.9f) * (2.5f * d)
        }
        val lookOffsetY = if (currentMood == RobotMood.THINKING) -2.5f * d else 0f

        val blinkCycle = (tick % 6.0f)
        val isBlinking = blinkCycle > 5.75f

        val eyeY = visorTop + visorH * 0.44f + lookOffsetY
        val leftEyeX = cx - 12f * d + lookOffsetX
        val rightEyeX = cx + 12f * d + lookOffsetX

        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 3.6f * d
        paint.color = Color.parseColor("#00F0FF")

        if (isBlinking) {
            canvas.drawLine(leftEyeX - 6f * d, eyeY, leftEyeX + 6f * d, eyeY, paint)
            canvas.drawLine(rightEyeX - 6f * d, eyeY, rightEyeX + 6f * d, eyeY, paint)
        } else {
            eyePath.reset()
            eyePath.moveTo(leftEyeX - 6.5f * d, eyeY + 2f * d)
            eyePath.quadTo(leftEyeX, eyeY - 6.5f * d, leftEyeX + 6.5f * d, eyeY + 2f * d)
            canvas.drawPath(eyePath, paint)

            eyePath.reset()
            eyePath.moveTo(rightEyeX - 6.5f * d, eyeY + 2f * d)
            eyePath.quadTo(rightEyeX, eyeY - 6.5f * d, rightEyeX + 6.5f * d, eyeY + 2f * d)
            canvas.drawPath(eyePath, paint)
        }

        // 8. Live Lip-Sync Mouth Movement (instant reset to smile when IDLE)
        val mouthX = cx + lookOffsetX * 0.7f
        val mouthY = visorTop + visorH * 0.74f
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#00F0FF")

        if (currentMood == RobotMood.SPEAKING) {
            val wave = abs(sin(tick * 11f)) * 0.65f + amplitude * 0.55f
            val mW = (6.5f + wave * 3.5f) * d
            val mH = (2.2f + wave * 6.5f) * d
            mouthRect.set(mouthX - mW, mouthY - mH, mouthX + mW, mouthY + mH)
            canvas.drawOval(mouthRect, paint)
        } else if (currentMood == RobotMood.LISTENING) {
            mouthRect.set(mouthX - 4.2f * d, mouthY - 3.5f * d, mouthX + 4.2f * d, mouthY + 3.5f * d)
            canvas.drawOval(mouthRect, paint)
        } else {
            mouthRect.set(mouthX - 7f * d, mouthY - 5f * d, mouthX + 7f * d, mouthY + 4.5f * d)
            canvas.drawArc(mouthRect, 15f, 150f, true, paint)
        }

        canvas.restore()
    }

    private fun wrapIntoTwoLines(text: String, maxCharsPerLine: Int): List<String> {
        if (text.length <= maxCharsPerLine) return listOf(text)
        val words = text.split(" ")
        val line1 = StringBuilder()
        val line2 = StringBuilder()
        for (w in words) {
            if (line2.isEmpty() && line1.length + w.length + 1 <= maxCharsPerLine) {
                if (line1.isNotEmpty()) line1.append(" ")
                line1.append(w)
            } else {
                if (line2.length + w.length + 1 <= maxCharsPerLine) {
                    if (line2.isNotEmpty()) line2.append(" ")
                    line2.append(w)
                } else {
                    if (line2.isNotEmpty()) line2.append("…")
                    break
                }
            }
        }
        return if (line2.isEmpty()) listOf(line1.toString()) else listOf(line1.toString(), line2.toString())
    }

    override fun onDetachedFromWindow() {
        loopAnimator.cancel()
        super.onDetachedFromWindow()
    }
}
