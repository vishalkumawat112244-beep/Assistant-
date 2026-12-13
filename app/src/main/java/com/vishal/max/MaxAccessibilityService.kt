package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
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

    fun executeSingle(goal: String, brain: MaxBrain, maxSteps: Int = 10): AgentResult {
        val agent = MaxAgent(this) { prompt ->
            brain.askAgentJson(prompt)
        }
        agent.setOverlayPassThrough = { passThrough ->
            setGlowTouchable(!passThrough)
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
            (122f * d).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL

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

    private fun setGlowTouchable(touchable: Boolean) {
        val gv = trustedGlowView ?: return
        val wm = windowManager ?: return
        try {
            val lp = gv.layoutParams as? WindowManager.LayoutParams ?: return
            lp.flags = if (touchable) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            wm.updateViewLayout(gv, lp)
        } catch (_: Exception) {
        }
    }
}
