package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class MaxAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MaxAccessibilityService? = null
    }

    @Volatile
    var activeAgent: MaxAgent? = null

    private var windowManager: WindowManager? = null
    private var trustedGlowView: EdgeGlowView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        hideTrustedOverlay()
        activeAgent?.stopFlag = true
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    // Realme / Android Quick Settings ke vertical brightness bar par seedha swipe karta hai
    fun adjustBrightnessBySwipe(mode: String) {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val x = w * 0.60f

        when (mode) {
            "max" -> performSwipeGesture(x, h * 0.41f, x, h * 0.25f, 280L)
            "down" -> performSwipeGesture(x, h * 0.30f, x, h * 0.41f, 280L)
            else -> performSwipeGesture(x, h * 0.39f, x, h * 0.29f, 280L)
        }
    }

    private fun performSwipeGesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    fun toggleFirstSwitchOnScreen(wantOn: Boolean): Boolean {
        val root = getActiveAppRoot() ?: return false
        val switchNode = findCheckableNode(root)
        if (switchNode != null) {
            val currentlyOn = switchNode.isChecked
            if (currentlyOn == wantOn) return true
            if (switchNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            var p = switchNode.parent
            while (p != null) {
                if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                p = p.parent
            }
            val r = Rect()
            switchNode.getBoundsInScreen(r)
            if (r.centerX() > 0 && r.centerY() > 0) {
                tapScreenPoint(r.centerX().toFloat(), r.centerY().toFloat())
                return true
            }
        }
        return false
    }

    private fun findCheckableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val cls = node.className?.toString().orEmpty()
        if (node.isCheckable || cls.contains("Switch", ignoreCase = true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findCheckableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun tapScreenPoint(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    fun executeSingle(goal: String, brain: MaxBrain, maxSteps: Int = 12): AgentResult {
        val agent = MaxAgent(this) { prompt ->
            brain.askAgentJson(prompt)
        }
        activeAgent = agent
        return try {
            agent.run(goal, maxSteps)
        } finally {
            activeAgent = null
        }
    }

    fun readVisibleScreenText(): String {
        val root = getActiveAppRoot() ?: return ""
        val sb = StringBuilder()
        collectTextNodes(root, sb)
        return sb.toString().trim()
    }

    private fun getActiveAppRoot(): AccessibilityNodeInfo? {
        var fallback: AccessibilityNodeInfo? = null
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val r = w.root ?: continue
            if (r.packageName?.toString() == packageName) continue
            if (w.isActive) return r
            if (fallback == null) fallback = r
        }
        return fallback ?: rootInActiveWindow
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo, sb: StringBuilder) {
        if (sb.length >= 1600) return
        if (node.isVisibleToUser && !node.isPassword) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) {
                sb.append(t).append(" | ")
            } else if (d.isNotEmpty()) {
                sb.append(d).append(" | ")
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) collectTextNodes(child, sb)
        }
    }

    // Bilkul top edge par punch-hole camera ke upar black Dynamic Island pill
    fun showTrustedOverlay(thinking: Boolean = false) {
        val wm = windowManager ?: return
        val existing = trustedGlowView
        if (existing != null) {
            existing.isThinking = thinking
            existing.invalidate()
            return
        }

        val d = resources.displayMetrics.density
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (58f * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = 0

        val gv = EdgeGlowView(this)
        gv.isThinking = thinking
        try {
            wm.addView(gv, lp)
            trustedGlowView = gv
        } catch (_: Exception) {
        }
    }

    fun hideTrustedOverlay() {
        val gv = trustedGlowView ?: return
        try {
            windowManager?.removeView(gv)
        } catch (_: Exception) {
        }
        trustedGlowView = null
    }
}
