package com.vishal.max

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var glowView: EdgeGlowView? = null
    var activeAgent: MaxAgent? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        hideTrustedOverlay()
        if (instance == this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    fun showTrustedOverlay(thinking: Boolean) {
        mainHandler.post {
            val existing = glowView
            if (existing != null) {
                existing.isThinking = thinking
                existing.invalidate()
                return@post
            }
            val manager = wm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            wm = manager
            val d = resources.displayMetrics.density
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                (122f * d).toInt(),
                type,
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
                manager.addView(gv, lp)
                glowView = gv
            } catch (_: Exception) {
            }
        }
    }

    fun setOverlayPassThrough(passThrough: Boolean) {
        mainHandler.post {
            val gv = glowView ?: return@post
            val manager = wm ?: return@post
            val lp = gv.layoutParams as? WindowManager.LayoutParams ?: return@post
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            try {
                manager.updateViewLayout(gv, lp)
            } catch (_: Exception) {
            }
        }
    }

    fun hideTrustedOverlay() {
        mainHandler.post {
            val gv = glowView ?: return@post
            val manager = wm
            try {
                manager?.removeView(gv)
            } catch (_: Exception) {
            }
            glowView = null
        }
    }

    fun runGoalWithAgent(goal: String, brain: MaxBrain, maxSteps: Int = 15): AgentResult {
        val agent = MaxAgent(this) { prompt ->
            brain.askAgentJson(prompt)
        }
        agent.setOverlayPassThrough = { on -> setOverlayPassThrough(on) }
        activeAgent = agent
        return try {
            agent.run(goal, maxSteps)
        } finally {
            activeAgent = null
        }
    }

    fun readCurrentScreenText(): String {
        var root: AccessibilityNodeInfo? = null
        for (w in windows) {
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.root != null && w.root?.packageName?.toString() != packageName) {
                root = w.root
                if (w.isActive) break
            }
        }
        val targetRoot = root ?: rootInActiveWindow ?: return ""
        val lines = LinkedHashSet<String>()
        collectTextNodes(targetRoot, lines)
        return lines.take(35).joinToString(". ")
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableSet<String>) {
        if (node == null || out.size >= 35) return
        if (!node.isPassword) {
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.length in 2..140) out.add(t)
            else if (d.length in 2..140) out.add(d)
        }
        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out)
        }
    }
}
